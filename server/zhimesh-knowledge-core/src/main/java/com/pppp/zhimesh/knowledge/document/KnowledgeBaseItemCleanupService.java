package com.pppp.zhimesh.knowledge.document;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.toolkit.ChainWrappers;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.enums.GraphicalStatusEnum;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.knowledge.graph.GraphRag;
import com.pppp.zhimesh.knowledge.graph.GraphRagContext;
import com.pppp.zhimesh.knowledge.graph.KnowledgeBaseGraphCleanupService;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.knowledge.indexing.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25IndexService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_GRAPH_CLEANUP_RETRY_SIGNAL;
import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE;

/**
 * Owns knowledge-base item deletion (transactional PG cleanup + async
 * cross-process locked graph cleanup) and the Redis retry queue for deferred
 * document graph cleanups (S6 L4).
 */
@Slf4j
@Service
public class KnowledgeBaseItemCleanupService {

    private final KnowledgeBaseItemMapper itemMapper;
    private final KnowledgeBaseItemService itemService;
    private final Bm25IndexService bm25IndexService;
    private final CanonicalChunkIndexService canonicalChunkIndexService;
    private final IKnowledgeEmbeddingService embeddingService;
    private final KnowledgeBaseGraphCleanupService graphCleanupService;
    private final StringRedisTemplate stringRedisTemplate;
    @Nullable
    private final PersistentIndexTaskDispatcher persistentIndexTaskDispatcher;
    @Nullable
    private KnowledgeBaseItemCleanupService self;

    @Autowired
    public KnowledgeBaseItemCleanupService(
            KnowledgeBaseItemMapper itemMapper,
            KnowledgeBaseItemService itemService,
            Bm25IndexService bm25IndexService,
            CanonicalChunkIndexService canonicalChunkIndexService,
            IKnowledgeEmbeddingService embeddingService,
            KnowledgeBaseGraphCleanupService graphCleanupService,
            StringRedisTemplate stringRedisTemplate,
            @Lazy @Autowired(required = false) @Nullable PersistentIndexTaskDispatcher persistentIndexTaskDispatcher) {
        this.itemMapper = itemMapper;
        this.itemService = itemService;
        this.bm25IndexService = bm25IndexService;
        this.canonicalChunkIndexService = canonicalChunkIndexService;
        this.embeddingService = embeddingService;
        this.graphCleanupService = graphCleanupService;
        this.stringRedisTemplate = stringRedisTemplate;
        this.persistentIndexTaskDispatcher = persistentIndexTaskDispatcher;
    }

    @Lazy
    @Autowired(required = false)
    void setSelf(@Nullable KnowledgeBaseItemCleanupService self) {
        this.self = self;
    }

    @Transactional
    public boolean softDelete(String uuid) {
        itemService.checkWritePrivilege(uuid);
        KnowledgeBaseItem item = itemMapper.getByUuid(uuid);
        if (item == null) {
            return false;
        }
        // Remove derived FULLTEXT rows before their canonical chunks, then remove
        // the item itself. This keeps all PostgreSQL-backed retrieval state scoped
        // to the same transaction.
        if (persistentIndexTaskDispatcher != null) {
            persistentIndexTaskDispatcher.cancelActiveTasksForItem(uuid, "Item deleted");
        }
        bm25IndexService.deleteByItemUuid(uuid);
        canonicalChunkIndexService.deleteByItemUuid(uuid);
        boolean success = itemMapper.delete(new LambdaQueryWrapper<KnowledgeBaseItem>()
                .eq(KnowledgeBaseItem::getUuid, uuid)) > 0;
        if (!success) {
            return false;
        }
        embeddingService.deleteByItemUuid(uuid);
        cleanupDeletedItemGraph(item);

        stringRedisTemplate.opsForSet().add(KB_STATISTIC_RECALCULATE_SIGNAL, item.getKbUuid());
        return true;
    }

    /**
     * Queues the graph cleanup of a deleted item without blocking the caller.
     * Falls back to synchronous locked cleanup if the background executor
     * rejects, and queues a retry marker if the cross-process lock is busy or
     * the graph store fails.
     */
    private void cleanupDeletedItemGraph(KnowledgeBaseItem item) {
        if (item.getGraphicalStatus() == null || item.getGraphicalStatus() == GraphicalStatusEnum.NONE) {
            return;
        }
        try {
            if (self != null) {
                self.cleanupDeletedItemGraphAsync(item.getKbUuid(), item.getUuid());
            } else {
                cleanupDeletedItemGraphQuietly(item.getKbUuid(), item.getUuid());
            }
        } catch (RuntimeException exception) {
            log.warn("Graph cleanup of deleted item could not be queued, kbItemUuid:{}",
                    item.getUuid(), exception);
            try {
                cleanupDeletedItemGraphQuietly(item.getKbUuid(), item.getUuid());
            } catch (RuntimeException fallbackException) {
                log.error("Graph cleanup of deleted item failed, kbUuid:{}, kbItemUuid:{}",
                        item.getKbUuid(), item.getUuid(), fallbackException);
                queueGraphCleanupRetry(item.getKbUuid(), item.getUuid());
            }
        }
    }

    @Async("backgroundExecutor")
    public void cleanupDeletedItemGraphAsync(String kbUuid, String kbItemUuid) {
        cleanupDeletedItemGraphQuietly(kbUuid, kbItemUuid);
    }

    void cleanupDeletedItemGraphQuietly(String kbUuid, String kbItemUuid) {
        boolean cleaned = graphCleanupService.cleanupDocumentForDeletion(kbUuid, kbItemUuid);
        if (!cleaned) {
            // Lock was held by an active worker or graph store failed; schedule
            // a deferred retry so the deleted item's graph contribution is still reclaimed.
            queueGraphCleanupRetry(kbUuid, kbItemUuid);
        }
    }

    /** Retry-marker format: "kbUuid:kbItemUuid". */
    static String graphCleanupRetryMember(String kbUuid, String kbItemUuid) {
        return kbUuid + ":" + kbItemUuid;
    }

    /**
     * Queues the Redis retry marker for a graph cleanup that failed or could
     * not acquire the graph lock; Redis unavailability only warns so it never
     * blocks deletion or indexing failure write-backs.
     */
    public void queueGraphCleanupRetry(String kbUuid, String kbItemUuid) {
        try {
            stringRedisTemplate.opsForSet()
                    .add(KB_GRAPH_CLEANUP_RETRY_SIGNAL, graphCleanupRetryMember(kbUuid, kbItemUuid));
        } catch (RuntimeException exception) {
            log.warn("Unable to queue graph cleanup retry, kbUuid:{}, kbItemUuid:{}",
                    kbUuid, kbItemUuid, exception);
        }
    }

    /** Removes one retry marker after cleanup succeeded or a rebuild superseded it. */
    public void removeGraphCleanupRetryMarker(String kbUuid, String kbItemUuid) {
        removeGraphCleanupRetryMember(graphCleanupRetryMember(kbUuid, kbItemUuid));
    }

    private void removeGraphCleanupRetryMember(String member) {
        try {
            stringRedisTemplate.opsForSet().remove(KB_GRAPH_CLEANUP_RETRY_SIGNAL, member);
        } catch (RuntimeException exception) {
            log.warn("Unable to remove graph cleanup retry marker, member:{}", member, exception);
        }
    }

    /**
     * Retries deferred document graph cleanups guarded by item status and
     * {@link KnowledgeBaseGraphCleanupService#cleanupDocumentForRetry}. Never
     * throws so scheduled recovery ticks always complete.
     */
    public void retryPendingGraphCleanups() {
        Set<String> members;
        try {
            members = stringRedisTemplate.opsForSet().members(KB_GRAPH_CLEANUP_RETRY_SIGNAL);
        } catch (RuntimeException exception) {
            log.warn("Unable to read pending graph cleanup markers", exception);
            return;
        }
        if (members == null || members.isEmpty()) {
            return;
        }
        for (String member : members) {
            String[] parts = member.split(":", 2);
            if (parts.length != 2 || StringUtils.isAnyBlank(parts[0], parts[1])) {
                removeGraphCleanupRetryMember(member);
                log.warn("Dropped malformed graph cleanup retry marker, member:{}", member);
                continue;
            }
            try {
                GraphRag graphRag = knowledgeBaseGraphRag();
                if (null == graphRag) {
                    log.warn("Knowledge-base GraphRag is not available, graph cleanup retry kept, member:{}", member);
                    continue;
                }
                if (!shouldActOnGraphCleanupMarker(parts[1], member)) {
                    continue;
                }
                if (graphCleanupService.cleanupDocumentForRetry(graphRag, parts[0], parts[1])) {
                    removeGraphCleanupRetryMember(member);
                }
            } catch (Exception exception) {
                log.error("Graph cleanup retry failed, marker kept for the next tick, member:{}",
                        member, exception);
            }
        }
    }

    /** Test seam: resolves the knowledge-base GraphRag without a static context. */
    GraphRag knowledgeBaseGraphRag() {
        return GraphRagContext.get(KNOWLEDGE_BASE);
    }

    private boolean shouldActOnGraphCleanupMarker(String kbItemUuid, String member) {
        KnowledgeBaseItem item = ChainWrappers.lambdaQueryChain(itemMapper)
                .eq(KnowledgeBaseItem::getUuid, kbItemUuid)
                .one();
        if (item == null) {
            return true;
        }
        GraphicalStatusEnum status = item.getGraphicalStatus();
        if (GraphicalStatusEnum.FAIL == status) {
            return true;
        }
        if (GraphicalStatusEnum.DOING == status) {
            log.info("Graph cleanup retry deferred, item is being re-indexed, kbItemUuid:{}", kbItemUuid);
            return false;
        }
        removeGraphCleanupRetryMember(member);
        log.warn("Dropped stale graph cleanup retry marker, item is not in FAIL, kbItemUuid:{}, status:{}",
                kbItemUuid, status);
        return false;
    }
}
