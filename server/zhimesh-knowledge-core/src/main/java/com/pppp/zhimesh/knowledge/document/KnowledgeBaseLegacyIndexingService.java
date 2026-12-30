package com.pppp.zhimesh.knowledge.document;

import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.kernel.enums.GraphicalStatusEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.knowledge.graph.GraphRag;
import com.pppp.zhimesh.knowledge.graph.GraphRagContext;
import com.pppp.zhimesh.knowledge.indexing.persistent.GraphWriteLockCoordinator;
import com.pppp.zhimesh.knowledge.indexing.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.knowledge.indexing.service.CanonicalChunkSnapshot;
import com.pppp.zhimesh.knowledge.indexing.vo.EmbeddingIngestParam;
import com.pppp.zhimesh.knowledge.indexing.vo.GraphIngestParam;
import com.pppp.zhimesh.knowledge.retrieval.EmbeddingRagContext;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25IndexService;
import com.pppp.zhimesh.knowledge.routeprofile.KnowledgeRouteProfileCoordinator;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.languagemodel.SyncChatModelHandle;
import com.pppp.zhimesh.platform.languagemodel.SyncChatModelRegistry;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import dev.langchain4j.data.document.DefaultDocument;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.model.chat.ChatModel;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.text.MessageFormat;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;
import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_INDEXING;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.DOC_INDEX_TYPE_EMBEDDING;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.DOC_INDEX_TYPE_FULLTEXT;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.DOC_INDEX_TYPE_GRAPHICAL;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DOC_INDEX_DOING;

/**
 * Legacy in-process async indexing pipeline, drained full-KB graph wipe, and
 * legacy DOING-status timeout recovery for knowledge-base items.
 */
@Slf4j
@Service
public class KnowledgeBaseLegacyIndexingService {

    private Semaphore graphIngestSemaphore;
    private Semaphore embeddingIngestSemaphore;
    private int graphIngestPermits;

    @Resource
    private ZhiMeshProperties adiProperties;

    @Resource
    @Lazy
    private KnowledgeBaseLegacyIndexingService self;

    @Resource
    private KnowledgeBaseItemMapper baseMapper;

    @Resource
    private KnowledgeBaseItemService itemService;

    @Resource
    private KnowledgeBaseItemCleanupService cleanupService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private IKnowledgeEmbeddingService iKnowledgeEmbeddingService;

    @Resource
    private CanonicalChunkIndexService canonicalChunkIndexService;

    @Resource
    private Bm25IndexService bm25IndexService;

    @Resource
    private KnowledgeRouteProfileCoordinator routeProfileCoordinator;

    @Lazy
    @Resource
    private GraphWriteLockCoordinator graphWriteLockCoordinator;

    @PostConstruct
    void initializeIndexingConcurrency() {
        int graphConcurrency = Math.max(1, adiProperties.getIndexing().getGraphConcurrency());
        int embeddingConcurrency = Math.max(1, adiProperties.getIndexing().getEmbeddingConcurrency());
        graphIngestSemaphore = new Semaphore(graphConcurrency, true);
        embeddingIngestSemaphore = new Semaphore(embeddingConcurrency, true);
        graphIngestPermits = graphConcurrency;
        log.info("Knowledge-base indexing concurrency initialized, graph:{}, embedding:{}",
                graphConcurrency, embeddingConcurrency);
    }

    /** Batch-indexes authorized items of one knowledge base via legacy async execution. */
    public boolean checkAndIndexing(KnowledgeBase knowledgeBase, List<String> kbItemUuids, List<String> indexTypes) {
        List<KnowledgeBaseItem> items = new ArrayList<>();
        for (String kbItemUuid : kbItemUuids) {
            if (itemService.hasWritePrivilege(kbItemUuid)) {
                KnowledgeBaseItem item = itemService.getEnable(kbItemUuid);
                if (item != null) {
                    items.add(item);
                }
            }
        }
        if (items.isEmpty()) {
            return true;
        }
        IndexBatchCompletion batch = beginIndexBatch(knowledgeBase, indexTypes);
        try {
            for (KnowledgeBaseItem item : items) {
                submitIndexTask(ThreadContext.getCurrentUser(), knowledgeBase, item, indexTypes, batch);
            }
        } finally {
            batch.submissionFinished();
        }
        return true;
    }

    public IndexBatchCompletion beginIndexBatch(KnowledgeBase knowledgeBase, List<String> indexTypes) {
        long generation = requestsRouteProfileRebuild(indexTypes)
                ? routeProfileCoordinator.indexingRequested(knowledgeBase.getUuid()) : -1L;
        Runnable completion = generation > 0
                ? () -> routeProfileCoordinator.indexingCompleted(knowledgeBase.getUuid(), generation)
                : () -> { };
        return new IndexBatchCompletion(completion);
    }

    /**
     * Wipes the whole knowledge-base graph so a full rebuild starts clean. Drains
     * in-process graph-ingest permits and acquires a cross-process FULL_WIPE lease
     * through {@link GraphWriteLockCoordinator}.
     */
    public void cleanupKnowledgeBaseGraph(String kbUuid) {
        graphIngestSemaphore.acquireUninterruptibly(graphIngestPermits);
        GraphWriteLockCoordinator.GraphWriteLease crossProcessLease = null;
        try {
            if (graphWriteLockCoordinator != null) {
                long leaseSeconds = adiProperties == null ? 180L
                        : Math.max(5L, adiProperties.getIndexing().getPersistent().getGraphLockLeaseSeconds());
                long waitSeconds = adiProperties == null ? 10L
                        : Math.max(1L, adiProperties.getIndexing().getPersistent().getGraphLockWaitSeconds());
                crossProcessLease = graphWriteLockCoordinator.acquire(
                        kbUuid, "wipe-" + ProcessHandle.current().pid(),
                        GraphWriteLockCoordinator.MODE_FULL_WIPE, leaseSeconds,
                        Duration.ofSeconds(waitSeconds))
                        .orElseThrow(() -> new BaseException(A_DOC_INDEX_DOING));
            }
            knowledgeBaseGraphRag().cleanupKnowledgeBase(kbUuid);
        } finally {
            if (crossProcessLease != null) {
                graphWriteLockCoordinator.release(crossProcessLease);
            }
            graphIngestSemaphore.release(graphIngestPermits);
        }
    }

    /** Test seam: resolves the knowledge-base GraphRag without a static context. */
    GraphRag knowledgeBaseGraphRag() {
        return GraphRagContext.get(KNOWLEDGE_BASE);
    }

    public void submitIndexTask(User user, KnowledgeBase knowledgeBase, KnowledgeBaseItem item,
                                List<String> indexTypes, IndexBatchCompletion batch) {
        String userIndexKey = MessageFormat.format(USER_INDEXING, knowledgeBase.getOwnerId());
        batch.taskScheduled();
        try {
            stringRedisTemplate.opsForValue().increment(userIndexKey);
            stringRedisTemplate.expire(userIndexKey, 10, TimeUnit.MINUTES);
            self.asyncIndex(user, knowledgeBase, item, indexTypes, batch);
        } catch (RuntimeException exception) {
            decrementUserIndexing(userIndexKey);
            batch.taskCompleted();
            throw exception;
        }
    }

    @Async("indexingExecutor")
    public void asyncIndex(User user, KnowledgeBase knowledgeBase, KnowledgeBaseItem kbItem,
                           List<String> indexTypes, IndexBatchCompletion batch) {
        String userIndexKey = MessageFormat.format(USER_INDEXING, knowledgeBase.getOwnerId());
        List<String> requestedIndexTypes = indexTypes == null ? List.of() : List.copyOf(indexTypes);
        try {
            KnowledgeBaseItem currentItem = itemService.getEnable(kbItem.getUuid());
            if (currentItem == null) {
                log.info("Knowledge-base item disappeared before indexing, kbItemUuid:{}", kbItem.getUuid());
                return;
            }
            kbItem = currentItem;
            ZhiMeshProperties.Retrieval.Bm25 bm25Config = adiProperties.getRetrieval().getBm25();
            IndexRequestPlan plan = planIndexRequests(requestedIndexTypes,
                    EmbeddingStatusEnum.DOING == kbItem.getEmbeddingStatus(),
                    GraphicalStatusEnum.DOING == kbItem.getGraphicalStatus(),
                    FulltextStatusEnum.DOING == kbItem.getFulltextStatus(),
                    bm25Config.isEnabled(), bm25Config.isAutoIndex(),
                    adiProperties.getIndexing().isCanonicalChunkEnabled());

            Metadata metadata = new Metadata();
            metadata.put(ZhiMeshConstant.MetadataKey.KB_UUID, kbItem.getKbUuid());
            metadata.put(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, kbItem.getUuid());
            Document document = new DefaultDocument(kbItem.getRemark(), metadata);

            CanonicalChunkSnapshot snapshot = null;
            if (plan.canonicalChunksRequired()) {
                try {
                    snapshot = canonicalChunkIndexService.index(knowledgeBase, kbItem);
                } catch (Exception exception) {
                    log.error("Canonical chunk indexing failed, kbUuid:{}, kbItemUuid:{}",
                            kbItem.getKbUuid(), kbItem.getUuid(), exception);
                }
            }

            KnowledgeBaseItem indexedItem = itemService.getEnable(kbItem.getUuid());
            if (indexedItem == null) {
                return;
            }
            kbItem = indexedItem;
            document = new DefaultDocument(kbItem.getRemark(), metadata);

            if (plan.embeddingRequested()) {
                indexingEmbedding(knowledgeBase, kbItem, document, snapshot);
            }
            if (plan.bm25Requested()) {
                if (snapshot == null) {
                    log.warn("BM25 indexing skipped because canonical chunks are unavailable, kbUuid:{}, kbItemUuid:{}",
                            kbItem.getKbUuid(), kbItem.getUuid());
                    markBm25Failed(kbItem, null, "Canonical chunks are unavailable");
                } else {
                    indexingBm25(kbItem, snapshot);
                }
            }
            if (plan.graphRequested()) {
                indexingGraph(user, knowledgeBase, kbItem, document, snapshot);
            }
        } finally {
            try {
                stringRedisTemplate.opsForSet().add(KB_STATISTIC_RECALCULATE_SIGNAL, kbItem.getKbUuid());
            } catch (RuntimeException exception) {
                log.warn("Unable to queue knowledge-base statistics refresh, kbUuid:{}",
                        kbItem.getKbUuid(), exception);
            } finally {
                decrementUserIndexing(userIndexKey);
                batch.taskCompleted();
            }
        }
    }

    private void decrementUserIndexing(String userIndexKey) {
        try {
            Long remaining = stringRedisTemplate.opsForValue().decrement(userIndexKey);
            if (remaining != null && remaining <= 0) {
                stringRedisTemplate.delete(userIndexKey);
            }
        } catch (RuntimeException exception) {
            log.warn("Unable to update user indexing progress, key:{}", userIndexKey, exception);
        }
    }

    public static final class IndexBatchCompletion {
        private final AtomicLong remaining = new AtomicLong(1L);
        private final AtomicBoolean fired = new AtomicBoolean();
        private final Runnable completion;

        public IndexBatchCompletion(Runnable completion) {
            this.completion = completion;
        }

        public void taskScheduled() {
            remaining.incrementAndGet();
        }

        public void taskCompleted() {
            completeOne();
        }

        public void submissionFinished() {
            completeOne();
        }

        private void completeOne() {
            long pending = remaining.decrementAndGet();
            if (pending < 0) {
                throw new IllegalStateException("Index batch completed more than once");
            }
            if (pending == 0 && fired.compareAndSet(false, true)) {
                completion.run();
            }
        }
    }

    boolean requestsRouteProfileRebuild(List<String> indexTypes) {
        ZhiMeshProperties.Retrieval.Bm25 bm25 = adiProperties.getRetrieval().getBm25();
        return isRouteProfileIndexOperation(indexTypes, bm25.isEnabled(), bm25.isAutoIndex());
    }

    static boolean isRouteProfileIndexOperation(List<String> indexTypes,
                                                boolean bm25Enabled, boolean bm25AutoIndex) {
        List<String> requested = indexTypes == null ? List.of() : indexTypes;
        return requested.contains(DOC_INDEX_TYPE_EMBEDDING)
                || requested.contains(DOC_INDEX_TYPE_GRAPHICAL)
                || requested.contains(DOC_INDEX_TYPE_FULLTEXT)
                || bm25Enabled && bm25AutoIndex;
    }

    /** Per-branch execution plan resolved from requested index types and current statuses. */
    record IndexRequestPlan(boolean embeddingRequested, boolean bm25Requested,
                            boolean graphRequested, boolean canonicalChunksRequired) {
    }

    static IndexRequestPlan planIndexRequests(List<String> requestedIndexTypes,
                                              boolean embeddingInProgress,
                                              boolean graphInProgress,
                                              boolean fulltextInProgress,
                                              boolean bm25Enabled,
                                              boolean bm25AutoIndex,
                                              boolean canonicalChunkEnabled) {
        List<String> requested = requestedIndexTypes == null ? List.of() : requestedIndexTypes;
        boolean embeddingRequested = requested.contains(DOC_INDEX_TYPE_EMBEDDING) && !embeddingInProgress;
        boolean graphRequested = requested.contains(DOC_INDEX_TYPE_GRAPHICAL) && !graphInProgress;
        boolean bm25Requested = bm25Enabled
                && (bm25AutoIndex || requested.contains(DOC_INDEX_TYPE_FULLTEXT))
                && !fulltextInProgress;
        boolean canonicalChunksRequired = (canonicalChunkEnabled || bm25Requested)
                && (embeddingRequested || graphRequested || bm25Requested);
        return new IndexRequestPlan(embeddingRequested, bm25Requested, graphRequested, canonicalChunksRequired);
    }

    private void indexingEmbedding(KnowledgeBase knowledgeBase, KnowledgeBaseItem kbItem,
                                   Document document, CanonicalChunkSnapshot snapshot) {
        boolean embeddingLockAcquired = false;
        try {
            embeddingIngestSemaphore.acquire();
            embeddingLockAcquired = true;
            boolean started = ChainWrappers.lambdaUpdateChain(baseMapper)
                    .eq(KnowledgeBaseItem::getId, kbItem.getId())
                    .eq(snapshot != null, KnowledgeBaseItem::getActiveChunkSetUuid,
                            snapshot == null ? "" : snapshot.chunkSet().getUuid())
                    .set(KnowledgeBaseItem::getEmbeddingStatusChangeTime, LocalDateTime.now())
                    .set(KnowledgeBaseItem::getEmbeddingStartedAt, LocalDateTime.now())
                    .set(KnowledgeBaseItem::getEmbeddingCompletedAt, null)
                    .set(snapshot != null, KnowledgeBaseItem::getEmbeddingChunkSetUuid, "")
                    .set(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.DOING)
                    .update();
            if (!started && snapshot != null) {
                log.warn("Skipped stale embedding build, kbItemUuid:{}, chunkSetUuid:{}",
                        kbItem.getUuid(), snapshot.chunkSet().getUuid());
                return;
            }
            iKnowledgeEmbeddingService.deleteByItemUuid(kbItem.getUuid());
            if (snapshot != null) {
                EmbeddingRagContext.get(KNOWLEDGE_BASE).ingestSegments(snapshot.segments());
            } else {
                EmbeddingRagContext.get(KNOWLEDGE_BASE).ingest(document,
                        EmbeddingIngestParam.builder()
                                .overlap(knowledgeBase.getIngestMaxOverlap())
                                .strategy(knowledgeBase.getIngestSplitStrategy())
                                .maxSegmentSize(knowledgeBase.getIngestMaxSegmentSize())
                                .customSeparator(knowledgeBase.getIngestCustomSeparator())
                                .tokenEstimator(knowledgeBase.getIngestTokenEstimator())
                                .build());
            }
            boolean published = ChainWrappers.lambdaUpdateChain(baseMapper)
                    .eq(KnowledgeBaseItem::getId, kbItem.getId())
                    .eq(snapshot != null, KnowledgeBaseItem::getActiveChunkSetUuid,
                            snapshot == null ? "" : snapshot.chunkSet().getUuid())
                    .set(KnowledgeBaseItem::getEmbeddingStatusChangeTime, LocalDateTime.now())
                    .set(KnowledgeBaseItem::getEmbeddingCompletedAt, LocalDateTime.now())
                    .set(snapshot != null, KnowledgeBaseItem::getEmbeddingChunkSetUuid,
                            snapshot == null ? "" : snapshot.chunkSet().getUuid())
                    .set(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.DONE)
                    .update();
            if (!published && snapshot != null) {
                iKnowledgeEmbeddingService.deleteByItemUuid(kbItem.getUuid());
                log.warn("Discarded stale embedding completion, kbItemUuid:{}, chunkSetUuid:{}",
                        kbItem.getUuid(), snapshot.chunkSet().getUuid());
            }
        } catch (Exception e) {
            log.error("ingestForEmbedding error", e);
            ChainWrappers.lambdaUpdateChain(baseMapper)
                    .eq(KnowledgeBaseItem::getId, kbItem.getId())
                    .eq(snapshot != null, KnowledgeBaseItem::getActiveChunkSetUuid,
                            snapshot == null ? "" : snapshot.chunkSet().getUuid())
                    .set(KnowledgeBaseItem::getEmbeddingStatusChangeTime, LocalDateTime.now())
                    .set(KnowledgeBaseItem::getEmbeddingStatus, EmbeddingStatusEnum.FAIL)
                    .update();
        } finally {
            if (embeddingLockAcquired) {
                embeddingIngestSemaphore.release();
            }
        }
    }

    private void indexingBm25(KnowledgeBaseItem kbItem, CanonicalChunkSnapshot snapshot) {
        LocalDateTime startedAt = LocalDateTime.now();
        boolean started = ChainWrappers.lambdaUpdateChain(baseMapper)
                .eq(KnowledgeBaseItem::getId, kbItem.getId())
                .eq(KnowledgeBaseItem::getActiveChunkSetUuid, snapshot.chunkSet().getUuid())
                .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.DOING)
                .set(KnowledgeBaseItem::getFulltextStatusChangeTime, startedAt)
                .set(KnowledgeBaseItem::getFulltextStartedAt, startedAt)
                .set(KnowledgeBaseItem::getFulltextCompletedAt, null)
                .set(KnowledgeBaseItem::getFulltextChunkSetUuid, "")
                .update();
        if (!started) {
            log.warn("Skipped stale BM25 build, kbItemUuid:{}, chunkSetUuid:{}",
                    kbItem.getUuid(), snapshot.chunkSet().getUuid());
            return;
        }
        try {
            var result = bm25IndexService.rebuild(kbItem, snapshot);
            LocalDateTime completedAt = LocalDateTime.now();
            boolean published = ChainWrappers.lambdaUpdateChain(baseMapper)
                    .eq(KnowledgeBaseItem::getId, kbItem.getId())
                    .eq(KnowledgeBaseItem::getActiveChunkSetUuid, snapshot.chunkSet().getUuid())
                    .set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.DONE)
                    .set(KnowledgeBaseItem::getFulltextStatusChangeTime, completedAt)
                    .set(KnowledgeBaseItem::getFulltextCompletedAt, completedAt)
                    .set(KnowledgeBaseItem::getFulltextChunkSetUuid, snapshot.chunkSet().getUuid())
                    .update();
            if (!published) {
                log.warn("Discarded stale BM25 completion, kbItemUuid:{}, chunkSetUuid:{}",
                        kbItem.getUuid(), snapshot.chunkSet().getUuid());
                return;
            }
            log.info("BM25 index activated, kbUuid:{}, kbItemUuid:{}, buildUuid:{}, chunks:{}, postings:{}, analyzer:{}",
                    kbItem.getKbUuid(), kbItem.getUuid(), result.indexBuildUuid(), result.documentCount(),
                    result.postingCount(), result.analyzerVersion());
        } catch (Exception exception) {
            markBm25Failed(kbItem, snapshot, exception.getMessage());
            log.error("BM25 indexing failed, kbUuid:{}, kbItemUuid:{}",
                    kbItem.getKbUuid(), kbItem.getUuid(), exception);
        }
    }

    private void markBm25Failed(KnowledgeBaseItem kbItem, CanonicalChunkSnapshot snapshot, String message) {
        var update = ChainWrappers.lambdaUpdateChain(baseMapper)
                .eq(KnowledgeBaseItem::getId, kbItem.getId());
        if (snapshot != null) {
            update.eq(KnowledgeBaseItem::getActiveChunkSetUuid, snapshot.chunkSet().getUuid());
        }
        LocalDateTime now = LocalDateTime.now();
        update.set(KnowledgeBaseItem::getFulltextStatus, FulltextStatusEnum.FAIL)
                .set(KnowledgeBaseItem::getFulltextStatusChangeTime, now)
                .set(KnowledgeBaseItem::getFulltextCompletedAt, now)
                .set(KnowledgeBaseItem::getFulltextChunkSetUuid, "")
                .update();
        log.warn("BM25 index marked failed, kbItemUuid:{}, reason:{}", kbItem.getUuid(), message);
    }

    void indexingGraph(User user, KnowledgeBase knowledgeBase, KnowledgeBaseItem kbItem,
                       Document document, CanonicalChunkSnapshot snapshot) {
        boolean graphIngestLockAcquired = false;
        GraphRag graphRag = null;
        String graphIndexVersionUuid = UuidUtil.createShort();
        try {
            graphIngestSemaphore.acquire();
            graphIngestLockAcquired = true;
            graphRag = GraphRagContext.get(KNOWLEDGE_BASE);
            boolean started = ChainWrappers.lambdaUpdateChain(baseMapper)
                    .eq(KnowledgeBaseItem::getId, kbItem.getId())
                    .eq(snapshot != null, KnowledgeBaseItem::getActiveChunkSetUuid,
                            snapshot == null ? "" : snapshot.chunkSet().getUuid())
                    .set(KnowledgeBaseItem::getGraphicalStatusChangeTime, LocalDateTime.now())
                    .set(KnowledgeBaseItem::getGraphicalModelId, knowledgeBase.getIngestModelId())
                    .set(KnowledgeBaseItem::getGraphicalStartedAt, LocalDateTime.now())
                    .set(KnowledgeBaseItem::getGraphicalCompletedAt, null)
                    .set(snapshot != null, KnowledgeBaseItem::getGraphicalChunkSetUuid, "")
                    .set(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.DOING)
                    .update();
            if (!started && snapshot != null) {
                log.warn("Skipped stale graph build, kbItemUuid:{}, chunkSetUuid:{}",
                        kbItem.getUuid(), snapshot.chunkSet().getUuid());
                return;
            }
            graphRag.cleanupDocument(kbItem.getKbUuid(), kbItem.getUuid());
            SyncChatModelHandle modelHandle = SyncChatModelRegistry.getHandleById(knowledgeBase.getIngestModelId(), true);
            ChatModel chatModel = modelHandle.buildChatLLM(
                    ChatModelBuilderProperties.builder()
                            .temperature(knowledgeBase.getQueryLlmTemperature())
                            .timeout(Duration.ofSeconds(Math.max(1L,
                                    adiProperties.getIndexing().getGraphRequestTimeoutSeconds())))
                            .maxRetries(0)
                            .build()
            );

            graphRag.ingest(
                    GraphIngestParam.builder()
                            .user(user)
                            .document(document)
                            .overlap(knowledgeBase.getIngestMaxOverlap())
                            .strategy(knowledgeBase.getIngestSplitStrategy())
                            .maxSegmentSize(knowledgeBase.getIngestMaxSegmentSize())
                            .customSeparator(knowledgeBase.getIngestCustomSeparator())
                            .tokenEstimator(knowledgeBase.getIngestTokenEstimator())
                            .ChatModel(chatModel)
                            .identifyColumns(List.of(ZhiMeshConstant.MetadataKey.KB_UUID))
                            .appendColumns(List.of(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID))
                            .chunkSetUuid(snapshot == null ? "" : snapshot.chunkSet().getUuid())
                            .graphModelId(knowledgeBase.getIngestModelId())
                            .graphIndexVersionUuid(graphIndexVersionUuid)
                            .isFreeToken(modelHandle.getAiModel().getIsFree())
                            .build(),
                    snapshot == null ? null : snapshot.segments()
            );
            boolean published = ChainWrappers.lambdaUpdateChain(baseMapper)
                    .eq(KnowledgeBaseItem::getId, kbItem.getId())
                    .eq(snapshot != null, KnowledgeBaseItem::getActiveChunkSetUuid,
                            snapshot == null ? "" : snapshot.chunkSet().getUuid())
                    .set(KnowledgeBaseItem::getGraphicalStatusChangeTime, LocalDateTime.now())
                    .set(KnowledgeBaseItem::getGraphicalCompletedAt, LocalDateTime.now())
                    .set(snapshot != null, KnowledgeBaseItem::getGraphicalChunkSetUuid,
                            snapshot == null ? "" : snapshot.chunkSet().getUuid())
                    .set(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.DONE)
                    .update();
            if (!published && snapshot != null) {
                graphRag.cleanupDocument(kbItem.getKbUuid(), kbItem.getUuid());
                log.warn("Discarded stale graph completion, kbItemUuid:{}, chunkSetUuid:{}",
                        kbItem.getUuid(), snapshot.chunkSet().getUuid());
            } else if (published) {
                cleanupService.removeGraphCleanupRetryMarker(kbItem.getKbUuid(), kbItem.getUuid());
            }
        } catch (Exception e) {
            log.error("ingestForGraph error, kbUuid:{}, kbItemUuid:{}, title:{}",
                    kbItem.getKbUuid(), kbItem.getUuid(), kbItem.getTitle(), e);
            if (graphIngestLockAcquired && graphRag != null) {
                try {
                    graphRag.cleanupDocument(kbItem.getKbUuid(), kbItem.getUuid());
                } catch (Exception cleanupException) {
                    log.error("cleanup failed graph ingestion, kbUuid:{}, kbItemUuid:{}, title:{}",
                            kbItem.getKbUuid(), kbItem.getUuid(), kbItem.getTitle(), cleanupException);
                    cleanupService.queueGraphCleanupRetry(kbItem.getKbUuid(), kbItem.getUuid());
                }
            }
            ChainWrappers.lambdaUpdateChain(baseMapper)
                    .eq(KnowledgeBaseItem::getId, kbItem.getId())
                    .set(KnowledgeBaseItem::getGraphicalStatusChangeTime, LocalDateTime.now())
                    .set(KnowledgeBaseItem::getGraphicalStatus, GraphicalStatusEnum.FAIL)
                    .update();
        } finally {
            if (graphIngestLockAcquired) {
                graphIngestSemaphore.release();
            }
        }
    }
}
