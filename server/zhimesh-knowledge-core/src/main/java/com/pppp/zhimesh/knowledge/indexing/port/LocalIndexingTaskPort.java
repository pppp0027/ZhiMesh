package com.pppp.zhimesh.knowledge.indexing.port;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingProgressResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.knowledge.indexing.persistent.IndexTaskType;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexEnqueueResult;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskRepository;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseMapper;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseLegacyIndexingService;
import com.pppp.zhimesh.platform.util.BizPager;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_INDEXING;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DOC_INDEX_DOING;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_EXIST;

/**
 * In-process S2 implementation of {@link IndexingTaskPort} delegating directly
 * to {@link KnowledgeBaseItemService}. Preserves batch completion, creator-keyed
 * Redis concurrency guards, full-selection graphical wipe upgrades, and route
 * profile rebuild triggers.
 */
@Slf4j
@Component
public class LocalIndexingTaskPort implements IndexingTaskPort {

    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KnowledgeBaseItemService knowledgeBaseItemService;
    private final KnowledgeBaseLegacyIndexingService legacyIndexingService;
    private final KnowledgeBaseAccessService knowledgeBaseAccessService;
    private final StringRedisTemplate stringRedisTemplate;
    private final PersistentIndexTaskDispatcher persistentDispatcher;
    private final PersistentIndexTaskRepository persistentRepository;
    private final ZhiMeshProperties properties;

    public LocalIndexingTaskPort(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KnowledgeBaseItemService knowledgeBaseItemService,
            KnowledgeBaseLegacyIndexingService legacyIndexingService,
            KnowledgeBaseAccessService knowledgeBaseAccessService,
            StringRedisTemplate stringRedisTemplate) {
        this(knowledgeBaseMapper, knowledgeBaseItemService, legacyIndexingService,
                knowledgeBaseAccessService, stringRedisTemplate, null, null, null);
    }

    @Autowired
    public LocalIndexingTaskPort(
            KnowledgeBaseMapper knowledgeBaseMapper,
            KnowledgeBaseItemService knowledgeBaseItemService,
            KnowledgeBaseLegacyIndexingService legacyIndexingService,
            KnowledgeBaseAccessService knowledgeBaseAccessService,
            StringRedisTemplate stringRedisTemplate,
            PersistentIndexTaskDispatcher persistentDispatcher,
            PersistentIndexTaskRepository persistentRepository,
            ZhiMeshProperties properties) {
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.knowledgeBaseItemService = knowledgeBaseItemService;
        this.legacyIndexingService = legacyIndexingService;
        this.knowledgeBaseAccessService = knowledgeBaseAccessService;
        this.stringRedisTemplate = stringRedisTemplate;
        this.persistentDispatcher = persistentDispatcher;
        this.persistentRepository = persistentRepository;
        this.properties = properties;
    }

    @Override
    public IndexingSubmissionResult submitKnowledgeBase(KnowledgeBaseIndexingCommand command) {
        if (command == null || StringUtils.isBlank(command.kbUuid())) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        User actor = resolveActor(command.principal());
        KnowledgeBase knowledgeBase = getKnowledgeBaseOrThrow(command.kbUuid());
        checkWritePrivilege(actor, knowledgeBase, command.userWorkspaceOnly());

        LambdaQueryWrapper<KnowledgeBaseItem> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeBaseItem::getKbUuid, knowledgeBase.getUuid());
        if (knowledgeBaseItemService.count(wrapper) <= 0) {
            return new IndexingSubmissionResult(true, 0, Set.of(knowledgeBase.getUuid()));
        }

        List<String> indexTypes = command.indexTypes();
        if (shouldUsePersistentBatch(indexTypes)) {
            if (isLegacyOwnerIndexing(knowledgeBase.getOwnerId())) {
                throw new BaseException(A_DOC_INDEX_DOING);
            }
            if (indexTypes.contains(ZhiMeshConstant.DOC_INDEX_TYPE_GRAPHICAL)) {
                legacyIndexingService.cleanupKnowledgeBaseGraph(knowledgeBase.getUuid());
            }
            List<String> itemUuids = new ArrayList<>();
            BizPager.oneByOneWithAnchor(wrapper, knowledgeBaseItemService,
                    KnowledgeBaseItem::getId, kbItem -> itemUuids.add(kbItem.getUuid()));
            KnowledgePrincipal effectivePrincipal = command.principal() != null
                    ? command.principal() : KnowledgePrincipal.from(actor);
            PersistentIndexTaskDispatcher.PersistentBatchEnqueueResult batchResult =
                    persistentDispatcher.enqueueBatch(
                            effectivePrincipal, knowledgeBase, itemUuids, indexTypes,
                            true, "", command.traceId());
            return new IndexingSubmissionResult(
                    true,
                    batchResult.tasks().size(),
                    Set.of(knowledgeBase.getUuid()),
                    batchResult.batchUuid(),
                    batchResult.tasks().size() == 1 ? batchResult.tasks().get(0).uuid() : null,
                    batchResult.createdCount() == 0 && batchResult.deduplicatedCount() > 0);
        }

        if (indexTypes.contains(ZhiMeshConstant.DOC_INDEX_TYPE_GRAPHICAL)) {
            legacyIndexingService.cleanupKnowledgeBaseGraph(knowledgeBase.getUuid());
        }

        AtomicInteger submittedCount = new AtomicInteger();
        KnowledgeBaseLegacyIndexingService.IndexBatchCompletion batch =
                legacyIndexingService.beginIndexBatch(knowledgeBase, indexTypes);
        try {
            BizPager.oneByOneWithAnchor(wrapper, knowledgeBaseItemService,
                    KnowledgeBaseItem::getId, kbItem -> {
                        submittedCount.incrementAndGet();
                        legacyIndexingService.submitIndexTask(actor, knowledgeBase, kbItem, indexTypes, batch);
                    });
        } finally {
            batch.submissionFinished();
        }
        return new IndexingSubmissionResult(true, submittedCount.get(), Set.of(knowledgeBase.getUuid()));
    }

    @Override
    public IndexingSubmissionResult submitItems(KnowledgeItemsIndexingCommand command) {
        if (command == null || CollectionUtils.isEmpty(command.itemUuids())) {
            return new IndexingSubmissionResult(false, 0, Set.of());
        }
        User actor = resolveActor(command.principal());
        if (shouldUsePersistentSingleFulltext(command)) {
            String itemUuid = command.itemUuids().get(0);
            KnowledgeBase knowledgeBase = knowledgeBaseMapper.getByItemUuid(itemUuid);
            if (knowledgeBase == null) {
                throw new BaseException(A_DATA_NOT_FOUND);
            }
            checkWritePrivilege(actor, knowledgeBase, command.userWorkspaceOnly());
            if (isLegacyOwnerIndexing(knowledgeBase.getOwnerId())) {
                log.warn("Document is being indexed on legacy path, please avoid frequent operations, userId:{}",
                        knowledgeBase.getOwnerId());
                throw new BaseException(A_DOC_INDEX_DOING);
            }
            KnowledgePrincipal effectivePrincipal = command.principal() != null
                    ? command.principal()
                    : KnowledgePrincipal.from(actor);
            PersistentIndexEnqueueResult enqueued = persistentDispatcher.enqueueManualFulltextTask(
                    effectivePrincipal, knowledgeBase, itemUuid, command.idempotencyKey(), command.traceId());
            return new IndexingSubmissionResult(
                    true,
                    1,
                    Set.of(knowledgeBase.getUuid()),
                    enqueued.batchUuid(),
                    enqueued.task().uuid(),
                    !enqueued.created());
        }

        Map<String, KnowledgeBase> knowledgeBases = new LinkedHashMap<>();
        Map<String, List<String>> itemsByKnowledgeBase = new LinkedHashMap<>();
        for (String itemUuid : command.itemUuids()) {
            KnowledgeBase knowledgeBase = knowledgeBaseMapper.getByItemUuid(itemUuid);
            if (knowledgeBase == null) {
                throw new BaseException(A_DATA_NOT_FOUND);
            }
            if (command.userWorkspaceOnly()) {
                checkWritePrivilege(actor, knowledgeBase, true);
            }
            knowledgeBases.putIfAbsent(knowledgeBase.getUuid(), knowledgeBase);
            itemsByKnowledgeBase.computeIfAbsent(knowledgeBase.getUuid(), ignored -> new ArrayList<>())
                    .add(itemUuid);
        }

        List<String> indexTypes = command.indexTypes();
        if (shouldUsePersistentForTypes(indexTypes)) {
            KnowledgePrincipal effectivePrincipal = command.principal() != null
                    ? command.principal() : KnowledgePrincipal.from(actor);
            String lastBatchUuid = null;
            String lastTaskUuid = null;
            int totalTasks = 0;
            int totalCreated = 0;
            int totalDedup = 0;
            for (Map.Entry<String, List<String>> entry : itemsByKnowledgeBase.entrySet()) {
                KnowledgeBase knowledgeBase = knowledgeBases.get(entry.getKey());
                if (isLegacyOwnerIndexing(knowledgeBase.getOwnerId())) {
                    log.warn("Document is being indexed on legacy path, please avoid frequent operations, userId:{}",
                            knowledgeBase.getOwnerId());
                    throw new BaseException(A_DOC_INDEX_DOING);
                }
                if (indexTypes.contains(ZhiMeshConstant.DOC_INDEX_TYPE_GRAPHICAL)
                        && selectsAllKnowledgeBaseItems(knowledgeBase.getUuid(), entry.getValue())) {
                    legacyIndexingService.cleanupKnowledgeBaseGraph(knowledgeBase.getUuid());
                }
                PersistentIndexTaskDispatcher.PersistentBatchEnqueueResult batchResult =
                        persistentDispatcher.enqueueBatch(
                                effectivePrincipal, knowledgeBase, entry.getValue(), indexTypes,
                                false, command.idempotencyKey(), command.traceId());
                lastBatchUuid = batchResult.batchUuid();
                if (batchResult.tasks().size() == 1) {
                    lastTaskUuid = batchResult.tasks().get(0).uuid();
                }
                totalTasks += batchResult.tasks().size();
                totalCreated += batchResult.createdCount();
                totalDedup += batchResult.deduplicatedCount();
            }
            return new IndexingSubmissionResult(
                    true, totalTasks, Set.copyOf(knowledgeBases.keySet()),
                    lastBatchUuid, totalTasks == 1 ? lastTaskUuid : null,
                    totalCreated == 0 && totalDedup > 0);
        }

        for (KnowledgeBase knowledgeBase : knowledgeBases.values()) {
            if (isOwnerIndexing(knowledgeBase.getOwnerId())) {
                log.warn("Document is being indexed, please avoid frequent operations, userId:{}",
                        knowledgeBase.getOwnerId());
                throw new BaseException(A_DOC_INDEX_DOING);
            }
        }

        for (Map.Entry<String, List<String>> entry : itemsByKnowledgeBase.entrySet()) {
            KnowledgeBase knowledgeBase = knowledgeBases.get(entry.getKey());
            if (indexTypes.contains(ZhiMeshConstant.DOC_INDEX_TYPE_GRAPHICAL)
                    && selectsAllKnowledgeBaseItems(knowledgeBase.getUuid(), entry.getValue())) {
                legacyIndexingService.cleanupKnowledgeBaseGraph(knowledgeBase.getUuid());
            }
            legacyIndexingService.checkAndIndexing(knowledgeBase, entry.getValue(), indexTypes);
        }
        return new IndexingSubmissionResult(true, command.itemUuids().size(), Set.copyOf(knowledgeBases.keySet()));
    }

    @Override
    public IndexingProgressResult checkKnowledgeBaseProgress(KnowledgePrincipal principal, String kbUuid) {
        if (StringUtils.isBlank(kbUuid)) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        User actor = resolveActor(principal);
        KnowledgeBase knowledgeBase = getKnowledgeBaseOrThrow(kbUuid);
        checkWritePrivilege(actor, knowledgeBase, false);
        boolean finished = !isOwnerIndexing(knowledgeBase.getOwnerId());
        return new IndexingProgressResult(finished, knowledgeBase.getUuid(), knowledgeBase.getOwnerId());
    }

    @Override
    public IndexingProgressResult checkUserProgress(KnowledgePrincipal principal) {
        Long userId = principal != null ? principal.userId() : ThreadContext.getCurrentUserId();
        if (userId == null) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        boolean finished = !isOwnerIndexing(userId);
        return new IndexingProgressResult(finished, null, userId);
    }

    @Override
    public boolean isOwnerIndexing(Long ownerId) {
        if (ownerId == null) {
            return false;
        }
        if (isLegacyOwnerIndexing(ownerId)) {
            return true;
        }
        return persistentRepository != null && persistentRepository.hasActiveTasksForOwner(ownerId);
    }

    private boolean isLegacyOwnerIndexing(Long ownerId) {
        if (ownerId == null) {
            return false;
        }
        String ownerIndexKey = MessageFormat.format(USER_INDEXING, ownerId);
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(ownerIndexKey));
    }

    private boolean shouldUsePersistentBatch(List<String> indexTypes) {
        if (persistentDispatcher == null || properties == null) {
            return false;
        }
        return properties.getIndexing().getPersistent().isBatchEnabled()
                && shouldUsePersistentForTypes(indexTypes);
    }

    private boolean shouldUsePersistentForTypes(List<String> indexTypes) {
        if (persistentDispatcher == null || properties == null || CollectionUtils.isEmpty(indexTypes)) {
            return false;
        }
        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        if (!cfg.isBatchEnabled()) {
            return false;
        }
        boolean sawAny = false;
        for (String raw : indexTypes) {
            if (StringUtils.isBlank(raw)) {
                continue;
            }
            IndexTaskType parsed = IndexTaskType.fromLegacyType(raw);
            if (parsed == null) {
                return false;
            }
            switch (parsed) {
                case FULLTEXT -> {
                    if (!cfg.isBm25SingleDocEnabled() || !properties.getRetrieval().getBm25().isEnabled()) {
                        return false;
                    }
                }
                case EMBEDDING -> {
                    if (!cfg.isEmbeddingEnabled()) {
                        return false;
                    }
                }
                case GRAPH -> {
                    if (!cfg.isGraphEnabled()) {
                        return false;
                    }
                }
            }
            sawAny = true;
        }
        return sawAny;
    }

    private boolean shouldUsePersistentSingleFulltext(KnowledgeItemsIndexingCommand command) {
        if (persistentDispatcher == null || properties == null) {
            return false;
        }
        if (!properties.getIndexing().getPersistent().isBm25SingleDocEnabled()) {
            return false;
        }
        if (!properties.getRetrieval().getBm25().isEnabled()) {
            return false;
        }
        if (command.itemUuids().size() != 1) {
            return false;
        }
        return isStrictlyFulltext(command.indexTypes());
    }

    private boolean isStrictlyFulltext(List<String> indexTypes) {
        if (CollectionUtils.isEmpty(indexTypes)) {
            return false;
        }
        boolean sawFulltext = false;
        for (String raw : indexTypes) {
            if (StringUtils.isBlank(raw)) {
                continue;
            }
            IndexTaskType parsed = IndexTaskType.fromLegacyType(raw);
            if (parsed != IndexTaskType.FULLTEXT) {
                return false;
            }
            sawFulltext = true;
        }
        return sawFulltext;
    }

    public boolean selectsAllKnowledgeBaseItems(String kbUuid, List<String> selectedUuids) {
        Set<String> distinct = new HashSet<>(selectedUuids);
        if (distinct.isEmpty()) {
            return false;
        }
        LambdaQueryWrapper<KnowledgeBaseItem> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(KnowledgeBaseItem::getKbUuid, kbUuid);
        return distinct.size() == knowledgeBaseItemService.count(wrapper);
    }

    private KnowledgeBase getKnowledgeBaseOrThrow(String kbUuid) {
        KnowledgeBase kb = knowledgeBaseMapper.selectOne(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getUuid, kbUuid));
        if (kb == null) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        return kb;
    }

    private void checkWritePrivilege(User actor, KnowledgeBase knowledgeBase, boolean userWorkspaceOnly) {
        if (actor == null) {
            throw new BaseException(A_USER_NOT_EXIST);
        }
        if (userWorkspaceOnly && Boolean.TRUE.equals(knowledgeBase.getIsSystem())) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        if (knowledgeBaseAccessService != null && !knowledgeBaseAccessService.canWrite(actor, knowledgeBase)) {
            throw new BaseException(A_USER_NOT_AUTH);
        }
    }

    private User resolveActor(KnowledgePrincipal principal) {
        User threadUser = ThreadContext.getCurrentUser();
        if (principal == null) {
            return threadUser;
        }
        if (threadUser != null && principal.userId() != null && principal.userId().equals(threadUser.getId())) {
            return threadUser;
        }
        User synthetic = new User();
        synthetic.setId(principal.userId());
        synthetic.setUuid(principal.userUuid());
        synthetic.setIsAdmin(principal.admin());
        return synthetic;
    }
}
