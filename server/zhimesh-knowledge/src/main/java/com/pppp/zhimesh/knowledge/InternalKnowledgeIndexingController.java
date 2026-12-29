package com.pppp.zhimesh.knowledge;

import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingProgressResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.common.indexing.port.LocalIndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths.OwnerActiveResponse;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.common.platform.mapper.UserMapper;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * S5-02 internal v1 indexing submission & progress endpoints on {@code zhimesh-knowledge}.
 * Enforces verified service-to-service identity and propagates {@code X-Operation-Id}
 * into {@link KnowledgeItemsIndexingCommand#idempotencyKey()} for timeout-safe retries.
 */
@Slf4j
@RestController
public class InternalKnowledgeIndexingController {

    private final LocalIndexingTaskPort localIndexingPort;
    private final UserMapper userMapper;

    public InternalKnowledgeIndexingController(LocalIndexingTaskPort localIndexingPort,
                                               UserMapper userMapper) {
        this.localIndexingPort = localIndexingPort;
        this.userMapper = userMapper;
    }

    @PostMapping(InternalKnowledgePaths.SUBMIT_KB_PATH)
    public ResponseEntity<IndexingSubmissionResult> submitKnowledgeBase(
            @RequestBody KnowledgeBaseIndexingCommand command,
            HttpServletRequest httpRequest) {
        KnowledgePrincipal verified = verifiedPrincipal(httpRequest);
        if (hasPrincipalMismatch(verified, command.principal())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        KnowledgeBaseIndexingCommand bound = KnowledgeBaseIndexingCommand.builder()
                .principal(verified)
                .kbUuid(command.kbUuid())
                .indexTypes(command.indexTypes())
                .userWorkspaceOnly(command.userWorkspaceOnly())
                .traceId(StringUtils.defaultIfBlank(command.traceId(), TraceContext.current()))
                .build();
        return withVerifiedUser(verified, () -> ResponseEntity.ok(localIndexingPort.submitKnowledgeBase(bound)));
    }

    @PostMapping(InternalKnowledgePaths.SUBMIT_ITEMS_PATH)
    public ResponseEntity<IndexingSubmissionResult> submitItems(
            @RequestBody KnowledgeItemsIndexingCommand command,
            HttpServletRequest httpRequest) {
        KnowledgePrincipal verified = verifiedPrincipal(httpRequest);
        if (hasPrincipalMismatch(verified, command.principal())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        String opId = StringUtils.trimToEmpty(httpRequest.getHeader(InternalKnowledgeHeaders.OPERATION_ID));
        String effectiveIdemKey = StringUtils.defaultIfBlank(command.idempotencyKey(), opId);
        KnowledgeItemsIndexingCommand bound = KnowledgeItemsIndexingCommand.builder()
                .principal(verified)
                .itemUuids(command.itemUuids())
                .indexTypes(command.indexTypes())
                .userWorkspaceOnly(command.userWorkspaceOnly())
                .traceId(StringUtils.defaultIfBlank(command.traceId(), TraceContext.current()))
                .idempotencyKey(effectiveIdemKey)
                .build();
        return withVerifiedUser(verified, () -> ResponseEntity.ok(localIndexingPort.submitItems(bound)));
    }

    @GetMapping(InternalKnowledgePaths.PROGRESS_KB_PATH_PREFIX + "{kbUuid}")
    public ResponseEntity<IndexingProgressResult> checkKnowledgeBaseProgress(
            @PathVariable String kbUuid,
            HttpServletRequest httpRequest) {
        KnowledgePrincipal verified = verifiedPrincipal(httpRequest);
        return withVerifiedUser(verified,
                () -> ResponseEntity.ok(localIndexingPort.checkKnowledgeBaseProgress(verified, kbUuid)));
    }

    @GetMapping(InternalKnowledgePaths.PROGRESS_USER_PATH)
    public ResponseEntity<IndexingProgressResult> checkUserProgress(HttpServletRequest httpRequest) {
        KnowledgePrincipal verified = verifiedPrincipal(httpRequest);
        return withVerifiedUser(verified,
                () -> ResponseEntity.ok(localIndexingPort.checkUserProgress(verified)));
    }

    @GetMapping(InternalKnowledgePaths.OWNER_ACTIVE_PATH_PREFIX + "{ownerId}/active")
    public ResponseEntity<OwnerActiveResponse> isOwnerIndexing(@PathVariable Long ownerId) {
        return ResponseEntity.ok(new OwnerActiveResponse(localIndexingPort.isOwnerIndexing(ownerId)));
    }

    private <T> ResponseEntity<T> withVerifiedUser(KnowledgePrincipal verified,
                                                   java.util.function.Supplier<ResponseEntity<T>> action) {
        if (verified == null || !verified.isAuthenticated()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        User user = userMapper.selectById(verified.userId());
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        try {
            ThreadContext.setCurrentUser(user);
            return action.get();
        } finally {
            ThreadContext.unload();
        }
    }

    private static KnowledgePrincipal verifiedPrincipal(HttpServletRequest request) {
        Object attr = request.getAttribute(InternalKnowledgeHeaders.VERIFIED_PRINCIPAL_ATTR);
        return attr instanceof KnowledgePrincipal principal ? principal : KnowledgePrincipal.anonymous();
    }

    private static boolean hasPrincipalMismatch(KnowledgePrincipal verified, KnowledgePrincipal claimed) {
        if (claimed == null) {
            return false;
        }
        if (!Objects.equals(verified.userId(), claimed.userId())) {
            return true;
        }
        if (verified.admin() != claimed.admin()) {
            return true;
        }
        return StringUtils.isNotBlank(verified.userUuid())
                && StringUtils.isNotBlank(claimed.userUuid())
                && !verified.userUuid().equals(claimed.userUuid());
    }
}
