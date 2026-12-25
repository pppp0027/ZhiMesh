package com.pppp.zhimesh.common.knowledge.service;

import com.pppp.zhimesh.common.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.common.indexing.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.common.knowledge.entity.KnowledgeBaseStar;
import com.pppp.zhimesh.common.knowledge.rag.GraphRag;
import com.pppp.zhimesh.common.knowledge.rag.GraphRagContext;
import com.pppp.zhimesh.common.platform.entity.Team;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.platform.service.AiModelService;
import com.pppp.zhimesh.common.platform.service.FileService;
import com.pppp.zhimesh.common.platform.util.MPPageUtil;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.LocalDateTimeUtil;
import com.pppp.zhimesh.kernel.util.UuidUtil;

import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort.ParsedDocument;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbSearchReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;

import com.pppp.zhimesh.kernel.enums.KbAccessType;
import com.pppp.zhimesh.kernel.enums.KbCompanyScopeEnum;
import com.pppp.zhimesh.kernel.enums.KbOwnerTypeEnum;
import com.pppp.zhimesh.kernel.enums.TeamRoleEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.file.FileOperatorContext;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.common.indexing.port.LocalIndexingTaskPort;
import com.pppp.zhimesh.common.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.common.knowledge.mapper.KnowledgeBaseMapper;
import com.pppp.zhimesh.common.platform.mapper.TeamMapper;

import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25IndexService;
import com.pppp.zhimesh.common.knowledge.rag.profile.KnowledgeRouteProfileCoordinator;
import com.pppp.zhimesh.common.knowledge.service.embedding.IKnowledgeEmbeddingService;

import dev.langchain4j.data.document.Document;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE;
import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.*;

@Slf4j
@Service
public class KnowledgeBaseService extends ServiceImpl<KnowledgeBaseMapper, KnowledgeBase> {

    @Lazy
    @Resource
    private KnowledgeBaseService self;

    @Lazy
    @Resource
    private IndexingTaskPort indexingTaskPort;

    @Lazy
    @Resource
    private PersistentIndexTaskDispatcher persistentIndexTaskDispatcher;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private KnowledgeBaseItemService knowledgeBaseItemService;

    @Resource
    private Bm25IndexService bm25IndexService;

    @Resource
    private CanonicalChunkIndexService canonicalChunkIndexService;

    @Resource
    private KnowledgeBaseStarService knowledgeBaseStarRecordService;

    @Resource
    private FileService fileService;

    @Lazy
    @Resource
    private KnowledgeWritePort knowledgeWritePort;

    @Resource
    private AiModelService aiModelService;

    @Resource
    private IKnowledgeEmbeddingService embeddingService;

    @Resource
    private KnowledgeRouteProfileCoordinator routeProfileCoordinator;

    @Resource
    private KnowledgeBaseAccessService knowledgeBaseAccessService;

    // Team lookup goes through TeamMapper (not TeamService): injecting the
    // service here would close the cycle KnowledgeBaseService -> TeamService ->
    // UserService -> CharacterService -> ... -> KnowledgeBaseService.
    @Resource
    private TeamMapper teamMapper;

    @Transactional
    public KnowledgeBase saveOrUpdate(KbEditReq kbEditReq) {
        KnowledgeBase knowledgeBase = new KnowledgeBase();
        BeanUtils.copyProperties(kbEditReq, knowledgeBase, "id", "uuid", "ingestTokenizer", "ingestEmbeddingModel", "isSystem", "isEnabled", "ownerType", "teamUuid", "companyScope");
        if (null != kbEditReq.getIngestModelId() && kbEditReq.getIngestModelId() > 0) {
            knowledgeBase.setIngestModelName(aiModelService.getByIdOrThrow(kbEditReq.getIngestModelId()).getName());
        } else {
            //????????????????????????????????????LLM????????????????????????????????????
            LLMContext.getFirstEnableAndFree().ifPresent(llmService -> {
                knowledgeBase.setIngestModelName(llmService.getAiModel().getName());
                knowledgeBase.setIngestModelId(llmService.getAiModel().getId());
            });
        }
        if (StringUtils.isNotBlank(kbEditReq.getIngestTokenEstimator()) && ZhiMeshConstant.TokenEstimator.ALL.contains(kbEditReq.getIngestTokenEstimator())) {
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
            baseMapper.insert(knowledgeBase);
        } else {
            // Settings changes reach every member of a team knowledge base, so
            // they are management-grade rather than content-write-grade.
            checkManagePrivilege(kbEditReq.getId(), null);
            knowledgeBase.setId(kbEditReq.getId());
            KnowledgeBase existing = getById(kbEditReq.getId());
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
            baseMapper.updateById(knowledgeBase);
        }
        return knowledgeBase;
    }

    /**
     * Resolve ownership for a new knowledge base. COMPANY is an administration
     * tier (only an admin session may create it); TEAM requires the creator to
     * already be a member of the target team so the new KB is immediately
     * reachable for them. owner_* keeps recording the creator for audit.
     */
    private void applyOwnershipOnCreate(KnowledgeBase knowledgeBase, KbEditReq kbEditReq, User user) {
        if (Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            // System KBs sit outside the three-tier model; role binding is the grant.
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
                // READER resolves to READ only; a team KB created by a READER would
                // be unwritable by its own creator (WRITE checks reject), so
                // creation is refused at the entrance.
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

    /**
     * Ownership tier never changes through edit: regular users keep the stored
     * value (the request field is ignored to prevent tampering) and admins may
     * only flip between PERSONAL and COMPANY. TEAM ownership moves exclusively
     * through the user-side transfer endpoint. Company scope follows the tier:
     * it stays editable on COMPANY rows for admins and is pinned to STAFF
     * everywhere else (mirroring the ck_kb_company_scope CHECK).
     */
    private void applyOwnershipOnEdit(KnowledgeBase knowledgeBase, KbEditReq kbEditReq, KnowledgeBase existing, User user) {
        if (Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            // System KBs sit outside the three-tier model regardless of the request.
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
                // Administrators may retune the scope of an existing company KB.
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
        // Entering COMPANY honors the requested scope; leaving it pins STAFF.
        knowledgeBase.setCompanyScope(KbOwnerTypeEnum.COMPANY == requested
                ? editCompanyScope(kbEditReq.getCompanyScope(), existing.getCompanyScope())
                : KbCompanyScopeEnum.STAFF.getValue());
    }

    /** Blank owner types mean PERSONAL (legacy default); unknown values are rejected. */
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

    /** Blank scopes mean STAFF (column default); unknown values are rejected. */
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

    /** Edit semantics: a blank request keeps the stored scope, otherwise the parsed one wins. */
    private String editCompanyScope(String requested, String existing) {
        return StringUtils.isBlank(requested)
                ? storedScopeOrStaff(existing)
                : parseCompanyScope(requested).getValue();
    }

    private String storedScopeOrStaff(String companyScope) {
        KbCompanyScopeEnum parsed = KbCompanyScopeEnum.getByValue(companyScope);
        return null == parsed ? KbCompanyScopeEnum.STAFF.getValue() : parsed.getValue();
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
            KnowledgeBase existing = getById(kbEditReq.getId());
            if (existing == null || Boolean.TRUE.equals(existing.getIsSystem())) {
                throw new BaseException(A_DATA_NOT_FOUND);
            }
            checkUserWorkspaceWritePrivilege(existing.getUuid());
        } else if (KbOwnerTypeEnum.COMPANY == parseOwnerType(kbEditReq.getOwnerType())) {
            // Company KBs are maintained through the admin workbench only; the
            // user workspace never creates them, not even for an admin session.
            throw new BaseException(A_USER_NOT_AUTH);
        }
        kbEditReq.setIsSystem(false);
        return saveOrUpdate(kbEditReq);
    }

    public List<KbUploadResult> uploadDocs(String kbUuid, Boolean indexAfterUpload, MultipartFile[] docs,
                                           List<String> indexTypes, boolean userWorkspaceOnly) {
        if (ArrayUtils.isEmpty(docs)) {
            return Collections.emptyList();
        }
        knowledgeWritePort.checkUpload(kbUuid, userWorkspaceOnly);
        List<KbUploadResult> result = new ArrayList<>();
        List<String> parsedItemUuids = new ArrayList<>();
        for (MultipartFile doc : docs) {
            try {
                // Parse every file first. Starting one asynchronous indexing job per
                // file would make later files collide with the user's active-job lock.
                UploadedDocument uploaded = parseAndStore(kbUuid, doc, userWorkspaceOnly);
                boolean parsed = uploaded.itemUuid() != null;
                if (parsed) {
                    parsedItemUuids.add(uploaded.itemUuid());
                }
                result.add(KbUploadResult.builder()
                        .fileName(doc.getOriginalFilename())
                        .fileUuid(uploaded.file().getUuid())
                        .itemUuid(uploaded.itemUuid())
                        .parsed(parsed)
                        .indexQueued(false)
                        .message(parsed ? "PARSED" : "UNSUPPORTED_OR_EMPTY")
                        .build());
            } catch (Exception e) {
                log.warn("uploadDocs fail,fileName:{}", doc.getOriginalFilename(), e);
                result.add(KbUploadResult.builder()
                        .fileName(doc.getOriginalFilename())
                        .parsed(false)
                        .indexQueued(false)
                        .message("UPLOAD_OR_PARSE_FAILED")
                        .build());
            }
        }
        if (Boolean.TRUE.equals(indexAfterUpload) && !indexTypes.isEmpty() && !parsedItemUuids.isEmpty()) {
            try {
                enqueueUploaded(parsedItemUuids, indexTypes, userWorkspaceOnly);
                result.stream()
                        .filter(KbUploadResult::isParsed)
                        .forEach(item -> item.setIndexQueued(true));
            } catch (Exception e) {
                log.warn("batch upload parsed successfully but indexing queue failed,kbUuid:{}", kbUuid, e);
                result.stream()
                        .filter(KbUploadResult::isParsed)
                        .forEach(item -> item.setMessage("INDEX_QUEUE_FAILED"));
            }
        }
        return result;
    }

    public ZhiMeshFile uploadDoc(String kbUuid, Boolean indexAfterUpload, MultipartFile doc,
                                  List<String> indexTypes, boolean userWorkspaceOnly) {
        knowledgeWritePort.checkUpload(kbUuid, userWorkspaceOnly);
        try {
            UploadedDocument uploaded = parseAndStore(kbUuid, doc, userWorkspaceOnly);
            if (uploaded.itemUuid() != null && Boolean.TRUE.equals(indexAfterUpload)) {
                enqueueUploaded(List.of(uploaded.itemUuid()), indexTypes, userWorkspaceOnly);
            }
            return uploaded.file();
        } catch (Exception exception) {
            log.warn("Upload failed for kbUuid:{}", kbUuid, exception);
            throw new BaseException(A_UPLOAD_FAIL);
        }
    }

    private record UploadedDocument(ZhiMeshFile file, String itemUuid) {}

    private UploadedDocument parseAndStore(String kbUuid, MultipartFile doc, boolean userWorkspaceOnly) throws Exception {
        ZhiMeshFile file = fileService.saveFile(doc, false);
        Document document = FileOperatorContext.loadDocument(file);
        if (document == null) {
            return new UploadedDocument(file, null);
        }
        String itemUuid = UuidUtil.createShort();
        ParsedDocument parsed = new ParsedDocument(kbUuid, itemUuid, file.getId(), doc.getOriginalFilename(),
                document.text().replace("\u0000", ""), userWorkspaceOnly);
        knowledgeWritePort.storeDocument(parsed);
        file.setPath(FileOperatorContext.getFileUrl(file));
        return new UploadedDocument(file, itemUuid);
    }

    private void enqueueUploaded(List<String> itemUuids, List<String> indexTypes, boolean userWorkspaceOnly) {
        KnowledgeItemsIndexingCommand command = KnowledgeItemsIndexingCommand.builder()
                .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                .itemUuids(itemUuids)
                .indexTypes(indexTypes)
                .userWorkspaceOnly(userWorkspaceOnly)
                .traceId(TraceContext.current())
                .idempotencyKey(itemUuids.get(0))
                .build();
        if (!indexingTaskPort.submitItems(command).submitted()) {
            throw new BaseException(A_UPLOAD_FAIL);
        }
    }

    /**
     * Submits full-KB indexing via {@link IndexingTaskPort}.
     */
    public boolean indexing(String kbUuid, List<String> indexTypes) {
        return resolveIndexingTaskPort().submitKnowledgeBase(KnowledgeBaseIndexingCommand.builder()
                        .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                        .kbUuid(kbUuid)
                        .indexTypes(indexTypes)
                        .userWorkspaceOnly(false)
                        .traceId(TraceContext.current())
                        .build())
                .submitted();
    }

    /**
     * Submits item-subset indexing via {@link IndexingTaskPort}.
     */
    public boolean indexItems(List<String> itemUuids, List<String> indexTypes) {
        return resolveIndexingTaskPort().submitItems(KnowledgeItemsIndexingCommand.builder()
                        .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                        .itemUuids(itemUuids)
                        .indexTypes(indexTypes)
                        .userWorkspaceOnly(false)
                        .traceId(TraceContext.current())
                        .build())
                .submitted();
    }

    /**
     * Reports whether the selection covers every item of one knowledge base.
     */
    boolean selectsAllKnowledgeBaseItems(String kbUuid, List<String> selectedUuids) {
        return new LocalIndexingTaskPort(baseMapper, knowledgeBaseItemService,
                knowledgeBaseAccessService, stringRedisTemplate)
                .selectsAllKnowledgeBaseItems(kbUuid, selectedUuids);
    }

    /** Index items from the user workspace only after excluding system KBs. */
    public boolean indexItemsForUserWorkspace(List<String> itemUuids, List<String> indexTypes) {
        return resolveIndexingTaskPort().submitItems(KnowledgeItemsIndexingCommand.builder()
                        .principal(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                        .itemUuids(itemUuids)
                        .indexTypes(indexTypes)
                        .userWorkspaceOnly(true)
                        .traceId(TraceContext.current())
                        .build())
                .submitted();
    }

    /**
     * Checks whether the current user has no active indexing tasks.
     */
    public boolean checkIndexIsFinish() {
        return resolveIndexingTaskPort()
                .checkUserProgress(KnowledgePrincipal.from(ThreadContext.getCurrentUser()))
                .finished();
    }

    /**
     * Checks indexing state by knowledge base via {@link IndexingTaskPort}.
     */
    public boolean checkIndexIsFinish(String kbUuid) {
        return resolveIndexingTaskPort()
                .checkKnowledgeBaseProgress(KnowledgePrincipal.from(ThreadContext.getCurrentUser()), kbUuid)
                .finished();
    }

    private IndexingTaskPort resolveIndexingTaskPort() {
        return indexingTaskPort != null
                ? indexingTaskPort
                : new LocalIndexingTaskPort(baseMapper, knowledgeBaseItemService,
                knowledgeBaseAccessService, stringRedisTemplate);
    }

    public Page<KbInfoResp> searchMine(String keyword, Boolean includeVisible, Integer currentPage, Integer pageSize) {
        User user = ThreadContext.getCurrentUser();
        // The user workspace never lists system knowledge bases. Administrators
        // manage those through /admin/kb, not through the regular user UI.
        // KbInfoResp comes straight from the SQL (team rows carry teamName).
        Page<KbInfoResp> result = baseMapper.searchByUser(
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
        Page<KbInfoResp> result = baseMapper.searchTeamKbByUser(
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
        Page<KnowledgeBase> knowledgeBasePage = baseMapper.selectPage(new Page<>(currentPage, pageSize), wrapper);
        MPPageUtil.convertToPage(knowledgeBasePage, result, KbInfoResp.class, null);
        String accessLevel = isAdmin ? KbAccessType.MANAGE.name() : KbAccessType.READ.name();
        result.getRecords().forEach(kb -> kb.setAccessLevel(accessLevel));
        return result;
    }

    /** Fills the caller's effective access level so the frontend can gate actions. */
    private void fillAccessLevel(User user, List<KbInfoResp> records) {
        for (KbInfoResp kb : records) {
            kb.setAccessLevel(knowledgeBaseAccessService.resolve(user, kb).name());
        }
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
            wrapper.between(KnowledgeBase::getCreateTime, LocalDateTimeUtil.parse(req.getCreateTime()[0]), LocalDateTimeUtil.parse(req.getCreateTime()[1]));
        }
        if (null != req.getUpdateTime() && req.getUpdateTime().length == 2) {
            wrapper.between(KnowledgeBase::getUpdateTime, LocalDateTimeUtil.parse(req.getUpdateTime()[0]), LocalDateTimeUtil.parse(req.getUpdateTime()[1]));
        }
        wrapper.orderByDesc(KnowledgeBase::getStarCount, KnowledgeBase::getUpdateTime);
        Page<KnowledgeBase> knowledgeBasePage = baseMapper.selectPage(new Page<>(currentPage, pageSize), wrapper);
        MPPageUtil.convertToPage(knowledgeBasePage, result, KbInfoResp.class, null);
        fillTeamNames(result.getRecords());
        return result;
    }

    /**
     * Resolves a team by uuid for tier wiring (create/transfer), taking a row
     * lock (SELECT ... FOR UPDATE) that serializes team-KB creation/transfer
     * against team deletion and member removal, so a team cannot be deleted
     * between the ownership check and the KB insert. Mirrors
     * {@link TeamService#lockOrThrow(String)}; exists to keep this service on
     * mappers only and out of the TeamService dependency cycle.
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

    public List<KbInfoResp> listByIds(List<Long> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return Collections.emptyList();
        }
        List<KnowledgeBase> knowledgeBases = baseMapper.selectByIds(ids);
        return MPPageUtil.convertToList(knowledgeBases, KbInfoResp.class);
    }

    public List<KbInfoResp> listByUuids(Collection<String> uuids) {
        if (CollectionUtils.isEmpty(uuids)) {
            return Collections.emptyList();
        }
        List<KnowledgeBase> knowledgeBases = lambdaQuery()
                .in(KnowledgeBase::getUuid, uuids)
                .list();
        return MPPageUtil.convertToList(knowledgeBases, KbInfoResp.class);
    }

    /** Return only active, enabled system KB ids selected by an administrator. */
    public List<Long> filterEnabledSystemIds(List<Long> ids) {
        if (CollectionUtils.isEmpty(ids)) {
            return Collections.emptyList();
        }
        return lambdaQuery()
                .in(KnowledgeBase::getId, ids)
                
                .eq(KnowledgeBase::getIsSystem, true)
                .eq(KnowledgeBase::getIsEnabled, true)
                .list()
                .stream()
                .map(KnowledgeBase::getId)
                .toList();
    }

    public boolean softDelete(String uuid) {
        // Removing a knowledge base is a management-grade act: for team KBs only
        // the team OWNER (or an administrator) may delete it.
        checkManagePrivilege(null, uuid);
        KnowledgeBase knowledgeBase = getOrThrow(uuid);
        if (Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            // A system KB may be disabled through edit, but must never be removed.
            throw new BaseException(A_PARAMS_ERROR);
        }
        // The management action itself must succeed first; every derived store
        // is cleaned up afterwards, best effort, so its failure can neither
        // undo the deletion nor affect the returned result.
        boolean deleted = baseMapper.delete(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getUuid, uuid)) > 0;
        if (deleted) {
            if (persistentIndexTaskDispatcher != null) {
                try {
                    persistentIndexTaskDispatcher.cancelActiveTasksForKnowledgeBase(uuid, "Knowledge base deleted");
                } catch (Exception exception) {
                    log.error("Unable to cancel persistent indexing tasks of deleted knowledge base, kbUuid:{}",
                            uuid, exception);
                }
            }
            routeProfileCoordinator.knowledgeBaseDeleted(uuid,
                    knowledgeBase.getRouteProfileActiveGeneration() == null
                            ? 0L : knowledgeBase.getRouteProfileActiveGeneration());
            // Physical files (adi_file rows plus the local/OSS objects) are
            // deliberately NOT removed here: files are deduplicated across
            // knowledge bases by sha256, so shared ownership cannot be decided
            // from one deleted knowledge base alone.
            cleanupKnowledgeBaseItems(uuid);
            cleanupKnowledgeBaseEmbeddings(uuid);
            cleanupKnowledgeBaseBm25Index(uuid);
            cleanupKnowledgeBaseCanonicalChunks(uuid);
            cleanupKnowledgeBaseGraph(uuid);
        }
        return deleted;
    }

    /**
     * Removes the deleted knowledge base's item rows. Best effort with its own
     * try/catch so a PostgreSQL hiccup cannot abort the remaining cleanups.
     */
    private void cleanupKnowledgeBaseItems(String kbUuid) {
        try {
            knowledgeBaseItemService.remove(new LambdaQueryWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getKbUuid, kbUuid));
        } catch (Exception exception) {
            log.error("Unable to delete items of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }

    /**
     * Removes the deleted knowledge base's whole vector footprint (pgvector
     * rows or neo4j embeddings). Best effort with its own try/catch.
     */
    private void cleanupKnowledgeBaseEmbeddings(String kbUuid) {
        try {
            embeddingService.deleteByKbUuid(kbUuid);
        } catch (Exception exception) {
            log.error("Unable to delete embeddings of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }

    /**
     * Removes the deleted knowledge base's BM25 lexical index (documents,
     * postings and FULLTEXT build bookkeeping). Best effort with its own
     * try/catch.
     */
    private void cleanupKnowledgeBaseBm25Index(String kbUuid) {
        try {
            bm25IndexService.deleteByKbUuid(kbUuid);
        } catch (Exception exception) {
            log.error("Unable to delete BM25 index of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }

    /**
     * Removes the deleted knowledge base's canonical chunks and chunk sets.
     * Reuse of equivalent chunk sets never crosses knowledge bases (the unique
     * key starts at kb_item_uuid, see CanonicalChunkIndexService#deleteByKbUuid),
     * so this cannot destroy another knowledge base's in-use snapshot. Best
     * effort with its own try/catch.
     */
    private void cleanupKnowledgeBaseCanonicalChunks(String kbUuid) {
        try {
            canonicalChunkIndexService.deleteByKbUuid(kbUuid);
        } catch (Exception exception) {
            log.error("Unable to delete canonical chunks of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }

    /**
     * Removes the deleted knowledge base's complete graph footprint. Best
     * effort: the row deletion must not be undone by a graph-store outage, and
     * a leftover vertex can no longer be reached because every retrieval
     * filter is scoped to living knowledge bases.
     */
    private void cleanupKnowledgeBaseGraph(String kbUuid) {
        GraphRag graphRag = GraphRagContext.get(KNOWLEDGE_BASE);
        if (null == graphRag) {
            return;
        }
        try {
            graphRag.cleanupKnowledgeBase(kbUuid);
        } catch (Exception exception) {
            log.error("Unable to clean graph of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }

    /** Deletes a normal user knowledge base through the user-facing workspace only. */
    public boolean softDeleteForUserWorkspace(String uuid) {
        checkUserWorkspaceWritePrivilege(uuid);
        return softDelete(uuid);
    }

    /**
     * Transfers a knowledge base between PERSONAL and TEAM ownership.
     * PERSONAL→TEAM requires the caller to hold MANAGE on the KB and OWNER in
     * the target team; TEAM→PERSONAL requires team OWNER and re-points owner_*
     * to the caller so personal semantics (lists, indexing lock, ext keys)
     * follow the new owner. COMPANY KBs never participate in transfers.
     */
    @Transactional
    public KnowledgeBase transfer(KbTransferReq transferReq) {
        User user = ThreadContext.getCurrentUser();
        if (null == user) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        KnowledgeBase knowledgeBase = getOrThrow(transferReq.getKbUuid());
        if (Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            // System KBs sit outside the tier model; do not disclose details.
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        // Indexing is serialized per creator id. Moving a KB mid-index would
        // orphan the running job's lock and confuse polling clients.
        if (resolveIndexingTaskPort().isOwnerIndexing(knowledgeBase.getOwnerId())) {
            throw new BaseException(A_DOC_INDEX_DOING);
        }
        KbOwnerTypeEnum from = parseOwnerType(knowledgeBase.getOwnerType());
        KbOwnerTypeEnum to = parseOwnerType(transferReq.getOwnerType());
        if (from == to || KbOwnerTypeEnum.COMPANY == from || KbOwnerTypeEnum.COMPANY == to) {
            throw new BaseException(A_KB_TRANSFER_FORBIDDEN);
        }
        if (KbOwnerTypeEnum.PERSONAL == from) {
            // PERSONAL → TEAM: the KB owner donates their library into a team
            // they own. Contributors do not get to relocate team scope alone.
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
            // TEAM → PERSONAL: the team OWNER pulls the KB out of the team and
            // becomes its personal owner (owner_* re-pointed).
            if (!knowledgeBaseAccessService.canManage(user, knowledgeBase)) {
                throw new BaseException(A_USER_NOT_AUTH);
            }
            knowledgeBase.setOwnerType(KbOwnerTypeEnum.PERSONAL.getValue());
            knowledgeBase.setTeamId(0L);
            knowledgeBase.setOwnerId(user.getId());
            knowledgeBase.setOwnerUuid(user.getUuid());
            knowledgeBase.setOwnerName(user.getName());
        }
        baseMapper.updateById(knowledgeBase);
        log.info("Knowledge base ownership transferred, kbUuid:{}, {} -> {}, operatorId:{}",
                knowledgeBase.getUuid(), from.getValue(), to.getValue(), user.getId());
        return knowledgeBase;
    }

    /**
     * Star or unstar
     *
     * @param user   ??????
     * @param kbUuid ?????????uuid
     * @return true:star;false:unstar
     */
    @Transactional
    public boolean toggleStar(User user, String kbUuid) {

        KnowledgeBase knowledgeBase = self.getOrThrow(kbUuid);
        boolean star;
        KnowledgeBaseStar oldRecord = knowledgeBaseStarRecordService.getRecord(user.getId(), kbUuid);
        if (null == oldRecord) {
            KnowledgeBaseStar starRecord = new KnowledgeBaseStar();
            starRecord.setUserId(user.getId());
            starRecord.setUserUuid(user.getUuid());
            starRecord.setKbId(knowledgeBase.getId());
            starRecord.setKbUuid(kbUuid);
            knowledgeBaseStarRecordService.save(starRecord);

            star = true;
        } else {
            knowledgeBaseStarRecordService.removeById(oldRecord.getId());
            star = false;
        }
        int starCount = star ? knowledgeBase.getStarCount() + 1 : knowledgeBase.getStarCount() - 1;
        ChainWrappers.lambdaUpdateChain(baseMapper)
                .eq(KnowledgeBase::getId, knowledgeBase.getId())
                .set(KnowledgeBase::getStarCount, starCount)
                .update();
        return star;
    }

    /** Adds or removes a star without allowing the user workspace to touch a system KB. */
    public boolean toggleStarForUserWorkspace(User user, String kbUuid) {
        checkReadPrivilege(kbUuid);
        return toggleStar(user, kbUuid);
    }

    public KnowledgeBase getOrThrow(String kbUuid) {
        return ChainWrappers.lambdaQueryChain(baseMapper)
                .eq(KnowledgeBase::getUuid, kbUuid)
                
                .oneOpt().orElseThrow(() -> new BaseException(A_DATA_NOT_FOUND));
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
     * Set update knowledge base stat signal
     *
     * @param kbUuid ?????????uuid
     */
    public void updateStatistic(String kbUuid) {
        stringRedisTemplate.opsForSet().add(KB_STATISTIC_RECALCULATE_SIGNAL, kbUuid);
    }

    public int countTodayCreated() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime beginTime = LocalDateTime.of(now.getYear(), now.getMonth(), now.getDayOfMonth(), 0, 0, 0);
        LocalDateTime endTime = beginTime.plusDays(1);
        return baseMapper.countCreatedByTimePeriod(beginTime, endTime);
    }

    public int countAllCreated() {
        return baseMapper.countAllCreated();
    }

    /**
     * Update knowledge base stat
     */
    public void updateStatistic() {
        try {
            Set<String> kbUuidList = stringRedisTemplate.opsForSet().members(KB_STATISTIC_RECALCULATE_SIGNAL);
            if (CollectionUtils.isEmpty(kbUuidList)) {
                return;
            }
            for (String kbUuid : kbUuidList) {
                try {
                    int embeddingCount = embeddingService.countByKbUuid(kbUuid);
                    baseMapper.updateStatByUuid(kbUuid, embeddingCount);
                } catch (Exception e) {
                    log.error("Failed to update knowledge base statistics, kbUuid:{}", kbUuid, e);
                } finally {
                    stringRedisTemplate.opsForSet().remove(KB_STATISTIC_RECALCULATE_SIGNAL, kbUuid);
                }
            }
        } catch (Exception e) {
            log.error("updateStatistic execution exception", e);
        }
    }

    /**
     * Management-grade authorization for settings changes and deletion. Team
     * knowledge-base settings affect every member, so only MANAGE level (personal
     * owner or team OWNER) may change them; administrators keep their bypass.
     */
    private void checkManagePrivilege(Long kbId, String kbUuid) {
        checkPrivilege(kbId, kbUuid, KbAccessType.MANAGE);
    }

    /** Write-grade authorization for content operations (upload, indexing). */
    public void checkWritePrivilege(Long kbId, String kbUuid) {
        checkPrivilege(kbId, kbUuid, KbAccessType.WRITE);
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
            kb = getById(kbId);
        } else {
            kb = ChainWrappers.lambdaQueryChain(baseMapper)
                    .eq(KnowledgeBase::getUuid, kbUuid)
                    .oneOpt()
                    .orElse(null);
        }
        if (kb == null || !knowledgeBaseAccessService.resolve(user, kb).satisfies(required)) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
    }

}
