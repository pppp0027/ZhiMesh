package com.pppp.zhimesh.knowledge.kb;

import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemCleanupService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.platform.config.ThreadContext;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;

/**
 * In-process implementation of {@link KnowledgeWritePort}.
 * Delegates to focused KB lifecycle, authorization, query, statistic, API key,
 * and document item services while preserving exact transaction boundaries and
 * workspace privilege rules.
 */
@Component
public class LocalKnowledgeWritePort implements KnowledgeWritePort {

    private final KnowledgeBaseLifecycleService lifecycleService;
    private final KnowledgeBaseAuthorizationService authorizationService;
    private final KnowledgeBaseQueryService queryService;
    private final KnowledgeBaseStatisticService statisticService;
    private final KnowledgeBaseApiKeyService apiKeyService;
    private final KnowledgeBaseItemService knowledgeBaseItemService;
    private final KnowledgeBaseItemCleanupService knowledgeBaseItemCleanupService;

    @Autowired
    public LocalKnowledgeWritePort(
            KnowledgeBaseLifecycleService lifecycleService,
            KnowledgeBaseAuthorizationService authorizationService,
            KnowledgeBaseQueryService queryService,
            KnowledgeBaseStatisticService statisticService,
            KnowledgeBaseApiKeyService apiKeyService,
            KnowledgeBaseItemService knowledgeBaseItemService,
            KnowledgeBaseItemCleanupService knowledgeBaseItemCleanupService) {
        this.lifecycleService = lifecycleService;
        this.authorizationService = authorizationService;
        this.queryService = queryService;
        this.statisticService = statisticService;
        this.apiKeyService = apiKeyService;
        this.knowledgeBaseItemService = knowledgeBaseItemService;
        this.knowledgeBaseItemCleanupService = knowledgeBaseItemCleanupService;
    }

    @Override
    public KnowledgeBase saveOrUpdateKnowledgeBase(KbEditReq req, boolean userWorkspaceOnly) {
        return userWorkspaceOnly
                ? lifecycleService.saveOrUpdateForUserWorkspace(req)
                : lifecycleService.saveOrUpdate(req);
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
            authorizationService.checkUserWorkspaceWritePrivilege(kbUuid);
        } else if (!Boolean.TRUE.equals(ThreadContext.getExistCurrentUser().getIsAdmin())) {
            throw new BaseException(A_USER_NOT_AUTH);
        } else {
            authorizationService.getOrThrow(kbUuid);
        }
    }

    @Override
    @Transactional
    public void storeDocument(ParsedDocument document) {
        KnowledgeBase kb = queryService.getByUuidForUpdate(document.kbUuid());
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
        return statisticService.toggleStarForUserWorkspace(ThreadContext.getExistCurrentUser(), kbUuid);
    }

    @Override
    public KnowledgeBaseItem saveOrUpdateItem(KbItemEditReq req, boolean userWorkspaceOnly) {
        if (userWorkspaceOnly) {
            if (req.getId() == null || req.getId() < 1) {
                authorizationService.checkUserWorkspaceWritePrivilege(req.getKbUuid());
            } else {
                KnowledgeBaseItem existing = knowledgeBaseItemService.getById(req.getId());
                if (existing == null) {
                    throw new BaseException(A_DATA_NOT_FOUND);
                }
                authorizationService.checkUserWorkspaceWritePrivilege(existing.getKbUuid());
            }
        }
        return knowledgeBaseItemService.saveOrUpdate(req);
    }

    @Override
    public boolean deleteKnowledgeBase(String kbUuid, boolean userWorkspaceOnly) {
        return userWorkspaceOnly
                ? lifecycleService.softDeleteForUserWorkspace(kbUuid)
                : lifecycleService.softDelete(kbUuid);
    }

    @Override
    public boolean deleteItem(String itemUuid, boolean userWorkspaceOnly) {
        if (userWorkspaceOnly) {
            KnowledgeBaseItem item = knowledgeBaseItemService.getEnable(itemUuid);
            if (item == null) {
                throw new BaseException(A_DATA_NOT_FOUND);
            }
            authorizationService.checkUserWorkspaceWritePrivilege(item.getKbUuid());
        }
        return knowledgeBaseItemCleanupService.softDelete(itemUuid);
    }

    @Override
    public KnowledgeBase transferKnowledgeBase(KbTransferReq req) {
        return lifecycleService.transfer(req);
    }

    @Override
    public void rotateKey(String kbUuid, String encryptedKey) {
        apiKeyService.rotateKey(kbUuid, encryptedKey);
    }

    @Override
    public KeyOwner validateKey(String encryptedKey) {
        return apiKeyService.validateKey(encryptedKey);
    }

    @Override
    public KeyState keyState(String kbUuid, boolean requireManage) {
        return apiKeyService.keyState(kbUuid, requireManage);
    }
}
