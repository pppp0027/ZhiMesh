package com.pppp.zhimesh.knowledge;

import com.pppp.zhimesh.common.knowledge.remote.HttpKnowledgeWritePort.StarRequest;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort.ParsedDocument;
import com.pppp.zhimesh.common.knowledge.remote.HttpKnowledgeWritePort.UploadCheck;
import com.pppp.zhimesh.common.knowledge.remote.HttpKnowledgeWritePort.BooleanResult;
import com.pppp.zhimesh.common.knowledge.remote.HttpKnowledgeWritePort.KeyRequest;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort.KeyOwner;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort.KeyState;
import com.pppp.zhimesh.kernel.exception.BaseException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.knowledge.remote.HttpKnowledgeWritePort;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.common.knowledge.write.LocalKnowledgeWritePort;
import com.pppp.zhimesh.common.platform.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.function.Supplier;

/**
 * S5-02 internal v1 knowledge-base and document lifecycle write endpoints on
 * {@code zhimesh-knowledge}. Re-loads the verified caller from {@link UserService}
 * and scopes {@link ThreadContext} strictly to each request.
 */
@Slf4j
@RestController
public class InternalKnowledgeWriteController {

    private final LocalKnowledgeWritePort localWritePort;
    private final UserService userService;

    public InternalKnowledgeWriteController(LocalKnowledgeWritePort localWritePort,
                                            UserService userService) {
        this.localWritePort = localWritePort;
        this.userService = userService;
    }

    @PostMapping(HttpKnowledgeWritePort.SAVE_KB_PATH)
    public ResponseEntity<KnowledgeBase> saveOrUpdateKnowledgeBase(
            @RequestBody KbEditReq req,
            @RequestParam(defaultValue = "true") boolean userWorkspaceOnly,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, "saveKb",
                () -> ResponseEntity.ok(localWritePort.saveOrUpdateKnowledgeBase(req, userWorkspaceOnly)));
    }

    @PostMapping(HttpKnowledgeWritePort.SAVE_ITEM_PATH)
    public ResponseEntity<KnowledgeBaseItem> saveOrUpdateItem(
            @RequestBody KbItemEditReq req,
            @RequestParam(defaultValue = "true") boolean userWorkspaceOnly,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, "saveItem",
                () -> ResponseEntity.ok(localWritePort.saveOrUpdateItem(req, userWorkspaceOnly)));
    }

    @DeleteMapping(HttpKnowledgeWritePort.DELETE_KB_PATH_PREFIX + "{kbUuid}")
    public ResponseEntity<BooleanResult> deleteKnowledgeBase(
            @PathVariable String kbUuid,
            @RequestParam(defaultValue = "true") boolean userWorkspaceOnly,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, "deleteKb",
                () -> ResponseEntity.ok(new BooleanResult(
                        localWritePort.deleteKnowledgeBase(kbUuid, userWorkspaceOnly))));
    }

    @DeleteMapping(HttpKnowledgeWritePort.DELETE_ITEM_PATH_PREFIX + "{itemUuid}")
    public ResponseEntity<BooleanResult> deleteItem(
            @PathVariable String itemUuid,
            @RequestParam(defaultValue = "true") boolean userWorkspaceOnly,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, "deleteItem",
                () -> ResponseEntity.ok(new BooleanResult(
                        localWritePort.deleteItem(itemUuid, userWorkspaceOnly))));
    }

    @PostMapping(HttpKnowledgeWritePort.TRANSFER_KB_PATH)
    public ResponseEntity<KnowledgeBase> transferKnowledgeBase(
            @RequestBody KbTransferReq req,
            HttpServletRequest httpRequest) {
        return withVerifiedUser(httpRequest, "transferKb",
                () -> ResponseEntity.ok(localWritePort.transferKnowledgeBase(req)));
    }

    private <T> ResponseEntity<T> withVerifiedUser(HttpServletRequest httpRequest,
                                                   String actionName,
                                                   Supplier<ResponseEntity<T>> action) {
        Object attr = httpRequest.getAttribute(InternalKnowledgeHeaders.VERIFIED_PRINCIPAL_ATTR);
        if (!(attr instanceof KnowledgePrincipal principal) || !principal.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        User user = userService.getById(principal.userId());
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        String opId = StringUtils.defaultString(httpRequest.getHeader(InternalKnowledgeHeaders.OPERATION_ID));
        log.info("Internal knowledge write action={}, userId={}, operationId={}",
                actionName, user.getId(), opId);
        try {
            ThreadContext.setCurrentUser(user);
            return action.get();
        } finally {
            ThreadContext.unload();
        }
    }

    @PostMapping(HttpKnowledgeWritePort.KEY_PATH + "rotate")
    public ResponseEntity<BooleanResult> rotate(@RequestBody KeyRequest key,
                                                                       HttpServletRequest request) {
        return withVerifiedUser(request, "rotate", () -> {
            localWritePort.rotateKey(key.kbUuid(), key.encryptedKey());
            return ResponseEntity.ok(new BooleanResult(true));
        });
    }

    // The service token is verified by InternalServiceAuthFilter. The external
    // principal can only be established after this lookup succeeds.
    @PostMapping(HttpKnowledgeWritePort.KEY_PATH + "validate")
    public KeyOwner validate(@RequestBody KeyRequest key) {
        return localWritePort.validateKey(key.encryptedKey());
    }

    @PostMapping(HttpKnowledgeWritePort.KEY_PATH + "info")
    public ResponseEntity<KeyState> info(@RequestBody KeyRequest key, HttpServletRequest request) {
        return withVerifiedUser(request, "keyInfo",
                () -> ResponseEntity.ok(localWritePort.keyState(key.kbUuid(), false)));
    }

    @PostMapping(HttpKnowledgeWritePort.KEY_PATH + "reveal")
    public ResponseEntity<KeyState> reveal(@RequestBody KeyRequest key, HttpServletRequest request) {
        return withVerifiedUser(request, "reveal",
                () -> ResponseEntity.ok(localWritePort.keyState(key.kbUuid(), true)));
    }

    @ExceptionHandler(BaseException.class)
    public ResponseEntity<String> businessError(BaseException failure) {
        return ResponseEntity.unprocessableEntity().body(failure.getCode());
    }

    @PostMapping(HttpKnowledgeWritePort.UPLOAD_CHECK)
    public ResponseEntity<BooleanResult> checkUpload(@RequestBody UploadCheck check, HttpServletRequest request) {
        return withVerifiedUser(request, "checkUpload", () -> {
            localWritePort.checkUpload(check.kbUuid(), check.userWorkspaceOnly());
            return ResponseEntity.ok(new BooleanResult(true));
        });
    }

    @PostMapping(HttpKnowledgeWritePort.STORE_DOCUMENT)
    public ResponseEntity<BooleanResult> storeDocument(@RequestBody ParsedDocument document, HttpServletRequest request) {
        return withVerifiedUser(request, "storeDocument", () -> {
            localWritePort.storeDocument(document);
            return ResponseEntity.ok(new BooleanResult(true));
        });
    }

    @PostMapping(HttpKnowledgeWritePort.TOGGLE_STAR)
    public ResponseEntity<BooleanResult> toggleStar(@RequestBody StarRequest star, HttpServletRequest request) {
        return withVerifiedUser(request, "toggleStar",
                () -> ResponseEntity.ok(new BooleanResult(localWritePort.toggleStar(star.kbUuid()))));
    }
}
