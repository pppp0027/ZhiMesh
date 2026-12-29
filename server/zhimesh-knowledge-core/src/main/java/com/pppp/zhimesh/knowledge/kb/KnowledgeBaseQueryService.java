package com.pppp.zhimesh.knowledge.kb;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbSearchReq;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.kernel.enums.KbAccessType;
import com.pppp.zhimesh.kernel.enums.KbCompanyScopeEnum;
import com.pppp.zhimesh.kernel.enums.KbOwnerTypeEnum;
import com.pppp.zhimesh.kernel.enums.TeamRoleEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.util.LocalDateTimeUtil;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.entity.Team;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.mapper.TeamMapper;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.platform.util.MPPageUtil;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;

/**
 * Read-only query and catalog projection service for knowledge bases.
 */
@Service
public class KnowledgeBaseQueryService {

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final TeamMapper teamMapper;
    private final KnowledgeBaseAccessService knowledgeBaseAccessService;

    public KnowledgeBaseQueryService(KnowledgeBaseMapper knowledgeBaseMapper,
                                     TeamMapper teamMapper,
                                     KnowledgeBaseAccessService knowledgeBaseAccessService) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.teamMapper = teamMapper;
        this.knowledgeBaseAccessService = knowledgeBaseAccessService;
    }

    public KnowledgeBase getById(Long id) {
        return knowledgeBaseMapper.selectById(id);
    }

    public KnowledgeBase getByUuidForUpdate(String kbUuid) {
        return ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                .eq(KnowledgeBase::getUuid, kbUuid)
                .last("FOR UPDATE")
                .oneOpt()
                .orElseThrow(() -> new BaseException(A_DATA_NOT_FOUND));
    }

    public Page<KbInfoResp> searchMine(String keyword, Boolean includeVisible, Integer currentPage, Integer pageSize) {
        User user = ThreadContext.getCurrentUser();
        // The user workspace never lists system knowledge bases. Administrators
        // manage those through /admin/kb, not through the regular user UI.
        Page<KbInfoResp> result = knowledgeBaseMapper.searchByUser(
                new Page<>(currentPage, pageSize), user.getId(), keyword, includeVisible,
                Boolean.TRUE.equals(user.getIsAdmin()));
        fillAccessLevel(user, result.getRecords());
        return result;
    }

    /**
     * Lists the team knowledge bases of the caller's teams. Membership is the
     * access grant; each row carries the team identity, the caller's team role
     * and the derived access level for frontend gating.
     */
    public Page<KbInfoResp> searchTeamForUser(String keyword, Integer currentPage, Integer pageSize) {
        User user = ThreadContext.getCurrentUser();
        Page<KbInfoResp> result = knowledgeBaseMapper.searchTeamKbByUser(
                new Page<>(currentPage, pageSize), user.getId(), keyword);
        for (KbInfoResp kb : result.getRecords()) {
            // myRole already came from the join; map it to the access level
            // without a second membership query per row.
            TeamRoleEnum role = TeamRoleEnum.getByValue(kb.getMyRole());
            kb.setAccessLevel(role == null
                    ? KbAccessType.READ.name()
                    : switch (role) {
                        case OWNER -> KbAccessType.MANAGE.name();
                        case CONTRIBUTOR -> KbAccessType.WRITE.name();
                        case READER -> KbAccessType.READ.name();
                    });
        }
        return result;
    }

    /**
     * Lists company knowledge bases for the user workspace's dedicated company
     * section. STAFF scope is readable by every logged-in user; EXECUTIVE rows
     * stay admin-only and are filtered out for everyone else. Only admins manage.
     */
    public Page<KbInfoResp> searchCompanyForUserWorkspace(String keyword, Integer currentPage, Integer pageSize) {
        Page<KbInfoResp> result = new Page<>();
        LambdaQueryWrapper<KnowledgeBase> wrapper = new LambdaQueryWrapper<>();
        User user = ThreadContext.getCurrentUser();
        boolean isAdmin = user != null && Boolean.TRUE.equals(user.getIsAdmin());
        wrapper.eq(KnowledgeBase::getOwnerType, KbOwnerTypeEnum.COMPANY.getValue())
                .and(item -> item.eq(KnowledgeBase::getIsSystem, false)
                        .or()
                        .isNull(KnowledgeBase::getIsSystem));
        if (!isAdmin) {
            wrapper.eq(KnowledgeBase::getCompanyScope, KbCompanyScopeEnum.STAFF.getValue());
        }
        if (StringUtils.isNotBlank(keyword)) {
            wrapper.like(KnowledgeBase::getTitle, keyword);
        }
        wrapper.orderByDesc(KnowledgeBase::getUpdateTime);
        Page<KnowledgeBase> knowledgeBasePage = knowledgeBaseMapper.selectPage(new Page<>(currentPage, pageSize), wrapper);
        MPPageUtil.convertToPage(knowledgeBasePage, result, KbInfoResp.class, null);
        String accessLevel = isAdmin ? KbAccessType.MANAGE.name() : KbAccessType.READ.name();
        result.getRecords().forEach(kb -> kb.setAccessLevel(accessLevel));
        return result;
    }

    public Page<KbInfoResp> search(KbSearchReq req, Integer currentPage, Integer pageSize) {
        Page<KbInfoResp> result = new Page<>();
        LambdaQueryWrapper<KnowledgeBase> wrapper = new LambdaQueryWrapper<>();
        if (StringUtils.isNotBlank(req.getTitle())) {
            wrapper.like(KnowledgeBase::getTitle, req.getTitle());
        }
        if (StringUtils.isNotBlank(req.getOwnerName())) {
            wrapper.like(KnowledgeBase::getOwnerName, req.getOwnerName());
        }
        if (StringUtils.isNotBlank(req.getCompanyScope())) {
            wrapper.eq(KnowledgeBase::getCompanyScope, req.getCompanyScope());
        }
        if (null != req.getIsSystem()) {
            wrapper.eq(KnowledgeBase::getIsSystem, req.getIsSystem());
        }
        if (null != req.getIsEnabled()) {
            wrapper.eq(KnowledgeBase::getIsEnabled, req.getIsEnabled());
        }
        if (StringUtils.isNotBlank(req.getOwnerType())) {
            wrapper.eq(KnowledgeBase::getOwnerType, req.getOwnerType());
        }
        if (null != req.getMinItemCount()) {
            wrapper.ge(KnowledgeBase::getItemCount, req.getMinItemCount());
        }
        if (null != req.getMinEmbeddingCount()) {
            wrapper.ge(KnowledgeBase::getEmbeddingCount, req.getMinEmbeddingCount());
        }
        if (null != req.getCreateTime() && req.getCreateTime().length == 2) {
            wrapper.between(KnowledgeBase::getCreateTime,
                    LocalDateTimeUtil.parse(req.getCreateTime()[0]),
                    LocalDateTimeUtil.parse(req.getCreateTime()[1]));
        }
        if (null != req.getUpdateTime() && req.getUpdateTime().length == 2) {
            wrapper.between(KnowledgeBase::getUpdateTime,
                    LocalDateTimeUtil.parse(req.getUpdateTime()[0]),
                    LocalDateTimeUtil.parse(req.getUpdateTime()[1]));
        }
        wrapper.orderByDesc(KnowledgeBase::getStarCount, KnowledgeBase::getUpdateTime);
        Page<KnowledgeBase> knowledgeBasePage = knowledgeBaseMapper.selectPage(new Page<>(currentPage, pageSize), wrapper);
        MPPageUtil.convertToPage(knowledgeBasePage, result, KbInfoResp.class, null);
        fillTeamNames(result.getRecords());
        return result;
    }

    public List<KbInfoResp> listByIds(List<Long> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return Collections.emptyList();
        }
        List<KnowledgeBase> knowledgeBases = knowledgeBaseMapper.selectByIds(ids);
        return MPPageUtil.convertToList(knowledgeBases, KbInfoResp.class);
    }

    public List<KbInfoResp> listByUuids(Collection<String> uuids) {
        if (CollectionUtils.isEmpty(uuids)) {
            return Collections.emptyList();
        }
        List<KnowledgeBase> knowledgeBases = ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                .in(KnowledgeBase::getUuid, uuids)
                .list();
        return MPPageUtil.convertToList(knowledgeBases, KbInfoResp.class);
    }

    /** Return only active, enabled system KB ids selected by an administrator. */
    public List<Long> filterEnabledSystemIds(List<Long> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return Collections.emptyList();
        }
        return ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                .in(KnowledgeBase::getId, ids)
                .eq(KnowledgeBase::getIsSystem, true)
                .eq(KnowledgeBase::getIsEnabled, true)
                .list()
                .stream()
                .map(KnowledgeBase::getId)
                .toList();
    }

    public long countForTeam(Long teamId) {
        return ChainWrappers.lambdaQueryChain(knowledgeBaseMapper)
                .eq(KnowledgeBase::getTeamId, teamId)
                .count();
    }

    public int countTodayCreated() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime beginTime = LocalDateTime.of(now.getYear(), now.getMonth(), now.getDayOfMonth(), 0, 0, 0);
        LocalDateTime endTime = beginTime.plusDays(1);
        return knowledgeBaseMapper.countCreatedByTimePeriod(beginTime, endTime);
    }

    public int countAllCreated() {
        return knowledgeBaseMapper.countAllCreated();
    }

    private void fillAccessLevel(User user, List<KbInfoResp> records) {
        for (KbInfoResp kb : records) {
            kb.setAccessLevel(knowledgeBaseAccessService.resolve(user, kb).name());
        }
    }

    private void fillTeamNames(List<KbInfoResp> records) {
        List<Long> teamIds = records.stream()
                .filter(kb -> KbOwnerTypeEnum.TEAM.getValue().equals(kb.getOwnerType()))
                .map(KbInfoResp::getTeamId)
                .filter(id -> id != null && id > 0)
                .distinct()
                .toList();
        if (teamIds.isEmpty()) {
            return;
        }
        Map<Long, String> teamNames = teamMapper.selectByIds(teamIds).stream()
                .collect(Collectors.toMap(Team::getId, Team::getName, (a, b) -> a));
        records.forEach(kb -> {
            if (KbOwnerTypeEnum.TEAM.getValue().equals(kb.getOwnerType()) && teamNames.containsKey(kb.getTeamId())) {
                kb.setTeamName(teamNames.get(kb.getTeamId()));
            }
        });
    }
}
