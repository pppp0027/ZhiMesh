package com.pppp.zhimesh.common.knowledge.write;

import com.pppp.zhimesh.common.base.ThreadContext;
import com.pppp.zhimesh.common.entity.User;
import com.pppp.zhimesh.common.service.KnowledgeBaseAccessService;
import org.springframework.transaction.annotation.Transactional;
import static com.pppp.zhimesh.common.enums.ErrorEnum.A_API_KEY_NOT_FOUND;
import static com.pppp.zhimesh.common.enums.ErrorEnum.A_USER_NOT_AUTH;
import static com.pppp.zhimesh.common.enums.ErrorEnum.A_PARAMS_ERROR;
import com.pppp.zhimesh.common.dto.KbEditReq;
import com.pppp.zhimesh.common.dto.KbItemEditReq;
import com.pppp.zhimesh.common.dto.KbTransferReq;
import com.pppp.zhimesh.common.dto.KbUploadResult;
import com.pppp.zhimesh.common.entity.KnowledgeBase;
import com.pppp.zhimesh.common.entity.KnowledgeBaseItem;
import com.pppp.zhimesh.common.entity.ZhiMeshFile;
import com.pppp.zhimesh.common.exception.BaseException;
import com.pppp.zhimesh.common.service.KnowledgeBaseItemService;
import com.pppp.zhimesh.common.service.KnowledgeBaseService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static com.pppp.zhimesh.common.enums.ErrorEnum.A_DATA_NOT_FOUND;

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
        if (userWorkspaceOnly) {
            knowledgeBaseService.checkUserWorkspaceWritePrivilege(kbUuid);
        } else {
            knowledgeBaseService.checkWritePrivilege(null, kbUuid);
        }
        return knowledgeBaseService.uploadDoc(kbUuid, indexAfterUpload, doc, indexTypes);
    }

    @Override
    public List<KbUploadResult> uploadDocuments(String kbUuid, Boolean indexAfterUpload, MultipartFile[] docs,
                                                List<String> indexTypes, boolean userWorkspaceOnly) {
        if (userWorkspaceOnly) {
            knowledgeBaseService.checkUserWorkspaceWritePrivilege(kbUuid);
        }
        return knowledgeBaseService.uploadDocs(kbUuid, indexAfterUpload, docs, indexTypes);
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
