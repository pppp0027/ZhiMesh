package com.pppp.zhimesh.common.knowledge.write;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;

import org.apache.commons.lang3.StringUtils;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.platform.service.KnowledgeBaseAccessService;
import org.springframework.transaction.annotation.Transactional;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_API_KEY_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseItemService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;

/**
 * In-process S2 implementation of {@link KnowledgeWritePort}.
 * Preserves exact transaction boundaries, workspace privilege rules, and
 * failure semantics across user-workspace and admin-workbench entrypoints.
 */
@Component
public class LocalKnowledgeWritePort implements KnowledgeWritePort {

    private final KnowledgeBaseService knowledgeBaseService;
    private final KnowledgeBaseItemService knowledgeBaseItemService;

    private final KnowledgeBaseAccessService accessService;

    @Autowired
    public LocalKnowledgeWritePort(
            KnowledgeBaseService knowledgeBaseService,
            KnowledgeBaseItemService knowledgeBaseItemService,
            KnowledgeBaseAccessService accessService) {
        this.accessService = accessService;
        this.knowledgeBaseService = knowledgeBaseService;
        this.knowledgeBaseItemService = knowledgeBaseItemService;
    }

    @Override
    public KnowledgeBase saveOrUpdateKnowledgeBase(KbEditReq req, boolean userWorkspaceOnly) {
        return userWorkspaceOnly
                ? knowledgeBaseService.saveOrUpdateForUserWorkspace(req)
                : knowledgeBaseService.saveOrUpdate(req);
    }

    @Override
    public ZhiMeshFile uploadDocument(String kbUuid, Boolean indexAfterUpload, MultipartFile doc,
                                      List<String> indexTypes, boolean userWorkspaceOnly) {
        throw new UnsupportedOperationException(
                "Multipart document upload is coordinated in core via KnowledgeDocumentUploadCoordinator");
    }

    @Override
    public List<KbUploadResult> uploadDocuments(String kbUuid, Boolean indexAfterUpload, MultipartFile[] docs,
                                                List<String> indexTypes, boolean userWorkspaceOnly) {
        throw new UnsupportedOperationException(
                "Multipart document upload is coordinated in core via KnowledgeDocumentUploadCoordinator");
    }

    @Override
    public void checkUpload(String kbUuid, boolean userWorkspaceOnly) {
        if (userWorkspaceOnly) {
            knowledgeBaseService.checkUserWorkspaceWritePrivilege(kbUuid);
        } else if (!Boolean.TRUE.equals(ThreadContext.getExistCurrentUser().getIsAdmin())) {
            throw new BaseException(A_USER_NOT_AUTH);
        } else {
            knowledgeBaseService.getOrThrow(kbUuid);
        }
    }

    @Override
    @Transactional
    public void storeDocument(ParsedDocument document) {
        KnowledgeBase kb = knowledgeBaseService.lambdaQuery()
                .eq(KnowledgeBase::getUuid, document.kbUuid()).last("FOR UPDATE")
                .oneOpt().orElseThrow(() -> new BaseException(A_DATA_NOT_FOUND));
        checkUpload(kb.getUuid(), document.userWorkspaceOnly());
        // A replay of the same parsed upload must not create a second item.
        KnowledgeBaseItem existing = knowledgeBaseItemService.getEnable(document.itemUuid());
        if (existing != null) {
            if (!kb.getId().equals(existing.getKbId()) || !document.fileId().equals(existing.getSourceFileId())) {
                throw new BaseException(A_PARAMS_ERROR);
            }
            return;
        }
        KnowledgeBaseItem item = new KnowledgeBaseItem();
        item.setUuid(document.itemUuid());
        item.setKbId(kb.getId());
        item.setKbUuid(kb.getUuid());
        item.setSourceFileId(document.fileId());
        item.setTitle(document.title());
        item.setBrief(StringUtils.substring(document.content(), 0, 200));
        item.setRemark(document.content());
        if (!knowledgeBaseItemService.save(item)) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
    }

    @Override
    public boolean toggleStar(String kbUuid) {
        return knowledgeBaseService.toggleStarForUserWorkspace(ThreadContext.getExistCurrentUser(), kbUuid);
    }

    @Override
    public KnowledgeBaseItem saveOrUpdateItem(KbItemEditReq req, boolean userWorkspaceOnly) {
        if (userWorkspaceOnly) {
            if (req.getId() == null || req.getId() < 1) {
                knowledgeBaseService.checkUserWorkspaceWritePrivilege(req.getKbUuid());
            } else {
                KnowledgeBaseItem existing = knowledgeBaseItemService.getById(req.getId());
                if (existing == null) {
                    throw new BaseException(A_DATA_NOT_FOUND);
                }
                knowledgeBaseService.checkUserWorkspaceWritePrivilege(existing.getKbUuid());
            }
        }
        return knowledgeBaseItemService.saveOrUpdate(req);
    }

    @Override
    public boolean deleteKnowledgeBase(String kbUuid, boolean userWorkspaceOnly) {
        return userWorkspaceOnly
                ? knowledgeBaseService.softDeleteForUserWorkspace(kbUuid)
                : knowledgeBaseService.softDelete(kbUuid);
    }

    @Override
    public boolean deleteItem(String itemUuid, boolean userWorkspaceOnly) {
        if (userWorkspaceOnly) {
            KnowledgeBaseItem item = knowledgeBaseItemService.getEnable(itemUuid);
            if (item == null) {
                throw new BaseException(A_DATA_NOT_FOUND);
            }
            knowledgeBaseService.checkUserWorkspaceWritePrivilege(item.getKbUuid());
        }
        return knowledgeBaseItemService.softDelete(itemUuid);
    }

    @Override
    public KnowledgeBase transferKnowledgeBase(KbTransferReq req) {
        return knowledgeBaseService.transfer(req);
    }

    @Override
    @Transactional
    public void rotateKey(String kbUuid, String encryptedKey) {
        if (encryptedKey == null || encryptedKey.isBlank()) {
            throw new BaseException(A_PARAMS_ERROR);
        }
        KnowledgeBase kb = knowledgeBaseService.lambdaQuery()
                .eq(KnowledgeBase::getUuid, kbUuid).last("FOR UPDATE")
                .oneOpt().orElseThrow(() -> new BaseException(A_DATA_NOT_FOUND));
        if (!canManage(kb)) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
        if (!knowledgeBaseService.lambdaUpdate().eq(KnowledgeBase::getId, kb.getId())
                .set(KnowledgeBase::getApiKey, encryptedKey).update()) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
    }

    @Override
    public KeyOwner validateKey(String encryptedKey) {
        if (encryptedKey == null || encryptedKey.isBlank()) {
            throw new BaseException(A_API_KEY_NOT_FOUND);
        }
        KnowledgeBase kb = knowledgeBaseService.lambdaQuery()
                .select(KnowledgeBase::getUuid, KnowledgeBase::getOwnerId)
                .eq(KnowledgeBase::getApiKey, encryptedKey)
                .oneOpt().orElseThrow(() -> new BaseException(A_API_KEY_NOT_FOUND));
        return new KeyOwner(kb.getUuid(), kb.getOwnerId());
    }

    @Override
    public KeyState keyState(String kbUuid, boolean requireManage) {
        KnowledgeBase kb = knowledgeBaseService.getOrThrow(kbUuid);
        boolean allowed = canManage(kb);
        if (requireManage && !allowed) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
        return new KeyState(kb.getApiKey(), allowed);
    }

    private boolean canManage(KnowledgeBase kb) {
        User user = ThreadContext.getExistCurrentUser();
        return Boolean.TRUE.equals(user.getIsAdmin()) || accessService.canManage(user, kb);
    }
}
