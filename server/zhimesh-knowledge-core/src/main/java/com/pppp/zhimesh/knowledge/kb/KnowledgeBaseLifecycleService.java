package com.pppp.zhimesh.knowledge.kb;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.KbCompanyScopeEnum;
import com.pppp.zhimesh.kernel.enums.KbOwnerTypeEnum;
import com.pppp.zhimesh.kernel.enums.TeamRoleEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.entity.Team;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.languagemodel.SyncChatModelRegistry;
import com.pppp.zhimesh.platform.mapper.TeamMapper;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DOC_INDEX_DOING;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_KB_OWNER_TYPE_INVALID;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_KB_TRANSFER_FORBIDDEN;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_TEAM_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_TEAM_NOT_MEMBER;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_EXIST;

/**
 * Owns knowledge-base lifecycle mutations: create/edit with three-tier
 * ownership rules, PERSONAL/TEAM ownership transfers, and soft deletion with
 * post-delete best-effort cleanup.
 */
@Slf4j
@Service
public class KnowledgeBaseLifecycleService {

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final TeamMapper teamMapper;
    private final AiModelService aiModelService;
    private final KnowledgeBaseAccessService knowledgeBaseAccessService;
    private final KnowledgeBaseAuthorizationService authorizationService;
    private final KnowledgeBaseCleanupService cleanupService;
    @Nullable
    private final IndexingTaskPort indexingTaskPort;

    @Autowired
    public KnowledgeBaseLifecycleService(
            KnowledgeBaseMapper knowledgeBaseMapper,
            TeamMapper teamMapper,
            AiModelService aiModelService,
            KnowledgeBaseAccessService knowledgeBaseAccessService,
            KnowledgeBaseAuthorizationService authorizationService,
            KnowledgeBaseCleanupService cleanupService,
            @Lazy @Autowired(required = false) @Nullable IndexingTaskPort indexingTaskPort) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.teamMapper = teamMapper;
        this.aiModelService = aiModelService;
        this.knowledgeBaseAccessService = knowledgeBaseAccessService;
        this.authorizationService = authorizationService;
        this.cleanupService = cleanupService;
        this.indexingTaskPort = indexingTaskPort;
    }

    @Transactional
    public KnowledgeBase saveOrUpdate(KbEditReq kbEditReq) {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        BeanUtils.copyProperties(kbEditReq, knowledgeBase,
                "id", "uuid", "ingestTokenizer", "ingestEmbeddingModel",
                "isSystem", "isEnabled", "ownerType", "teamUuid", "companyScope");
        if (null != kbEditReq.getIngestModelId() && kbEditReq.getIngestModelId() > 0) {
            knowledgeBase.setIngestModelName(aiModelService.getByIdOrThrow(kbEditReq.getIngestModelId()).getName());
        } else {
            SyncChatModelRegistry.getFirstEnableAndFree().ifPresent(handle -> {
                knowledgeBase.setIngestModelName(handle.getAiModel().getName());
                knowledgeBase.setIngestModelId(handle.getAiModel().getId());
            });
        }
        if (StringUtils.isNotBlank(kbEditReq.getIngestTokenEstimator())
                && ZhiMeshConstant.TokenEstimator.ALL.contains(kbEditReq.getIngestTokenEstimator())) {
            knowledgeBase.setIngestTokenEstimator(kbEditReq.getIngestTokenEstimator());
        }
        if (null == kbEditReq.getId() || kbEditReq.getId() < 1) {
            User user = ThreadContext.getCurrentUser();
            knowledgeBase.setUuid(UuidUtil.createShort());
            knowledgeBase.setOwnerId(user.getId());
            knowledgeBase.setOwnerUuid(user.getUuid());
            knowledgeBase.setOwnerName(user.getName());
            knowledgeBase.setIsSystem(Boolean.TRUE.equals(user.getIsAdmin()) && Boolean.TRUE.equals(kbEditReq.getIsSystem()));
            knowledgeBase.setIsEnabled(kbEditReq.getIsEnabled() == null || kbEditReq.getIsEnabled());
            applyOwnershipOnCreate(knowledgeBase, kbEditReq, user);
            knowledgeBaseMapper.insert(knowledgeBase);
        } else {
            // Settings changes reach every member of a team knowledge base, so
            // they are management-grade rather than content-write-grade.
            authorizationService.checkManagePrivilege(kbEditReq.getId(), null);
            knowledgeBase.setId(kbEditReq.getId());
            KnowledgeBase existing = knowledgeBaseMapper.selectById(kbEditReq.getId());
            knowledgeBase.setUuid(existing.getUuid());
            User user = ThreadContext.getCurrentUser();
            if (Boolean.TRUE.equals(user.getIsAdmin())) {
                knowledgeBase.setIsSystem(kbEditReq.getIsSystem() == null ? existing.getIsSystem() : kbEditReq.getIsSystem());
                knowledgeBase.setIsEnabled(kbEditReq.getIsEnabled() == null ? existing.getIsEnabled() : kbEditReq.getIsEnabled());
            } else {
                knowledgeBase.setIsSystem(existing.getIsSystem());
                knowledgeBase.setIsEnabled(existing.getIsEnabled());
            }
            applyOwnershipOnEdit(knowledgeBase, kbEditReq, existing, user);
            knowledgeBaseMapper.updateById(knowledgeBase);
        }
        return knowledgeBase;
    }

    /**
     * Save a knowledge base from the user-facing workspace. System knowledge
     * bases are an administration-only resource and must not be created,
     * converted, or edited through the user API, even when the signed-in user
     * also happens to be an administrator.
     */
    @Transactional
    public KnowledgeBase saveOrUpdateForUserWorkspace(KbEditReq kbEditReq) {
        if (kbEditReq.getId() != null && kbEditReq.getId() > 0) {
            KnowledgeBase existing = knowledgeBaseMapper.selectById(kbEditReq.getId());
            if (existing == null || Boolean.TRUE.equals(existing.getIsSystem())) {
                throw new BaseException(A_DATA_NOT_FOUND);
            }
            authorizationService.checkUserWorkspaceWritePrivilege(existing.getUuid());
        } else if (KbOwnerTypeEnum.COMPANY == parseOwnerType(kbEditReq.getOwnerType())) {
            // Company KBs are maintained through the admin workbench only; the
            // user workspace never creates them, not even for an admin session.
            throw new BaseException(A_USER_NOT_AUTH);
        }
        kbEditReq.setIsSystem(false);
        return saveOrUpdate(kbEditReq);
    }

    public boolean softDelete(String uuid) {
        // Removing a knowledge base is a management-grade act: for team KBs only
        // the team OWNER (or an administrator) may delete it.
        authorizationService.checkManagePrivilege(null, uuid);
        KnowledgeBase knowledgeBase = authorizationService.getOrThrow(uuid);
        if (Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            // A system KB may be disabled through edit, but must never be removed.
            throw new BaseException(A_PARAMS_ERROR);
        }
        // The management action itself must succeed first; every derived store
        // is cleaned up afterwards, best effort, so its failure can neither
        // undo the deletion nor affect the returned result.
        boolean deleted = knowledgeBaseMapper.delete(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getUuid, uuid)) > 0;
        if (deleted) {
            cleanupService.cleanupDeletedKnowledgeBase(knowledgeBase);
        }
        return deleted;
    }

    /** Deletes a normal user knowledge base through the user-facing workspace only. */
    public boolean softDeleteForUserWorkspace(String uuid) {
        authorizationService.checkUserWorkspaceWritePrivilege(uuid);
        return softDelete(uuid);
    }

    /**
     * Transfers a knowledge base between PERSONAL and TEAM ownership.
     * PERSONAL->TEAM requires the caller to hold MANAGE on the KB and OWNER in
     * the target team; TEAM->PERSONAL requires team OWNER and re-points owner_*
     * to the caller so personal semantics (lists, indexing lock, ext keys)
     * follow the new owner. COMPANY KBs never participate in transfers.
     */
    @Transactional
    public KnowledgeBase transfer(KbTransferReq transferReq) {
        User user = ThreadContext.getCurrentUser();
        if (null == user) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        KnowledgeBase knowledgeBase = authorizationService.getOrThrow(transferReq.getKbUuid());
        if (Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            // System KBs sit outside the tier model; do not disclose details.
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        // Indexing is serialized per creator id. Moving a KB mid-index would
        // orphan the running job's lock and confuse polling clients.
        if (indexingTaskPort != null && indexingTaskPort.isOwnerIndexing(knowledgeBase.getOwnerId())) {
            throw new BaseException(A_DOC_INDEX_DOING);
        }
        KbOwnerTypeEnum from = parseOwnerType(knowledgeBase.getOwnerType());
        KbOwnerTypeEnum to = parseOwnerType(transferReq.getOwnerType());
        if (from == to || KbOwnerTypeEnum.COMPANY == from || KbOwnerTypeEnum.COMPANY == to) {
            throw new BaseException(A_KB_TRANSFER_FORBIDDEN);
        }
        if (KbOwnerTypeEnum.PERSONAL == from) {
            if (!knowledgeBaseAccessService.canManage(user, knowledgeBase)) {
                throw new BaseException(A_USER_NOT_AUTH);
            }
            if (StringUtils.isBlank(transferReq.getTeamUuid())) {
                throw new BaseException(A_PARAMS_ERROR);
            }
            Team targetTeam = getTeamOrThrow(transferReq.getTeamUuid());
            if (TeamRoleEnum.OWNER != knowledgeBaseAccessService.teamRole(targetTeam.getId(), user.getId())) {
                throw new BaseException(A_USER_NOT_AUTH);
            }
            knowledgeBase.setOwnerType(KbOwnerTypeEnum.TEAM.getValue());
            knowledgeBase.setTeamId(targetTeam.getId());
        } else {
            if (!knowledgeBaseAccessService.canManage(user, knowledgeBase)) {
                throw new BaseException(A_USER_NOT_AUTH);
            }
            knowledgeBase.setOwnerType(KbOwnerTypeEnum.PERSONAL.getValue());
            knowledgeBase.setTeamId(0L);
            knowledgeBase.setOwnerId(user.getId());
            knowledgeBase.setOwnerUuid(user.getUuid());
            knowledgeBase.setOwnerName(user.getName());
        }
        knowledgeBaseMapper.updateById(knowledgeBase);
        log.info("Knowledge base ownership transferred, kbUuid:{}, {} -> {}, operatorId:{}",
                knowledgeBase.getUuid(), from.getValue(), to.getValue(), user.getId());
        return knowledgeBase;
    }

    private void applyOwnershipOnCreate(KnowledgeBase knowledgeBase, KbEditReq kbEditReq, User user) {
        if (Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            knowledgeBase.setOwnerType(KbOwnerTypeEnum.PERSONAL.getValue());
            knowledgeBase.setTeamId(0L);
            knowledgeBase.setCompanyScope(KbCompanyScopeEnum.STAFF.getValue());
            return;
        }
        KbOwnerTypeEnum ownerType = parseOwnerType(kbEditReq.getOwnerType());
        switch (ownerType) {
            case PERSONAL -> {
                knowledgeBase.setOwnerType(KbOwnerTypeEnum.PERSONAL.getValue());
                knowledgeBase.setTeamId(0L);
                knowledgeBase.setCompanyScope(KbCompanyScopeEnum.STAFF.getValue());
            }
            case TEAM -> {
                if (StringUtils.isBlank(kbEditReq.getTeamUuid())) {
                    throw new BaseException(A_PARAMS_ERROR);
                }
                Team team = getTeamOrThrow(kbEditReq.getTeamUuid());
                TeamRoleEnum teamRole = knowledgeBaseAccessService.teamRole(team.getId(), user.getId());
                if (null == teamRole) {
                    throw new BaseException(A_TEAM_NOT_MEMBER);
                }
                if (TeamRoleEnum.READER == teamRole) {
                    throw new BaseException(A_USER_NOT_AUTH);
                }
                knowledgeBase.setOwnerType(KbOwnerTypeEnum.TEAM.getValue());
                knowledgeBase.setTeamId(team.getId());
                knowledgeBase.setCompanyScope(KbCompanyScopeEnum.STAFF.getValue());
            }
            case COMPANY -> {
                if (!Boolean.TRUE.equals(user.getIsAdmin())) {
                    throw new BaseException(A_USER_NOT_AUTH);
                }
                knowledgeBase.setOwnerType(KbOwnerTypeEnum.COMPANY.getValue());
                knowledgeBase.setTeamId(0L);
                knowledgeBase.setCompanyScope(parseCompanyScope(kbEditReq.getCompanyScope()).getValue());
            }
        }
    }

    private void applyOwnershipOnEdit(KnowledgeBase knowledgeBase, KbEditReq kbEditReq,
                                      KnowledgeBase existing, User user) {
        if (Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            knowledgeBase.setOwnerType(KbOwnerTypeEnum.PERSONAL.getValue());
            knowledgeBase.setTeamId(0L);
            knowledgeBase.setCompanyScope(KbCompanyScopeEnum.STAFF.getValue());
            return;
        }
        KbOwnerTypeEnum current = parseOwnerType(existing.getOwnerType());
        KbOwnerTypeEnum requested = StringUtils.isBlank(kbEditReq.getOwnerType())
                ? current
                : parseOwnerType(kbEditReq.getOwnerType());
        if (current == requested || !Boolean.TRUE.equals(user.getIsAdmin())) {
            knowledgeBase.setOwnerType(current.getValue());
            knowledgeBase.setTeamId(existing.getTeamId());
            if (KbOwnerTypeEnum.COMPANY == current && Boolean.TRUE.equals(user.getIsAdmin())) {
                knowledgeBase.setCompanyScope(editCompanyScope(kbEditReq.getCompanyScope(), existing.getCompanyScope()));
            } else {
                knowledgeBase.setCompanyScope(KbOwnerTypeEnum.COMPANY == current
                        ? storedScopeOrStaff(existing.getCompanyScope())
                        : KbCompanyScopeEnum.STAFF.getValue());
            }
            return;
        }
        if (KbOwnerTypeEnum.TEAM == current || KbOwnerTypeEnum.TEAM == requested) {
            throw new BaseException(A_KB_TRANSFER_FORBIDDEN);
        }
        knowledgeBase.setOwnerType(requested.getValue());
        knowledgeBase.setTeamId(0L);
        knowledgeBase.setCompanyScope(KbOwnerTypeEnum.COMPANY == requested
                ? editCompanyScope(kbEditReq.getCompanyScope(), existing.getCompanyScope())
                : KbCompanyScopeEnum.STAFF.getValue());
    }

    /**
     * Resolves a team by uuid for tier wiring (create/transfer), taking a row
     * lock (SELECT ... FOR UPDATE) that serializes team-KB creation/transfer
     * against team deletion and member removal.
     */
    private Team getTeamOrThrow(String uuid) {
        Team team = ChainWrappers.lambdaQueryChain(teamMapper)
                .eq(Team::getUuid, uuid)
                .last("for update")
                .one();
        if (null == team) {
            throw new BaseException(A_TEAM_NOT_FOUND);
        }
        return team;
    }

    private KbOwnerTypeEnum parseOwnerType(String ownerType) {
        if (StringUtils.isBlank(ownerType)) {
            return KbOwnerTypeEnum.PERSONAL;
        }
        KbOwnerTypeEnum parsed = KbOwnerTypeEnum.getByValue(ownerType);
        if (null == parsed) {
            throw new BaseException(A_KB_OWNER_TYPE_INVALID);
        }
        return parsed;
    }

    private KbCompanyScopeEnum parseCompanyScope(String companyScope) {
        if (StringUtils.isBlank(companyScope)) {
            return KbCompanyScopeEnum.STAFF;
        }
        KbCompanyScopeEnum parsed = KbCompanyScopeEnum.getByValue(companyScope);
        if (null == parsed) {
            throw new BaseException(A_PARAMS_ERROR);
        }
        return parsed;
    }

    private String editCompanyScope(String requested, String existing) {
        return StringUtils.isBlank(requested)
                ? storedScopeOrStaff(existing)
                : parseCompanyScope(requested).getValue();
    }

    private String storedScopeOrStaff(String companyScope) {
        KbCompanyScopeEnum parsed = KbCompanyScopeEnum.getByValue(companyScope);
        return null == parsed ? KbCompanyScopeEnum.STAFF.getValue() : parsed.getValue();
    }
}
