package com.pppp.zhimesh.common.indexing.persistent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.kernel.enums.GraphicalStatusEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.languagemodel.SyncChatModelHandle;
import com.pppp.zhimesh.common.platform.languagemodel.SyncChatModelRegistry;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.common.knowledge.mapper.KnowledgeBaseItemMapper;
import com.pppp.zhimesh.common.knowledge.mapper.KnowledgeBaseMapper;
import com.pppp.zhimesh.common.knowledge.rag.EmbeddingRag;
import com.pppp.zhimesh.common.knowledge.rag.EmbeddingRagContext;
import com.pppp.zhimesh.common.knowledge.rag.GraphRag;
import com.pppp.zhimesh.common.knowledge.rag.GraphRagContext;
import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25IndexBuildResult;
import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25IndexService;
import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25UnavailableException;
import com.pppp.zhimesh.common.knowledge.rag.profile.KnowledgeRouteProfileCoordinator;
import com.pppp.zhimesh.common.indexing.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.common.indexing.service.CanonicalChunkSnapshot;
import com.pppp.zhimesh.common.knowledge.service.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.indexing.vo.GraphIngestParam;
import dev.langchain4j.data.document.DefaultDocument;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.MessageFormat;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;
import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_INDEXING;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;

/**
 * Transactional enqueue, claim, lease renewal, and fenced execution coordinator
 * for durable PostgreSQL-backed indexing tasks across FULLTEXT, EMBEDDING, and GRAPH.
 */
@Slf4j
@Service
public class PersistentIndexTaskDispatcher {

    private static final Pattern SECRET_PATTERN = Pattern.compile(
            "(?i)(bearer\\s+[a-z0-9._\\-]+|ext-[a-z0-9._\\-]+|sk-[a-z0-9._\\-]+|api[_-]?key\\s*[:=]\\s*\\S+)");
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500;
    private static final Set<IndexTaskType> ALL_TYPES = EnumSet.of(
            IndexTaskType.FULLTEXT, IndexTaskType.EMBEDDING, IndexTaskType.GRAPH);

    private final PersistentIndexTaskRepository repository;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KnowledgeBaseItemMapper knowledgeBaseItemMapper;
    private final CanonicalChunkIndexService canonicalChunkIndexService;
    private final Bm25IndexService bm25IndexService;
    private final IKnowledgeEmbeddingService embeddingService;
    private final GraphWriteLockCoordinator graphWriteLockCoordinator;
    private final KnowledgeRouteProfileCoordinator routeProfileCoordinator;
    private final StringRedisTemplate stringRedisTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ZhiMeshProperties properties;
    private final ScheduledExecutorService lockRenewScheduler;
    private final CopyOnWriteArrayList<Runnable> commitListeners = new CopyOnWriteArrayList<>();

    public PersistentIndexTaskDispatcher(
            PersistentIndexTaskRepository repository,
            KnowledgeBaseMapper knowledgeBaseMapper,
            KnowledgeBaseItemMapper knowledgeBaseItemMapper,
            CanonicalChunkIndexService canonicalChunkIndexService,
            Bm25IndexService bm25IndexService,
            IKnowledgeEmbeddingService embeddingService,
            GraphWriteLockCoordinator graphWriteLockCoordinator,
            KnowledgeRouteProfileCoordinator routeProfileCoordinator,
            StringRedisTemplate stringRedisTemplate,
            TransactionTemplate transactionTemplate,
            ZhiMeshProperties properties,
            @Qualifier("lockRenewScheduler") ScheduledExecutorService lockRenewScheduler) {
        this.repository = repository;
        this.knowledgeBaseMapper = knowledgeBaseMapper;
        this.knowledgeBaseItemMapper = knowledgeBaseItemMapper;
        this.canonicalChunkIndexService = canonicalChunkIndexService;
        this.bm25IndexService = bm25IndexService;
        this.embeddingService = embeddingService;
        this.graphWriteLockCoordinator = graphWriteLockCoordinator;
        this.routeProfileCoordinator = routeProfileCoordinator;
        this.stringRedisTemplate = stringRedisTemplate;
        this.transactionTemplate = transactionTemplate;
        this.properties = properties;
        this.lockRenewScheduler = lockRenewScheduler;
    }

    public void registerCommitListener(Runnable listener) {
        if (listener != null) {
            commitListeners.add(listener);
        }
    }

    /**
     * S3-01 single-document manual FULLTEXT enqueue (kept as explicit entry point).
     */
    @Transactional(rollbackFor = Exception.class)
    public PersistentIndexEnqueueResult enqueueManualFulltextTask(
            KnowledgePrincipal principal,
            KnowledgeBase knowledgeBase,
            String kbItemUuid,
            String idempotencyKey,
            String traceId) {
        PersistentBatchEnqueueResult batchResult = enqueueBatch(
                principal, knowledgeBase, List.of(kbItemUuid),
                List.of(ZhiMeshConstant.DOC_INDEX_TYPE_FULLTEXT),
                false, idempotencyKey, traceId);
        if (batchResult.tasks().isEmpty()) {
            throw new IllegalStateException("Expected one FULLTEXT task to be enqueued for item " + kbItemUuid);
        }
        return new PersistentIndexEnqueueResult(
                batchResult.tasks().get(0),
                batchResult.createdCount() > 0,
                batchResult.batchUuid());
    }

    /**
     * S3-03 unified batch enqueue: persists one {@code adi_knowledge_base_index_batch}
     * row, one task row per {@code (item, indexType)}, and business status intent
     * in a single PostgreSQL transaction.
     */
    @Transactional(rollbackFor = Exception.class)
    public PersistentBatchEnqueueResult enqueueBatch(
            KnowledgePrincipal principal,
            KnowledgeBase knowledgeBase,
            List<String> itemUuids,
            List<String> rawIndexTypes,
            boolean fullKbRebuild,
            String idempotencyKey,
            String traceId) {
        if (knowledgeBase == null || itemUuids == null || itemUuids.isEmpty()) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        Set<IndexTaskType> targetTypes = resolveTargetTaskTypes(rawIndexTypes);
        if (targetTypes.isEmpty()) {
            return new PersistentBatchEnqueueResult(null, List.of(), 0, 0);
        }

        long actorId = principal != null && principal.userId() != null ? principal.userId() : 0L;
        String actorUuid = principal != null ? StringUtils.defaultString(principal.userUuid()) : "";
        boolean actorAdmin = principal != null && principal.admin();
        String effectiveTraceId = StringUtils.isNotBlank(traceId)
                ? traceId : StringUtils.defaultString(TraceContext.current());
        long ownerId = knowledgeBase.getOwnerId() == null ? actorId : knowledgeBase.getOwnerId();
        String normalizedBaseKey = StringUtils.trimToEmpty(idempotencyKey);

        long routeProfileGeneration = Math.max(0L, routeProfileCoordinator.indexingRequested(knowledgeBase.getUuid()));
        String batchUuid = UuidUtil.createShort();
        String indexTypeLabel = targetTypes.stream().map(Enum::name).sorted().reduce((a, b) -> a + "," + b).orElse("");
        repository.insertBatch(
                batchUuid, knowledgeBase.getId(), knowledgeBase.getUuid(), ownerId,
                actorId, actorUuid, actorAdmin, effectiveTraceId,
                indexTypeLabel, fullKbRebuild, routeProfileGeneration, false, 0);

        List<PersistentIndexTask> tasks = new ArrayList<>();
        int createdCount = 0;
        int deduplicatedCount = 0;
        Set<String> distinctItems = new LinkedHashSet<>(itemUuids);
        int maxAttempts = Math.max(1, properties.getIndexing().getPersistent().getMaxAttempts());

        for (String itemUuid : distinctItems) {
            if (StringUtils.isBlank(itemUuid)) {
                continue;
            }
            KnowledgeBaseItem lockedItem = knowledgeBaseItemMapper.selectOne(
                    new LambdaQueryWrapper<KnowledgeBaseItem>()
                            .eq(KnowledgeBaseItem::getUuid, itemUuid)
                            .last("FOR UPDATE"));
            if (lockedItem == null || !knowledgeBase.getUuid().equals(lockedItem.getKbUuid())) {
                if (distinctItems.size() == 1) {
                    throw new BaseException(A_DATA_NOT_FOUND);
                }
                continue;
            }
            String targetVersion = computeTargetVersion(lockedItem.getRemark());
            for (IndexTaskType taskType : targetTypes) {
                String taskIdemKey = StringUtils.isBlank(normalizedBaseKey)
                        ? ""
                        : (distinctItems.size() == 1 && targetTypes.size() == 1
                        ? normalizedBaseKey
                        : normalizedBaseKey + ":" + lockedItem.getUuid() + ":" + taskType.name());
                if (StringUtils.isNotBlank(taskIdemKey)) {
                    Optional<PersistentIndexTask> existingByKey = repository.findByIdempotencyKey(
                            lockedItem.getUuid(), taskType, taskIdemKey);
                    if (existingByKey.isPresent()) {
                        tasks.add(existingByKey.get());
                        deduplicatedCount++;
                        continue;
                    }
                }
                String configVersion = computeConfigVersion(knowledgeBase, taskType);
                Optional<PersistentIndexTask> active = repository.findActiveTask(
                        lockedItem.getUuid(), targetVersion, taskType, configVersion);
                if (active.isPresent()) {
                    tasks.add(active.get());
                    deduplicatedCount++;
                    continue;
                }

                long rebuildGeneration = repository.nextRebuildGeneration(lockedItem.getUuid(), taskType);
                String taskUuid = UuidUtil.createShort();
                Optional<PersistentIndexTask> inserted = repository.tryInsertTask(
                        taskUuid, batchUuid, knowledgeBase.getId(), knowledgeBase.getUuid(), ownerId,
                        lockedItem.getId(), lockedItem.getUuid(), targetVersion, rebuildGeneration,
                        taskType, configVersion, taskIdemKey,
                        actorId, actorUuid, actorAdmin, effectiveTraceId, maxAttempts);
                if (inserted.isEmpty()) {
                    PersistentIndexTask winner = resolveConflictWinner(
                            lockedItem.getUuid(), taskType, targetVersion, configVersion, taskIdemKey)
                            .orElseThrow(() -> new IllegalStateException(
                                    "Concurrent task conflict without winning row for " + lockedItem.getUuid()));
                    tasks.add(winner);
                    deduplicatedCount++;
                    continue;
                }
                resetItemStatusIntent(lockedItem, taskType);
                tasks.add(inserted.get());
                createdCount++;
            }
        }

        if (createdCount == 0) {
            repository.markBatchCancelledEmpty(batchUuid);
            PersistentIndexTask firstExisting = tasks.isEmpty() ? null : tasks.get(0);
            String effectiveBatchUuid = firstExisting != null ? firstExisting.batchUuid() : batchUuid;
            return new PersistentBatchEnqueueResult(effectiveBatchUuid, tasks, 0, deduplicatedCount);
        }

        repository.markBatchSubmissionFinished(batchUuid, createdCount);
        scheduleAfterCommitNudge();
        log.info("Enqueued persistent indexing batch, batchUuid:{}, kbUuid:{}, created:{}, deduplicated:{}, types:{}",
                batchUuid, knowledgeBase.getUuid(), createdCount, deduplicatedCount, indexTypeLabel);
        return new PersistentBatchEnqueueResult(batchUuid, tasks, createdCount, deduplicatedCount);
    }

    /** Claims at most one due task of the requested types without executing it yet. */
    public Optional<PersistentIndexTask> claimNextTask(String workerId, Collection<IndexTaskType> types) {
        long leaseSeconds = Math.max(1L, properties.getIndexing().getPersistent().getLeaseSeconds());
        Optional<PersistentIndexTask> claimed = transactionTemplate.execute(status -> {
            Optional<PersistentIndexTask> taskOpt = repository.claimNextDueTask(workerId, leaseSeconds, types);
            taskOpt.ifPresent(this::markItemDoingForTask);
            return taskOpt;
        });
        return claimed == null ? Optional.empty() : claimed;
    }

    public Optional<PersistentIndexTask> claimNextFulltextTask(String workerId) {
        return claimNextTask(workerId, Set.of(IndexTaskType.FULLTEXT));
    }

    public boolean claimAndExecuteNextTask(String workerId) {
        return claimAndExecuteNextTask(workerId, ALL_TYPES);
    }

    public boolean claimAndExecuteNextTask(String workerId, Collection<IndexTaskType> types) {
        if (types == null || types.isEmpty()) {
            return false;
        }
        Optional<PersistentIndexTask> claimed = claimNextTask(workerId, types);
        if (claimed.isEmpty()) {
            return false;
        }
        executeClaimedTask(claimed.get());
        return true;
    }

    public boolean claimAndExecuteNextFulltextTask(String workerId) {
        Optional<PersistentIndexTask> claimed = claimNextFulltextTask(workerId);
        if (claimed.isEmpty()) {
            return false;
        }
        executeClaimedTask(claimed.get());
        return true;
    }

    public void executeClaimedFulltextTask(PersistentIndexTask task) {
        executeClaimedTask(task);
    }

    /** Dispatches execution of one claimed task with active lease heartbeat renewal. */
    public void executeClaimedTask(PersistentIndexTask task) {
        switch (task.indexType()) {
            case FULLTEXT -> executeFulltextTask(task);
            case EMBEDDING -> executeEmbeddingTask(task);
            case GRAPH -> executeGraphTask(task);
        }
    }

    private void executeFulltextTask(PersistentIndexTask task) {
        String effectiveTrace = StringUtils.isNotBlank(task.traceId()) ? task.traceId() : TraceContext.current();
        LeaseHeartbeat heartbeat = startLeaseHeartbeat(task);
        try (TraceContext ignored = TraceContext.open(effectiveTrace)) {
            KnowledgeBase kb = loadKnowledgeBase(task.kbUuid());
            KnowledgeBaseItem item = loadKnowledgeBaseItem(task.kbItemUuid());
            if (kb == null || item == null) {
                cancelTaskAndReconcile(task, "Knowledge base or item no longer exists");
                return;
            }
            if (!task.targetVersion().equals(computeTargetVersion(item.getRemark()))) {
                cancelTaskAndReconcile(task, "Item content changed before task execution");
                return;
            }

            CanonicalChunkSnapshot snapshot = canonicalChunkIndexService.index(kb, item);
            KnowledgeBaseItem reloaded = loadKnowledgeBaseItem(task.kbItemUuid());
            if (reloaded == null || !task.targetVersion().equals(computeTargetVersion(reloaded.getRemark()))) {
                cancelTaskAndReconcile(task, "Item content changed during canonical chunking");
                return;
            }
            if (heartbeat.leaseLost()) {
                throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
            }

            PublishOutcome outcome = transactionTemplate.execute(status -> {
                Bm25IndexBuildResult buildResult = bm25IndexService.rebuild(reloaded, snapshot);
                if (!repository.markSucceeded(task.uuid(), task.workerId(), task.claimEpoch(),
                        buildResult.indexBuildUuid())) {
                    throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
                }
                LocalDateTime completedAt = LocalDateTime.now();
                boolean itemUpdated = knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                        .eq(KnowledgeBaseItem::getId, reloaded.getId())
                        .eq(KnowledgeBaseItem::getActiveChunkSetUuid, snapshot.chunkSet().getUuid())
                        .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.DONE)
                        .set(KnowledgeBaseItem::getFulltextStatusChangeTime, completedAt)
                        .set(KnowledgeBaseItem::getFulltextCompletedAt, completedAt)
                        .set(KnowledgeBaseItem::getFulltextChunkSetUuid, snapshot.chunkSet().getUuid())) == 1;
                if (!itemUpdated) {
                    throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
                }
                Optional<PersistentIndexTaskRepository.RouteProfileSignal> signal =
                        repository.reconcileBatchCompletion(task.batchUuid());
                return new PublishOutcome(buildResult.indexBuildUuid(), signal.orElse(null));
            });

            if (outcome != null) {
                postTerminalSideEffects(task.ownerId(), task.kbUuid(), outcome.signal());
                log.info("Persistent FULLTEXT task succeeded, taskUuid:{}, epoch:{}, buildUuid:{}",
                        task.uuid(), task.claimEpoch(), outcome.buildUuid());
            }
        } catch (StaleClaimEpochException stale) {
            log.warn("Discarded stale persistent FULLTEXT task publish, taskUuid:{}, epoch:{}",
                    task.uuid(), task.claimEpoch());
        } catch (Exception exception) {
            handleExecutionFailure(task, exception);
        } finally {
            heartbeat.stop();
        }
    }

    private void executeEmbeddingTask(PersistentIndexTask task) {
        String effectiveTrace = StringUtils.isNotBlank(task.traceId()) ? task.traceId() : TraceContext.current();
        LeaseHeartbeat heartbeat = startLeaseHeartbeat(task);
        String buildUuid = null;
        try (TraceContext ignored = TraceContext.open(effectiveTrace)) {
            KnowledgeBase kb = loadKnowledgeBase(task.kbUuid());
            KnowledgeBaseItem item = loadKnowledgeBaseItem(task.kbItemUuid());
            if (kb == null || item == null) {
                cancelTaskAndReconcile(task, "Knowledge base or item no longer exists");
                return;
            }
            if (!task.targetVersion().equals(computeTargetVersion(item.getRemark()))) {
                cancelTaskAndReconcile(task, "Item content changed before embedding execution");
                return;
            }

            CanonicalChunkSnapshot snapshot = canonicalChunkIndexService.index(kb, item);
            KnowledgeBaseItem reloaded = loadKnowledgeBaseItem(task.kbItemUuid());
            if (reloaded == null || !task.targetVersion().equals(computeTargetVersion(reloaded.getRemark()))) {
                cancelTaskAndReconcile(task, "Item content changed during canonical chunking");
                return;
            }
            if (heartbeat.leaseLost()) {
                throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
            }

            buildUuid = UuidUtil.createShort();
            String finalBuildUuid = buildUuid;
            String buildKeyHash = sha256(snapshot.chunkSet().getUuid() + "\u0000" + task.configVersion()
                    + "\u0000" + task.rebuildGeneration() + "\u0000" + task.claimEpoch());
            String modelIdentity = StringUtils.defaultIfBlank(properties.getEmbeddingModel(), "default");
            Boolean recorded = transactionTemplate.execute(status -> {
                if (!repository.recordArtifactBuildUuid(task.uuid(), task.workerId(), task.claimEpoch(), finalBuildUuid)) {
                    return false;
                }
                repository.insertBuildingIndexBuild(
                        finalBuildUuid, kb.getId(), kb.getUuid(), reloaded.getId(), reloaded.getUuid(),
                        snapshot.chunkSet().getUuid(), IndexTaskType.EMBEDDING, 0L, modelIdentity,
                        buildKeyHash, Math.max(1, task.attempt()), "", "");
                return true;
            });
            if (!Boolean.TRUE.equals(recorded)) {
                throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
            }

            // Write versioned vectors outside the DB transaction so external calls never hold DB locks.
            List<TextSegment> versionedSegments = tagSegmentsWithBuildUuid(snapshot.segments(), buildUuid);
            EmbeddingRag embeddingRag = EmbeddingRagContext.get(KNOWLEDGE_BASE);
            if (embeddingRag == null) {
                throw new IllegalStateException("EmbeddingRag context is unavailable");
            }
            embeddingRag.ingestSegments(versionedSegments);

            // Re-read item, target version, and lease BEFORE atomic publication.
            KnowledgeBaseItem prePublishItem = loadKnowledgeBaseItem(task.kbItemUuid());
            if (prePublishItem == null
                    || !task.targetVersion().equals(computeTargetVersion(prePublishItem.getRemark()))) {
                cleanupOwnEmbeddingArtifact(task.kbItemUuid(), buildUuid, "CANCELLED", "Item changed before publish");
                cancelTaskAndReconcile(task, "Item changed before embedding publish");
                return;
            }
            if (heartbeat.leaseLost()) {
                cleanupOwnEmbeddingArtifact(task.kbItemUuid(), buildUuid, "STALE_EPOCH", "Lease lost before publish");
                throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
            }

            PublishOutcome outcome = transactionTemplate.execute(status -> {
                if (!repository.markSucceeded(task.uuid(), task.workerId(), task.claimEpoch(), finalBuildUuid)) {
                    throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
                }
                if (!repository.activateIndexBuild(reloaded.getUuid(), IndexTaskType.EMBEDDING, finalBuildUuid)) {
                    throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
                }
                LocalDateTime completedAt = LocalDateTime.now();
                boolean itemUpdated = knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                        .eq(KnowledgeBaseItem::getId, prePublishItem.getId())
                        .eq(KnowledgeBaseItem::getActiveChunkSetUuid, snapshot.chunkSet().getUuid())
                        .set(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.DONE)
                        .set(KnowledgeBaseItem::getEmbeddingStatusChangeTime, completedAt)
                        .set(KnowledgeBaseItem::getEmbeddingCompletedAt, completedAt)
                        .set(KnowledgeBaseItem::getEmbeddingChunkSetUuid, snapshot.chunkSet().getUuid())) == 1;
                if (!itemUpdated) {
                    throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
                }
                Optional<PersistentIndexTaskRepository.RouteProfileSignal> signal =
                        repository.reconcileBatchCompletion(task.batchUuid());
                return new PublishOutcome(finalBuildUuid, signal.orElse(null));
            });

            if (outcome != null) {
                // Only after atomic publication succeeds do we clean up superseded vector versions.
                try {
                    embeddingService.deleteByItemUuidExceptBuildUuid(task.kbItemUuid(), outcome.buildUuid());
                } catch (RuntimeException cleanupEx) {
                    log.warn("Best-effort cleanup of superseded vectors failed, kbItemUuid:{}, keepBuild:{}",
                            task.kbItemUuid(), outcome.buildUuid(), cleanupEx);
                }
                postTerminalSideEffects(task.ownerId(), task.kbUuid(), outcome.signal());
                log.info("Persistent EMBEDDING task succeeded, taskUuid:{}, epoch:{}, buildUuid:{}",
                        task.uuid(), task.claimEpoch(), outcome.buildUuid());
            }
        } catch (StaleClaimEpochException stale) {
            cleanupOwnEmbeddingArtifact(task.kbItemUuid(), buildUuid, "STALE_EPOCH", stale.getMessage());
            log.warn("Discarded stale persistent EMBEDDING task publish, taskUuid:{}, epoch:{}, buildUuid:{}",
                    task.uuid(), task.claimEpoch(), buildUuid);
        } catch (Exception exception) {
            cleanupOwnEmbeddingArtifact(task.kbItemUuid(), buildUuid,
                    exception.getClass().getSimpleName(), sanitizeErrorMessage(exception.getMessage()));
            handleExecutionFailure(task, exception);
        } finally {
            heartbeat.stop();
        }
    }

    private void executeGraphTask(PersistentIndexTask task) {
        String effectiveTrace = StringUtils.isNotBlank(task.traceId()) ? task.traceId() : TraceContext.current();
        LeaseHeartbeat heartbeat = startLeaseHeartbeat(task);
        GraphWriteLockCoordinator.GraphWriteLease graphLease = null;
        ScheduledFuture<?> graphLeaseRenewer = null;
        String buildUuid = null;
        GraphRag graphRag = null;
        try (TraceContext ignored = TraceContext.open(effectiveTrace)) {
            long graphLeaseSeconds = Math.max(5L, properties.getIndexing().getPersistent().getGraphLockLeaseSeconds());
            Optional<GraphWriteLockCoordinator.GraphWriteLease> acquired = graphWriteLockCoordinator.tryAcquire(
                    task.kbUuid(), task.workerId(), GraphWriteLockCoordinator.MODE_DOC_BUILD, graphLeaseSeconds);
            if (acquired.isEmpty()) {
                repository.deferClaimedTask(task.uuid(), task.workerId(), task.claimEpoch(), 2L,
                        "Cross-process graph write lock is busy");
                log.info("Deferred persistent GRAPH task due to busy graph lock, taskUuid:{}, kbUuid:{}",
                        task.uuid(), task.kbUuid());
                return;
            }
            graphLease = acquired.get();
            graphLeaseRenewer = startGraphLeaseRenewer(graphLease, graphLeaseSeconds);

            KnowledgeBase kb = loadKnowledgeBase(task.kbUuid());
            KnowledgeBaseItem item = loadKnowledgeBaseItem(task.kbItemUuid());
            if (kb == null || item == null) {
                cancelTaskAndReconcile(task, "Knowledge base or item no longer exists");
                return;
            }
            if (!task.targetVersion().equals(computeTargetVersion(item.getRemark()))) {
                cancelTaskAndReconcile(task, "Item content changed before graph execution");
                return;
            }

            graphRag = GraphRagContext.get(KNOWLEDGE_BASE);
            if (graphRag == null) {
                throw new IllegalStateException("GraphRag context is unavailable");
            }
            CanonicalChunkSnapshot snapshot = canonicalChunkIndexService.index(kb, item);
            KnowledgeBaseItem reloaded = loadKnowledgeBaseItem(task.kbItemUuid());
            if (reloaded == null || !task.targetVersion().equals(computeTargetVersion(reloaded.getRemark()))) {
                cancelTaskAndReconcile(task, "Item content changed during canonical chunking");
                return;
            }
            if (heartbeat.leaseLost()) {
                throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
            }

            buildUuid = UuidUtil.createShort();
            String finalBuildUuid = buildUuid;
            long modelId = kb.getIngestModelId() == null ? 0L : kb.getIngestModelId();
            String buildKeyHash = sha256(snapshot.chunkSet().getUuid() + "\u0000" + task.configVersion()
                    + "\u0000" + task.rebuildGeneration() + "\u0000" + task.claimEpoch());
            String graphNamespace = "doc:" + kb.getUuid() + ":" + reloaded.getUuid() + ":" + finalBuildUuid;
            Boolean recorded = transactionTemplate.execute(status -> {
                if (!repository.recordArtifactBuildUuid(task.uuid(), task.workerId(), task.claimEpoch(), finalBuildUuid)) {
                    return false;
                }
                repository.insertBuildingIndexBuild(
                        finalBuildUuid, kb.getId(), kb.getUuid(), reloaded.getId(), reloaded.getUuid(),
                        snapshot.chunkSet().getUuid(), IndexTaskType.GRAPH, modelId,
                        StringUtils.defaultString(kb.getIngestModelName()),
                        buildKeyHash, Math.max(1, task.attempt()), finalBuildUuid, graphNamespace);
                return true;
            });
            if (!Boolean.TRUE.equals(recorded)) {
                throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
            }

            SyncChatModelHandle modelHandle = SyncChatModelRegistry.getHandleById(kb.getIngestModelId(), true);
            ChatModel chatModel = modelHandle.buildChatLLM(ChatModelBuilderProperties.builder()
                    .temperature(kb.getQueryLlmTemperature())
                    .timeout(Duration.ofSeconds(Math.max(1L,
                            properties.getIndexing().getGraphRequestTimeoutSeconds())))
                    .maxRetries(0)
                    .build());
            User actor = new User();
            actor.setId(task.requestedByUserId());
            actor.setUuid(task.requestedByUserUuid());
            actor.setIsAdmin(task.requestedByAdmin());

            Metadata metadata = new Metadata();
            metadata.put(ZhiMeshConstant.MetadataKey.KB_UUID, reloaded.getKbUuid());
            metadata.put(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, reloaded.getUuid());
            Document document = new DefaultDocument(reloaded.getRemark(), metadata);

            graphRag.ingest(GraphIngestParam.builder()
                            .user(actor)
                            .document(document)
                            .overlap(kb.getIngestMaxOverlap())
                            .strategy(kb.getIngestSplitStrategy())
                            .maxSegmentSize(kb.getIngestMaxSegmentSize())
                            .customSeparator(kb.getIngestCustomSeparator())
                            .tokenEstimator(kb.getIngestTokenEstimator())
                            .ChatModel(chatModel)
                            .identifyColumns(List.of(ZhiMeshConstant.MetadataKey.KB_UUID))
                            .appendColumns(List.of(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID))
                            .chunkSetUuid(snapshot.chunkSet().getUuid())
                            .graphModelId(modelId)
                            .graphIndexVersionUuid(buildUuid)
                            .isFreeToken(modelHandle.getAiModel().getIsFree())
                            .build(),
                    snapshot.segments());

            // Pre-publish re-read: verify document, target version, and task lease.
            KnowledgeBaseItem prePublishItem = loadKnowledgeBaseItem(task.kbItemUuid());
            if (prePublishItem == null
                    || !task.targetVersion().equals(computeTargetVersion(prePublishItem.getRemark()))) {
                cleanupOwnGraphArtifact(graphRag, task.kbUuid(), task.kbItemUuid(), buildUuid,
                        "CANCELLED", "Item changed before graph publish");
                cancelTaskAndReconcile(task, "Item changed before graph publish");
                return;
            }
            if (heartbeat.leaseLost()) {
                cleanupOwnGraphArtifact(graphRag, task.kbUuid(), task.kbItemUuid(), buildUuid,
                        "STALE_EPOCH", "Lease lost before graph publish");
                throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
            }

            PublishOutcome outcome = transactionTemplate.execute(status -> {
                if (!repository.markSucceeded(task.uuid(), task.workerId(), task.claimEpoch(), finalBuildUuid)) {
                    throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
                }
                if (!repository.activateIndexBuild(reloaded.getUuid(), IndexTaskType.GRAPH, finalBuildUuid)) {
                    throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
                }
                LocalDateTime completedAt = LocalDateTime.now();
                boolean itemUpdated = knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                        .eq(KnowledgeBaseItem::getId, prePublishItem.getId())
                        .eq(KnowledgeBaseItem::getActiveChunkSetUuid, snapshot.chunkSet().getUuid())
                        .set(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.DONE)
                        .set(KnowledgeBaseItem::getGraphicalStatusChangeTime, completedAt)
                        .set(KnowledgeBaseItem::getGraphicalCompletedAt, completedAt)
                        .set(KnowledgeBaseItem::getGraphicalModelId, modelId)
                        .set(KnowledgeBaseItem::getGraphicalChunkSetUuid, snapshot.chunkSet().getUuid())) == 1;
                if (!itemUpdated) {
                    throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
                }
                Optional<PersistentIndexTaskRepository.RouteProfileSignal> signal =
                        repository.reconcileBatchCompletion(task.batchUuid());
                return new PublishOutcome(finalBuildUuid, signal.orElse(null));
            });

            if (outcome != null) {
                try {
                    graphRag.cleanupDocumentExceptVersion(task.kbUuid(), task.kbItemUuid(), outcome.buildUuid());
                } catch (RuntimeException cleanupEx) {
                    log.warn("Best-effort cleanup of superseded graph versions failed, kbItemUuid:{}, keepVersion:{}",
                            task.kbItemUuid(), outcome.buildUuid(), cleanupEx);
                }
                postTerminalSideEffects(task.ownerId(), task.kbUuid(), outcome.signal());
                log.info("Persistent GRAPH task succeeded, taskUuid:{}, epoch:{}, buildUuid:{}",
                        task.uuid(), task.claimEpoch(), outcome.buildUuid());
            }
        } catch (StaleClaimEpochException stale) {
            cleanupOwnGraphArtifact(graphRag, task.kbUuid(), task.kbItemUuid(), buildUuid,
                    "STALE_EPOCH", stale.getMessage());
            log.warn("Discarded stale persistent GRAPH task publish, taskUuid:{}, epoch:{}, buildUuid:{}",
                    task.uuid(), task.claimEpoch(), buildUuid);
        } catch (Exception exception) {
            cleanupOwnGraphArtifact(graphRag, task.kbUuid(), task.kbItemUuid(), buildUuid,
                    exception.getClass().getSimpleName(), sanitizeErrorMessage(exception.getMessage()));
            handleExecutionFailure(task, exception);
        } finally {
            if (graphLeaseRenewer != null) {
                graphLeaseRenewer.cancel(false);
            }
            if (graphLease != null) {
                graphWriteLockCoordinator.release(graphLease);
            }
            heartbeat.stop();
        }
    }

    /**
     * Scans RUNNING tasks whose database lease has expired: transitions tasks
     * with remaining budget to {@code RETRY_WAIT} and marks exhausted tasks as
     * terminal {@code FAILED} (updating item status and reconciling batch completion).
     */
    public int recoverExpiredLeases() {
        long retryDelay = Math.max(0L, properties.getIndexing().getPersistent().getLeaseExpiredRetryDelaySeconds());
        List<TerminalSideEffect> sideEffects = new ArrayList<>();
        Integer recoveredCount = transactionTemplate.execute(status -> {
            List<PersistentIndexTask> recovered = repository.recoverExpiredLeases(retryDelay, 50);
            if (recovered.isEmpty()) {
                return 0;
            }
            Set<String> terminalBatches = new LinkedHashSet<>();
            for (PersistentIndexTask task : recovered) {
                if (task.status() == IndexTaskStatus.FAILED) {
                    markItemFailedForTask(task);
                    terminalBatches.add(task.batchUuid());
                    log.warn("Expired lease exhausted retry budget, taskUuid:{}, workerId:{}, epoch:{}, attempt:{}/{}",
                            task.uuid(), task.workerId(), task.claimEpoch(), task.attempt(), task.maxAttempts());
                } else {
                    log.warn("Recovered expired lease for retry, taskUuid:{}, previousWorker:{}, epoch:{}, attempt:{}/{}",
                            task.uuid(), task.workerId(), task.claimEpoch(), task.attempt(), task.maxAttempts());
                }
            }
            for (String batchUuid : terminalBatches) {
                repository.reconcileBatchCompletion(batchUuid).ifPresent(sig ->
                        sideEffects.add(new TerminalSideEffect(0L, sig.kbUuid(), sig)));
            }
            for (PersistentIndexTask task : recovered) {
                if (task.status() == IndexTaskStatus.FAILED) {
                    sideEffects.add(new TerminalSideEffect(task.ownerId(), task.kbUuid(), null));
                }
            }
            return recovered.size();
        });
        for (TerminalSideEffect effect : sideEffects) {
            postTerminalSideEffects(effect.ownerId(), effect.kbUuid(), effect.signal());
        }
        return recoveredCount == null ? 0 : recoveredCount;
    }

    /**
     * S3-03: Compensates any {@code OPEN} batch whose submission finished and all
     * child tasks reached a terminal state (e.g., if the worker crashed between task
     * completion and batch closeout). Signals route-profile rebuild at most once.
     */
    public int reconcileOpenBatches() {
        List<String> openBatches = repository.findOpenFinishedBatchUuids(50);
        int closed = 0;
        for (String batchUuid : openBatches) {
            Optional<PersistentIndexTaskRepository.RouteProfileSignal> signal =
                    transactionTemplate.execute(status -> repository.reconcileBatchCompletion(batchUuid));
            if (signal != null && signal.isPresent()) {
                routeProfileCoordinator.indexingCompleted(signal.get().kbUuid(), signal.get().generation());
            }
            Optional<PersistentIndexBatch> after = repository.findBatchByUuid(batchUuid);
            if (after.isPresent() && after.get().status() != IndexBatchStatus.OPEN) {
                closed++;
            }
        }
        return closed;
    }

    /**
     * S4-02: Cleans temporary {@code BUILDING} artifacts left behind when a worker
     * exited or was force-killed before publishing. Only transitions builds whose
     * owning task no longer holds an active PostgreSQL lease, and never touches
     * {@code is_active = true} builds.
     */
    public int cleanupOrphanedBuildingArtifacts(int limit) {
        List<PersistentIndexTaskRepository.OrphanedBuildingBuild> orphans =
                repository.findOrphanedBuildingBuilds(limit);
        if (orphans.isEmpty()) {
            return 0;
        }
        int cleaned = 0;
        GraphRag graphRag = GraphRagContext.get(KNOWLEDGE_BASE);
        boolean graphDisabled = "none".equalsIgnoreCase(properties.getGraphDatabase());
        for (PersistentIndexTaskRepository.OrphanedBuildingBuild orphan : orphans) {
            if (orphan.indexType() == IndexTaskType.GRAPH && (graphDisabled || graphRag == null)) {
                continue;
            }
            if (orphan.indexType() == IndexTaskType.GRAPH) {
                Optional<GraphWriteLockCoordinator.GraphWriteLease> lock = graphWriteLockCoordinator.tryAcquire(
                        orphan.kbUuid(), "orphan-cleanup", GraphWriteLockCoordinator.MODE_DOC_BUILD, 60L);
                if (lock.isEmpty()) {
                    continue;
                }
                try {
                    if (repository.failIndexBuild(orphan.buildUuid(), "ORPHANED_BUILDING",
                            "Cleaned orphaned graph build after worker lease expiry")) {
                        graphRag.cleanupDocumentVersion(orphan.kbUuid(), orphan.kbItemUuid(), orphan.buildUuid());
                        cleaned++;
                        log.info("Cleaned orphaned GRAPH temporary build, kbUuid:{}, kbItemUuid:{}, buildUuid:{}",
                                orphan.kbUuid(), orphan.kbItemUuid(), orphan.buildUuid());
                    }
                } catch (RuntimeException exception) {
                    log.warn("Failed to clean orphaned GRAPH build, kbItemUuid:{}, buildUuid:{}",
                            orphan.kbItemUuid(), orphan.buildUuid(), exception);
                } finally {
                    graphWriteLockCoordinator.release(lock.get());
                }
            } else if (orphan.indexType() == IndexTaskType.EMBEDDING) {
                try {
                    if (repository.failIndexBuild(orphan.buildUuid(), "ORPHANED_BUILDING",
                            "Cleaned orphaned embedding build after worker lease expiry")) {
                        embeddingService.deleteByItemUuidAndBuildUuid(orphan.kbItemUuid(), orphan.buildUuid());
                        cleaned++;
                        log.info("Cleaned orphaned EMBEDDING temporary build, kbUuid:{}, kbItemUuid:{}, buildUuid:{}",
                                orphan.kbUuid(), orphan.kbItemUuid(), orphan.buildUuid());
                    }
                } catch (RuntimeException exception) {
                    log.warn("Failed to clean orphaned EMBEDDING build, kbItemUuid:{}, buildUuid:{}",
                            orphan.kbItemUuid(), orphan.buildUuid(), exception);
                }
            }
        }
        return cleaned;
    }

    /**
     * S3-03: Rebuilds Redis {@code USER_INDEXING} owner counters from PostgreSQL
     * durable active tasks so lost Redis keys self-heal.
     */
    public void reconcileOwnerIndexingRedisCounters() {
        try {
            Map<Long, Long> activeByOwner = repository.countActiveTasksByOwner();
            for (Map.Entry<Long, Long> entry : activeByOwner.entrySet()) {
                String key = MessageFormat.format(USER_INDEXING, entry.getKey());
                stringRedisTemplate.opsForValue().set(key, String.valueOf(entry.getValue()), Duration.ofSeconds(90));
            }
        } catch (RuntimeException exception) {
            log.warn("Unable to reconcile owner indexing Redis counters from PostgreSQL", exception);
        }
    }

    public int cancelActiveTasksForItem(String kbItemUuid, String reason) {
        List<TerminalSideEffect> sideEffects = new ArrayList<>();
        Integer cancelledCount = transactionTemplate.execute(status -> {
            List<PersistentIndexTask> cancelled = repository.cancelActiveTasksForItem(
                    kbItemUuid, sanitizeErrorMessage(reason));
            Set<String> batches = new LinkedHashSet<>();
            for (PersistentIndexTask task : cancelled) {
                batches.add(task.batchUuid());
            }
            for (String batchUuid : batches) {
                repository.reconcileBatchCompletion(batchUuid).ifPresent(sig ->
                        sideEffects.add(new TerminalSideEffect(0L, sig.kbUuid(), sig)));
            }
            for (PersistentIndexTask task : cancelled) {
                sideEffects.add(new TerminalSideEffect(task.ownerId(), task.kbUuid(), null));
            }
            return cancelled.size();
        });
        for (TerminalSideEffect effect : sideEffects) {
            postTerminalSideEffects(effect.ownerId(), effect.kbUuid(), effect.signal());
        }
        return cancelledCount == null ? 0 : cancelledCount;
    }

    public int cancelActiveTasksForKnowledgeBase(String kbUuid, String reason) {
        Integer cancelledCount = transactionTemplate.execute(status -> {
            List<PersistentIndexTask> cancelled = repository.cancelActiveTasksForKnowledgeBase(
                    kbUuid, sanitizeErrorMessage(reason));
            Set<String> batches = new LinkedHashSet<>();
            for (PersistentIndexTask task : cancelled) {
                batches.add(task.batchUuid());
            }
            for (String batchUuid : batches) {
                repository.reconcileBatchCompletion(batchUuid);
            }
            return cancelled.size();
        });
        return cancelledCount == null ? 0 : cancelledCount;
    }

    private void cleanupOwnEmbeddingArtifact(String kbItemUuid, String buildUuid,
                                             String errorType, String errorMessage) {
        if (StringUtils.isBlank(buildUuid)) {
            return;
        }
        try {
            repository.failIndexBuild(buildUuid, errorType, errorMessage);
            embeddingService.deleteByItemUuidAndBuildUuid(kbItemUuid, buildUuid);
        } catch (RuntimeException exception) {
            log.warn("Failed to clean own temporary embedding artifact, kbItemUuid:{}, buildUuid:{}",
                    kbItemUuid, buildUuid, exception);
        }
    }

    private void cleanupOwnGraphArtifact(GraphRag graphRag, String kbUuid, String kbItemUuid,
                                         String buildUuid, String errorType, String errorMessage) {
        if (StringUtils.isBlank(buildUuid)) {
            return;
        }
        try {
            repository.failIndexBuild(buildUuid, errorType, errorMessage);
            if (graphRag != null) {
                graphRag.cleanupDocumentVersion(kbUuid, kbItemUuid, buildUuid);
            }
        } catch (RuntimeException exception) {
            log.warn("Failed to clean own temporary graph artifact, kbItemUuid:{}, buildUuid:{}",
                    kbItemUuid, buildUuid, exception);
        }
    }

    private static List<TextSegment> tagSegmentsWithBuildUuid(List<TextSegment> segments, String buildUuid) {
        List<TextSegment> tagged = new ArrayList<>(segments.size());
        for (TextSegment segment : segments) {
            Map<String, Object> md = new HashMap<>(segment.metadata().toMap());
            md.put(ZhiMeshConstant.MetadataKey.INDEX_BUILD_UUID, buildUuid);
            tagged.add(TextSegment.from(segment.text(), new Metadata(md)));
        }
        return tagged;
    }

    private Set<IndexTaskType> resolveTargetTaskTypes(List<String> rawIndexTypes) {
        Set<IndexTaskType> types = EnumSet.noneOf(IndexTaskType.class);
        ZhiMeshProperties.Retrieval.Bm25 bm25 = properties.getRetrieval().getBm25();
        if (rawIndexTypes != null) {
            for (String raw : rawIndexTypes) {
                IndexTaskType parsed = IndexTaskType.fromLegacyType(raw);
                if (parsed == null) {
                    continue;
                }
                if (parsed == IndexTaskType.FULLTEXT && !bm25.isEnabled()) {
                    continue;
                }
                types.add(parsed);
            }
        }
        if (bm25.isEnabled() && bm25.isAutoIndex() && !types.isEmpty()) {
            types.add(IndexTaskType.FULLTEXT);
        }
        return types;
    }

    private void resetItemStatusIntent(KnowledgeBaseItem item, IndexTaskType taskType) {
        LocalDateTime now = LocalDateTime.now();
        switch (taskType) {
            case FULLTEXT -> {
                if (item.getFulltextStatus() != FulltextStatusEnum.DOING) {
                    knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                            .eq(KnowledgeBaseItem::getId, item.getId())
                            .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.NONE)
                            .set(KnowledgeBaseItem::getFulltextStatusChangeTime, now));
                }
            }
            case EMBEDDING -> {
                if (item.getEmbeddingStatus() != EmbeddingStatusEnum.DOING) {
                    knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                            .eq(KnowledgeBaseItem::getId, item.getId())
                            .set(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.NONE)
                            .set(KnowledgeBaseItem::getEmbeddingStatusChangeTime, now));
                }
            }
            case GRAPH -> {
                if (item.getGraphicalStatus() != GraphicalStatusEnum.DOING) {
                    knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                            .eq(KnowledgeBaseItem::getId, item.getId())
                            .set(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.NONE)
                            .set(KnowledgeBaseItem::getGraphicalStatusChangeTime, now));
                }
            }
        }
    }

    private void markItemDoingForTask(PersistentIndexTask task) {
        LocalDateTime now = LocalDateTime.now();
        switch (task.indexType()) {
            case FULLTEXT -> knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                    .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.DOING)
                    .set(KnowledgeBaseItem::getFulltextStatusChangeTime, now)
                    .set(KnowledgeBaseItem::getFulltextStartedAt, now)
                    .set(KnowledgeBaseItem::getFulltextCompletedAt, null)
                    .set(KnowledgeBaseItem::getFulltextChunkSetUuid, ""));
            case EMBEDDING -> knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                    .set(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.DOING)
                    .set(KnowledgeBaseItem::getEmbeddingStatusChangeTime, now)
                    .set(KnowledgeBaseItem::getEmbeddingStartedAt, now)
                    .set(KnowledgeBaseItem::getEmbeddingCompletedAt, null));
            case GRAPH -> knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                    .set(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.DOING)
                    .set(KnowledgeBaseItem::getGraphicalStatusChangeTime, now)
                    .set(KnowledgeBaseItem::getGraphicalStartedAt, now)
                    .set(KnowledgeBaseItem::getGraphicalCompletedAt, null));
        }
    }

    private void markItemFailedForTask(PersistentIndexTask task) {
        LocalDateTime now = LocalDateTime.now();
        switch (task.indexType()) {
            case FULLTEXT -> knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                    .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.FAIL)
                    .set(KnowledgeBaseItem::getFulltextStatusChangeTime, now)
                    .set(KnowledgeBaseItem::getFulltextCompletedAt, now)
                    .set(KnowledgeBaseItem::getFulltextChunkSetUuid, ""));
            case EMBEDDING -> knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                    .set(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.FAIL)
                    .set(KnowledgeBaseItem::getEmbeddingStatusChangeTime, now)
                    .set(KnowledgeBaseItem::getEmbeddingCompletedAt, now));
            case GRAPH -> knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                    .set(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.FAIL)
                    .set(KnowledgeBaseItem::getGraphicalStatusChangeTime, now)
                    .set(KnowledgeBaseItem::getGraphicalCompletedAt, now));
        }
    }

    private LeaseHeartbeat startLeaseHeartbeat(PersistentIndexTask task) {
        if (lockRenewScheduler == null) {
            return LeaseHeartbeat.NOOP;
        }
        long leaseSeconds = Math.max(1L, properties.getIndexing().getPersistent().getLeaseSeconds());
        long configuredIntervalMs = properties.getIndexing().getPersistent().getLeaseRenewIntervalMs();
        long intervalMs = Math.max(100L, Math.min(configuredIntervalMs, Math.max(200L, leaseSeconds * 1000L / 3L)));
        AtomicBoolean lost = new AtomicBoolean(false);
        ScheduledFuture<?> future = lockRenewScheduler.scheduleAtFixedRate(() -> {
            try {
                boolean renewed = repository.renewLease(
                        task.uuid(), task.workerId(), task.claimEpoch(), leaseSeconds);
                if (!renewed) {
                    lost.set(true);
                    log.warn("Lost lease during heartbeat renewal, taskUuid:{}, workerId:{}, epoch:{}",
                            task.uuid(), task.workerId(), task.claimEpoch());
                }
            } catch (RuntimeException exception) {
                log.warn("Lease heartbeat renewal threw exception, taskUuid:{}, epoch:{}",
                        task.uuid(), task.claimEpoch(), exception);
            }
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        return new LeaseHeartbeat(future, lost);
    }

    private ScheduledFuture<?> startGraphLeaseRenewer(GraphWriteLockCoordinator.GraphWriteLease lease,
                                                      long leaseSeconds) {
        if (lockRenewScheduler == null) {
            return null;
        }
        long intervalMs = Math.max(500L, Math.min(20_000L, leaseSeconds * 1000L / 3L));
        return lockRenewScheduler.scheduleAtFixedRate(() -> {
            try {
                graphWriteLockCoordinator.renew(lease, leaseSeconds);
            } catch (RuntimeException exception) {
                log.warn("Graph write lock renewal failed, kbUuid:{}, fencingToken:{}",
                        lease.kbUuid(), lease.fencingToken(), exception);
            }
        }, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
    }

    private void handleExecutionFailure(PersistentIndexTask task, Exception exception) {
        String errorType = exception.getClass().getSimpleName();
        String sanitized = sanitizeErrorMessage(exception.getMessage());
        boolean retryable = !(exception instanceof IllegalArgumentException
                || exception instanceof Bm25UnavailableException)
                && task.attempt() < task.maxAttempts();

        PersistentIndexTaskRepository.RouteProfileSignal signal = transactionTemplate.execute(status -> {
            if (retryable) {
                long baseDelay = Math.max(1L, properties.getIndexing().getPersistent().getRetryBaseDelaySeconds());
                long delaySeconds = baseDelay * (1L << Math.min(6, Math.max(0, task.attempt() - 1)));
                repository.markRetryWait(task.uuid(), task.workerId(), task.claimEpoch(),
                        delaySeconds, errorType, sanitized);
                return null;
            }
            if (!repository.markFailed(task.uuid(), task.workerId(), task.claimEpoch(), errorType, sanitized)) {
                return null;
            }
            markItemFailedForTask(task);
            return repository.reconcileBatchCompletion(task.batchUuid()).orElse(null);
        });

        if (retryable) {
            log.warn("Persistent {} task failed transiently, scheduled retry, taskUuid:{}, attempt:{}/{}, errorType:{}",
                    task.indexType(), task.uuid(), task.attempt(), task.maxAttempts(), errorType);
        } else {
            postTerminalSideEffects(task.ownerId(), task.kbUuid(), signal);
            log.error("Persistent {} task failed terminally, taskUuid:{}, attempt:{}/{}, errorType:{}, message:{}",
                    task.indexType(), task.uuid(), task.attempt(), task.maxAttempts(), errorType, sanitized);
        }
    }

    private void cancelTaskAndReconcile(PersistentIndexTask task, String reason) {
        PersistentIndexTaskRepository.RouteProfileSignal signal = transactionTemplate.execute(status -> {
            if (!repository.markCancelled(task.uuid(), task.workerId(), task.claimEpoch(), sanitizeErrorMessage(reason))) {
                return null;
            }
            return repository.reconcileBatchCompletion(task.batchUuid()).orElse(null);
        });
        postTerminalSideEffects(task.ownerId(), task.kbUuid(), signal);
        log.info("Cancelled persistent {} task, taskUuid:{}, reason:{}", task.indexType(), task.uuid(), reason);
    }

    private void postTerminalSideEffects(long ownerId, String kbUuid,
                                         PersistentIndexTaskRepository.RouteProfileSignal signal) {
        if (signal != null) {
            routeProfileCoordinator.indexingCompleted(signal.kbUuid(), signal.generation());
        }
        try {
            stringRedisTemplate.opsForSet().add(KB_STATISTIC_RECALCULATE_SIGNAL, kbUuid);
        } catch (RuntimeException exception) {
            log.warn("Unable to queue knowledge-base statistics refresh, kbUuid:{}", kbUuid, exception);
        }
        clearStaleOwnerCounterIfIdle(ownerId);
    }

    private void clearStaleOwnerCounterIfIdle(long ownerId) {
        if (ownerId <= 0) {
            return;
        }
        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        if (!(cfg.isBm25SingleDocEnabled() && cfg.isEmbeddingEnabled() && cfg.isGraphEnabled())) {
            return;
        }
        try {
            if (!repository.hasActiveTasksForOwner(ownerId)) {
                stringRedisTemplate.delete(MessageFormat.format(USER_INDEXING, ownerId));
            }
        } catch (RuntimeException exception) {
            log.debug("Unable to clear idle owner indexing Redis counter, ownerId:{}", ownerId, exception);
        }
    }

    private Optional<PersistentIndexTask> resolveConflictWinner(
            String kbItemUuid, IndexTaskType taskType, String targetVersion,
            String configVersion, String idempotencyKey) {
        if (StringUtils.isNotBlank(idempotencyKey)) {
            Optional<PersistentIndexTask> byKey = repository.findByIdempotencyKey(kbItemUuid, taskType, idempotencyKey);
            if (byKey.isPresent()) {
                return byKey;
            }
        }
        return repository.findActiveTask(kbItemUuid, targetVersion, taskType, configVersion);
    }

    private KnowledgeBase loadKnowledgeBase(String kbUuid) {
        return knowledgeBaseMapper.selectOne(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(KnowledgeBase::getUuid, kbUuid));
    }

    private KnowledgeBaseItem loadKnowledgeBaseItem(String kbItemUuid) {
        return knowledgeBaseItemMapper.selectOne(new LambdaQueryWrapper<KnowledgeBaseItem>()
                .eq(KnowledgeBaseItem::getUuid, kbItemUuid));
    }

    private void scheduleAfterCommitNudge() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    notifyCommitListeners();
                }
            });
        } else {
            notifyCommitListeners();
        }
    }

    private void notifyCommitListeners() {
        for (Runnable listener : commitListeners) {
            try {
                listener.run();
            } catch (RuntimeException exception) {
                log.debug("Commit listener notification failed", exception);
            }
        }
    }

    public String computeTargetVersion(String remark) {
        return sha256(StringUtils.defaultString(remark));
    }

    public String computeFulltextConfigVersion(KnowledgeBase kb) {
        return computeConfigVersion(kb, IndexTaskType.FULLTEXT);
    }

    public String computeConfigVersion(KnowledgeBase kb, IndexTaskType taskType) {
        String splitStrategy = StringUtils.defaultIfBlank(kb.getIngestSplitStrategy(), "default");
        int maxSegmentSize = kb.getIngestMaxSegmentSize() == null ? 0 : kb.getIngestMaxSegmentSize();
        int overlap = kb.getIngestMaxOverlap() == null ? 0 : kb.getIngestMaxOverlap();
        String separator = StringUtils.defaultString(kb.getIngestCustomSeparator());
        String tokenEstimator = StringUtils.defaultIfBlank(kb.getIngestTokenEstimator(),
                ZhiMeshConstant.TokenEstimator.OPENAI);
        String base = String.join("|", splitStrategy, String.valueOf(maxSegmentSize),
                String.valueOf(overlap), separator, tokenEstimator);
        String payload = switch (taskType) {
            case FULLTEXT -> {
                ZhiMeshProperties.Retrieval.Bm25 bm25 = properties.getRetrieval().getBm25();
                yield String.join("|", "fulltext-v1", base,
                        StringUtils.defaultString(bm25.getAnalyzerVersion()),
                        String.valueOf(bm25.getK1()), String.valueOf(bm25.getB()));
            }
            case EMBEDDING -> String.join("|", "embedding-v1", base,
                    StringUtils.defaultIfBlank(properties.getEmbeddingModel(), "default"));
            case GRAPH -> String.join("|", "graph-v1", base,
                    String.valueOf(kb.getIngestModelId() == null ? 0L : kb.getIngestModelId()),
                    String.valueOf(kb.getQueryLlmTemperature() == null ? 0D : kb.getQueryLlmTemperature()));
        };
        return sha256(payload);
    }

    public static String sanitizeErrorMessage(String raw) {
        if (StringUtils.isBlank(raw)) {
            return "";
        }
        String redacted = SECRET_PATTERN.matcher(raw).replaceAll("[REDACTED]")
                .replace('\r', ' ')
                .replace('\n', ' ')
                .trim();
        return redacted.length() > MAX_ERROR_MESSAGE_LENGTH
                ? redacted.substring(0, MAX_ERROR_MESSAGE_LENGTH)
                : redacted;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record PersistentBatchEnqueueResult(
            String batchUuid,
            List<PersistentIndexTask> tasks,
            int createdCount,
            int deduplicatedCount) {
    }

    private record PublishOutcome(String buildUuid,
                                  PersistentIndexTaskRepository.RouteProfileSignal signal) {
    }

    private record TerminalSideEffect(long ownerId,
                                      String kbUuid,
                                      PersistentIndexTaskRepository.RouteProfileSignal signal) {
    }

    private static final class LeaseHeartbeat {
        private static final LeaseHeartbeat NOOP = new LeaseHeartbeat(null, new AtomicBoolean(false));
        private final ScheduledFuture<?> future;
        private final AtomicBoolean lost;

        LeaseHeartbeat(ScheduledFuture<?> future, AtomicBoolean lost) {
            this.future = future;
            this.lost = lost;
        }

        boolean leaseLost() {
            return lost.get();
        }

        void stop() {
            if (future != null) {
                future.cancel(false);
            }
        }
    }

    static final class StaleClaimEpochException extends RuntimeException {
        StaleClaimEpochException(String taskUuid, long claimEpoch) {
            super("Stale claim epoch " + claimEpoch + " for task " + taskUuid);
        }
    }
}
