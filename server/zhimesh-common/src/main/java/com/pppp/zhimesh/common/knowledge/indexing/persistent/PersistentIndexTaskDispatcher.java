package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.cosntant.ZhiMeshConstant;
import com.pppp.zhimesh.common.entity.KnowledgeBase;
import com.pppp.zhimesh.common.entity.KnowledgeBaseItem;
import com.pppp.zhimesh.common.enums.FulltextStatusEnum;
import com.pppp.zhimesh.common.exception.BaseException;
import com.pppp.zhimesh.common.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.common.mapper.KnowledgeBaseItemMapper;
import com.pppp.zhimesh.common.mapper.KnowledgeBaseMapper;
import com.pppp.zhimesh.common.rag.bm25.Bm25IndexBuildResult;
import com.pppp.zhimesh.common.rag.bm25.Bm25IndexService;
import com.pppp.zhimesh.common.rag.bm25.Bm25UnavailableException;
import com.pppp.zhimesh.common.rag.profile.KnowledgeRouteProfileCoordinator;
import com.pppp.zhimesh.common.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.common.service.CanonicalChunkSnapshot;
import com.pppp.zhimesh.common.util.TraceContext;
import com.pppp.zhimesh.common.util.UuidUtil;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import static com.pppp.zhimesh.common.cosntant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;
import static com.pppp.zhimesh.common.enums.ErrorEnum.A_DATA_NOT_FOUND;

/**
 * Transactional enqueue, claim, and execution coordinator for durable
 * PostgreSQL-backed indexing tasks (S3-01 starts with manual single-document
 * FULLTEXT/BM25 tasks).
 */
@Slf4j
@Service
public class PersistentIndexTaskDispatcher {

    private static final Pattern SECRET_PATTERN = Pattern.compile(
            "(?i)(bearer\\s+[a-z0-9._\\-]+|ext-[a-z0-9._\\-]+|sk-[a-z0-9._\\-]+|api[_-]?key\\s*[:=]\\s*\\S+)");
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500;

    private final PersistentIndexTaskRepository repository;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final KnowledgeBaseItemMapper knowledgeBaseItemMapper;
    private final CanonicalChunkIndexService canonicalChunkIndexService;
    private final Bm25IndexService bm25IndexService;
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
     * Enqueues one manual single-document FULLTEXT indexing task and updates
     * business intent in the same PostgreSQL transaction.
     *
     * <p>Deduplicates active tasks by {@code (kb_item_uuid, target_version, index_type, config_version)},
     * returns existing rows for identical {@code idempotencyKey}, and assigns a
     * new {@code rebuildGeneration} for explicit rebuilds after prior completion.
     */
    @Transactional(rollbackFor = Exception.class)
    public PersistentIndexEnqueueResult enqueueManualFulltextTask(
            KnowledgePrincipal principal,
            KnowledgeBase knowledgeBase,
            String kbItemUuid,
            String idempotencyKey,
            String traceId) {
        if (knowledgeBase == null || StringUtils.isBlank(kbItemUuid)) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        KnowledgeBaseItem lockedItem = knowledgeBaseItemMapper.selectOne(
                new LambdaQueryWrapper<KnowledgeBaseItem>()
                        .eq(KnowledgeBaseItem::getUuid, kbItemUuid)
                        .last("FOR UPDATE"));
        if (lockedItem == null || !knowledgeBase.getUuid().equals(lockedItem.getKbUuid())) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }

        String normalizedKey = StringUtils.trimToEmpty(idempotencyKey);
        if (StringUtils.isNotBlank(normalizedKey)) {
            Optional<PersistentIndexTask> existingByKey = repository.findByIdempotencyKey(
                    lockedItem.getUuid(), IndexTaskType.FULLTEXT, normalizedKey);
            if (existingByKey.isPresent()) {
                return new PersistentIndexEnqueueResult(existingByKey.get(), false, existingByKey.get().batchUuid());
            }
        }

        String targetVersion = computeTargetVersion(lockedItem.getRemark());
        String configVersion = computeFulltextConfigVersion(knowledgeBase);

        Optional<PersistentIndexTask> active = repository.findActiveTask(
                lockedItem.getUuid(), targetVersion, IndexTaskType.FULLTEXT, configVersion);
        if (active.isPresent()) {
            return new PersistentIndexEnqueueResult(active.get(), false, active.get().batchUuid());
        }

        long routeProfileGeneration = Math.max(0L, routeProfileCoordinator.indexingRequested(knowledgeBase.getUuid()));
        String batchUuid = UuidUtil.createShort();
        long actorId = principal != null && principal.userId() != null ? principal.userId() : 0L;
        String actorUuid = principal != null ? StringUtils.defaultString(principal.userUuid()) : "";
        boolean actorAdmin = principal != null && principal.admin();
        String effectiveTraceId = StringUtils.isNotBlank(traceId) ? traceId : StringUtils.defaultString(TraceContext.current());
        long ownerId = knowledgeBase.getOwnerId() == null ? actorId : knowledgeBase.getOwnerId();

        repository.insertBatch(
                batchUuid, knowledgeBase.getId(), knowledgeBase.getUuid(), ownerId,
                actorId, actorUuid, actorAdmin, effectiveTraceId,
                IndexTaskType.FULLTEXT.name(), false, routeProfileGeneration, true, 1);

        long rebuildGeneration = repository.nextRebuildGeneration(lockedItem.getUuid(), IndexTaskType.FULLTEXT);
        int maxAttempts = Math.max(1, properties.getIndexing().getPersistent().getMaxAttempts());
        String taskUuid = UuidUtil.createShort();

        Optional<PersistentIndexTask> inserted = repository.tryInsertTask(
                taskUuid, batchUuid, knowledgeBase.getId(), knowledgeBase.getUuid(), ownerId,
                lockedItem.getId(), lockedItem.getUuid(), targetVersion, rebuildGeneration,
                IndexTaskType.FULLTEXT, configVersion, normalizedKey,
                actorId, actorUuid, actorAdmin, effectiveTraceId, maxAttempts);

        if (inserted.isEmpty()) {
            repository.markBatchCancelledEmpty(batchUuid);
            PersistentIndexTask winner = resolveConflictWinner(
                    lockedItem.getUuid(), targetVersion, configVersion, normalizedKey)
                    .orElseThrow(() -> new IllegalStateException("Concurrent task conflict without winning row"));
            return new PersistentIndexEnqueueResult(winner, false, winner.batchUuid());
        }

        // Write business state intent in the SAME database transaction so a rollback
        // hides both the task row and the status reset.
        if (lockedItem.getFulltextStatus() != FulltextStatusEnum.DOING) {
            knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getId, lockedItem.getId())
                    .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.NONE)
                    .set(KnowledgeBaseItem::getFulltextStatusChangeTime, LocalDateTime.now()));
        }

        scheduleAfterCommitNudge();
        log.info("Enqueued persistent FULLTEXT task, taskUuid:{}, batchUuid:{}, kbItemUuid:{}, generation:{}",
                taskUuid, batchUuid, lockedItem.getUuid(), rebuildGeneration);
        return new PersistentIndexEnqueueResult(inserted.get(), true, batchUuid);
    }

    /**
     * Claims at most one due FULLTEXT task in a short transaction without
     * executing it yet.
     */
    public Optional<PersistentIndexTask> claimNextFulltextTask(String workerId) {
        long leaseSeconds = Math.max(1L, properties.getIndexing().getPersistent().getLeaseSeconds());
        Optional<PersistentIndexTask> claimed = transactionTemplate.execute(status -> {
            Optional<PersistentIndexTask> taskOpt = repository.claimNextDueTask(
                    workerId, leaseSeconds, Set.of(IndexTaskType.FULLTEXT));
            taskOpt.ifPresent(task -> {
                LocalDateTime now = LocalDateTime.now();
                knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                        .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                        .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.DOING)
                        .set(KnowledgeBaseItem::getFulltextStatusChangeTime, now)
                        .set(KnowledgeBaseItem::getFulltextStartedAt, now)
                        .set(KnowledgeBaseItem::getFulltextCompletedAt, null)
                        .set(KnowledgeBaseItem::getFulltextChunkSetUuid, ""));
            });
            return taskOpt;
        });
        return claimed == null ? Optional.empty() : claimed;
    }

    /**
     * Claims at most one due FULLTEXT task in a short transaction, then runs
     * canonical chunking + BM25 indexing outside the claim transaction with
     * periodic lease renewal, publishing under {@code (uuid, worker_id, claim_epoch, lease)} fencing.
     *
     * @return {@code true} if a task was claimed and processed.
     */
    public boolean claimAndExecuteNextFulltextTask(String workerId) {
        Optional<PersistentIndexTask> claimed = claimNextFulltextTask(workerId);
        if (claimed.isEmpty()) {
            return false;
        }
        executeClaimedFulltextTask(claimed.get());
        return true;
    }

    /**
     * Executes a previously claimed FULLTEXT task while actively renewing its
     * PostgreSQL lease. Rejects any late publish if the lease expired or another
     * worker took over a newer claim epoch.
     */
    public void executeClaimedFulltextTask(PersistentIndexTask task) {
        String effectiveTrace = StringUtils.isNotBlank(task.traceId()) ? task.traceId() : TraceContext.current();
        LeaseHeartbeat heartbeat = startLeaseHeartbeat(task);
        try (TraceContext ignored = TraceContext.open(effectiveTrace)) {
            KnowledgeBase kb = knowledgeBaseMapper.selectOne(new LambdaQueryWrapper<KnowledgeBase>()
                    .eq(KnowledgeBase::getUuid, task.kbUuid()));
            KnowledgeBaseItem item = knowledgeBaseItemMapper.selectOne(new LambdaQueryWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid()));
            if (kb == null || item == null) {
                cancelTaskAndReconcile(task, "Knowledge base or item no longer exists");
                return;
            }
            String currentVersion = computeTargetVersion(item.getRemark());
            if (!task.targetVersion().equals(currentVersion)) {
                cancelTaskAndReconcile(task, "Item content changed before task execution");
                return;
            }

            CanonicalChunkSnapshot snapshot = canonicalChunkIndexService.index(kb, item);
            KnowledgeBaseItem reloaded = knowledgeBaseItemMapper.selectOne(new LambdaQueryWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid()));
            if (reloaded == null || !task.targetVersion().equals(computeTargetVersion(reloaded.getRemark()))) {
                cancelTaskAndReconcile(task, "Item content changed during canonical chunking");
                return;
            }

            if (heartbeat.leaseLost()) {
                throw new StaleClaimEpochException(task.uuid(), task.claimEpoch());
            }

            PublishOutcome outcome = transactionTemplate.execute(status -> {
                Bm25IndexBuildResult buildResult = bm25IndexService.rebuild(reloaded, snapshot);
                boolean taskMarked = repository.markSucceeded(
                        task.uuid(), task.workerId(), task.claimEpoch(), buildResult.indexBuildUuid());
                if (!taskMarked) {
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
                return new PublishOutcome(buildResult, signal.orElse(null));
            });

            if (outcome != null) {
                postTerminalSideEffects(task.kbUuid(), outcome.signal());
                log.info("Persistent FULLTEXT task succeeded, taskUuid:{}, epoch:{}, buildUuid:{}, chunks:{}",
                        task.uuid(), task.claimEpoch(), outcome.buildResult().indexBuildUuid(),
                        outcome.buildResult().documentCount());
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
                    markItemFailedForExpiredTask(task);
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
                        sideEffects.add(new TerminalSideEffect(sig.kbUuid(), sig)));
            }
            for (PersistentIndexTask task : recovered) {
                if (task.status() == IndexTaskStatus.FAILED) {
                    sideEffects.add(new TerminalSideEffect(task.kbUuid(), null));
                }
            }
            return recovered.size();
        });
        for (TerminalSideEffect effect : sideEffects) {
            postTerminalSideEffects(effect.kbUuid(), effect.signal());
        }
        return recoveredCount == null ? 0 : recoveredCount;
    }

    /**
     * Cancels all non-terminal persistent tasks for an item (e.g. on content edit
     * or document deletion) and reconciles any affected batches.
     */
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
                        sideEffects.add(new TerminalSideEffect(sig.kbUuid(), sig)));
            }
            return cancelled.size();
        });
        for (TerminalSideEffect effect : sideEffects) {
            postTerminalSideEffects(effect.kbUuid(), effect.signal());
        }
        return cancelledCount == null ? 0 : cancelledCount;
    }

    /**
     * Cancels all non-terminal persistent tasks for a deleted knowledge base.
     */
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

    private void markItemFailedForExpiredTask(PersistentIndexTask task) {
        if (task.indexType() == IndexTaskType.FULLTEXT) {
            LocalDateTime now = LocalDateTime.now();
            knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                    .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.FAIL)
                    .set(KnowledgeBaseItem::getFulltextStatusChangeTime, now)
                    .set(KnowledgeBaseItem::getFulltextCompletedAt, now)
                    .set(KnowledgeBaseItem::getFulltextChunkSetUuid, ""));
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
            boolean marked = repository.markFailed(
                    task.uuid(), task.workerId(), task.claimEpoch(), errorType, sanitized);
            if (!marked) {
                return null;
            }
            LocalDateTime now = LocalDateTime.now();
            knowledgeBaseItemMapper.update(null, new LambdaUpdateWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getUuid, task.kbItemUuid())
                    .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.FAIL)
                    .set(KnowledgeBaseItem::getFulltextStatusChangeTime, now)
                    .set(KnowledgeBaseItem::getFulltextCompletedAt, now)
                    .set(KnowledgeBaseItem::getFulltextChunkSetUuid, ""));
            return repository.reconcileBatchCompletion(task.batchUuid()).orElse(null);
        });

        if (retryable) {
            log.warn("Persistent FULLTEXT task failed transiently, scheduled retry, taskUuid:{}, attempt:{}/{}, errorType:{}",
                    task.uuid(), task.attempt(), task.maxAttempts(), errorType);
        } else {
            postTerminalSideEffects(task.kbUuid(), signal);
            log.error("Persistent FULLTEXT task failed terminally, taskUuid:{}, attempt:{}/{}, errorType:{}, message:{}",
                    task.uuid(), task.attempt(), task.maxAttempts(), errorType, sanitized);
        }
    }

    private void cancelTaskAndReconcile(PersistentIndexTask task, String reason) {
        PersistentIndexTaskRepository.RouteProfileSignal signal = transactionTemplate.execute(status -> {
            boolean cancelled = repository.markCancelled(
                    task.uuid(), task.workerId(), task.claimEpoch(), sanitizeErrorMessage(reason));
            if (!cancelled) {
                return null;
            }
            return repository.reconcileBatchCompletion(task.batchUuid()).orElse(null);
        });
        postTerminalSideEffects(task.kbUuid(), signal);
        log.info("Cancelled persistent FULLTEXT task, taskUuid:{}, reason:{}", task.uuid(), reason);
    }

    private void postTerminalSideEffects(String kbUuid, PersistentIndexTaskRepository.RouteProfileSignal signal) {
        if (signal != null) {
            routeProfileCoordinator.indexingCompleted(signal.kbUuid(), signal.generation());
        }
        try {
            stringRedisTemplate.opsForSet().add(KB_STATISTIC_RECALCULATE_SIGNAL, kbUuid);
        } catch (RuntimeException exception) {
            log.warn("Unable to queue knowledge-base statistics refresh, kbUuid:{}", kbUuid, exception);
        }
    }

    private Optional<PersistentIndexTask> resolveConflictWinner(
            String kbItemUuid, String targetVersion, String configVersion, String idempotencyKey) {
        if (StringUtils.isNotBlank(idempotencyKey)) {
            Optional<PersistentIndexTask> byKey = repository.findByIdempotencyKey(
                    kbItemUuid, IndexTaskType.FULLTEXT, idempotencyKey);
            if (byKey.isPresent()) {
                return byKey;
            }
        }
        return repository.findActiveTask(kbItemUuid, targetVersion, IndexTaskType.FULLTEXT, configVersion);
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
        ZhiMeshProperties.Retrieval.Bm25 bm25 = properties.getRetrieval().getBm25();
        String splitStrategy = StringUtils.defaultIfBlank(kb.getIngestSplitStrategy(), "default");
        int maxSegmentSize = kb.getIngestMaxSegmentSize() == null ? 0 : kb.getIngestMaxSegmentSize();
        int overlap = kb.getIngestMaxOverlap() == null ? 0 : kb.getIngestMaxOverlap();
        String separator = StringUtils.defaultString(kb.getIngestCustomSeparator());
        String tokenEstimator = StringUtils.defaultIfBlank(kb.getIngestTokenEstimator(),
                ZhiMeshConstant.TokenEstimator.OPENAI);
        String payload = String.join("|",
                "fulltext-v1",
                splitStrategy,
                String.valueOf(maxSegmentSize),
                String.valueOf(overlap),
                separator,
                tokenEstimator,
                StringUtils.defaultString(bm25.getAnalyzerVersion()),
                String.valueOf(bm25.getK1()),
                String.valueOf(bm25.getB()));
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

    private record PublishOutcome(Bm25IndexBuildResult buildResult,
                                  PersistentIndexTaskRepository.RouteProfileSignal signal) {
    }

    private record TerminalSideEffect(String kbUuid,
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
