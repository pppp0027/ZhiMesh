package com.pppp.zhimesh.knowledge.kb;

import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.kernel.enums.KbAccessType;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_EXIST;

/**
 * Centralizes knowledge-base lookup and three-tier access authorization
 * (workspace read/write masking vs. admin-path write/manage checks).
 */
@Service
public class KnowledgeBaseAuthorizationService {

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KnowledgeBaseAccessService knowledgeBaseAccessService;

    public KnowledgeBaseAuthorizationService(KnowledgeBaseMapper knowledgeBaseMapper,
                                             KnowledgeBaseAccessService knowledgeBaseAccessService) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.knowledgeBaseAccessService = knowledgeBaseAccessService;
    }

    public KnowledgeBase getOrThrow(String kbUuid) {
        return ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                .eq(KnowledgeBase::getUuid, kbUuid)
                .oneOpt()
                .orElseThrow(() -> new BaseException(A_DATA_NOT_FOUND));
    }

    /**
     * Read authorization for a knowledge base's content, resolved by the unified
     * three-tier rule (personal owner / team membership / company-wide read, plus
     * the public flag). System knowledge bases stay invisible to the user
     * workspace. Denials are reported as A_DATA_NOT_FOUND to avoid leaking the
     * existence of other users' private knowledge bases.
     */
    public void checkReadPrivilege(String kbUuid) {
        KnowledgeBase kb = getOrThrow(kbUuid);
        if (Boolean.TRUE.equals(kb.getIsSystem())) {
            // System KBs are accessible to a bound system role at inference
            // time, but never through the user knowledge-base workspace.
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        if (!knowledgeBaseAccessService.canRead(ThreadContext.getCurrentUser(), kb)) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
    }

    /**
     * Write authorization for the user workspace (upload, indexing, item edits),
     * requiring at least WRITE level under the unified three-tier rule. System
     * knowledge bases and below-WRITE members (READER, outsiders) are rejected.
     */
    public void checkUserWorkspaceWritePrivilege(String kbUuid) {
        KnowledgeBase kb = getOrThrow(kbUuid);
        if (Boolean.TRUE.equals(kb.getIsSystem())) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        if (!knowledgeBaseAccessService.canWrite(ThreadContext.getCurrentUser(), kb)) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
    }

    /**
     * Management-grade authorization for settings changes and deletion. Team
     * knowledge-base settings affect every member, so only MANAGE level (personal
     * owner or team OWNER) may change them; administrators keep their bypass.
     */
    public void checkManagePrivilege(Long kbId, String kbUuid) {
        checkPrivilege(kbId, kbUuid, KbAccessType.MANAGE);
    }

    /** Write-grade authorization for content operations (upload, indexing). */
    public void checkWritePrivilege(Long kbId, String kbUuid) {
        checkPrivilege(kbId, kbUuid, KbAccessType.WRITE);
    }

    /** Reports whether the current signed-in user may manage this knowledge base. */
    public boolean canManageCurrentUser(KnowledgeBase kb) {
        User user = ThreadContext.getExistCurrentUser();
        return Boolean.TRUE.equals(user.getIsAdmin()) || knowledgeBaseAccessService.canManage(user, kb);
    }

    /**
     * Unified administrative-path privilege check with the established admin
     * bypass: administrators serve the /admin/kb workbench (including system
     * KBs), everyone else is resolved through the three-tier access rules.
     */
    private void checkPrivilege(Long kbId, String kbUuid, KbAccessType required) {
        if (null == kbId && StringUtils.isBlank(kbUuid)) {
            throw new BaseException(A_PARAMS_ERROR);
        }
        User user = ThreadContext.getCurrentUser();
        if (null == user) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        if (Boolean.TRUE.equals(user.getIsAdmin())) {
            return;
        }
        KnowledgeBase kb;
        if (null != kbId) {
            kb = knowledgeBaseMapper.selectById(kbId);
        } else {
            kb = ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                    .eq(KnowledgeBase::getUuid, kbUuid)
                    .oneOpt()
                    .orElse(null);
        }
        if (kb == null || !knowledgeBaseAccessService.resolve(user, kb).satisfies(required)) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
    }
}
