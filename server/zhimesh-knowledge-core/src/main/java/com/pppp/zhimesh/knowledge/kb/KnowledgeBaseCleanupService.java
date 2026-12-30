package com.pppp.zhimesh.knowledge.kb;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.knowledge.graph.KnowledgeBaseGraphCleanupService;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.knowledge.indexing.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25IndexService;
import com.pppp.zhimesh.knowledge.routeprofile.KnowledgeRouteProfileCoordinator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

/**
 * Best-effort cascading cleanup of every derived store owned by a deleted
 * knowledge base (active persistent tasks, route profiles, items, embeddings,
 * BM25 lexical index, canonical chunks, and lock-serialized graph cleanup).
 */
@Slf4j
@Service
public class KnowledgeBaseCleanupService {

    private final KnowledgeBaseItemService knowledgeBaseItemService;
    private final IKnowledgeEmbeddingService embeddingService;
    private final Bm25IndexService bm25IndexService;
    private final CanonicalChunkIndexService canonicalChunkIndexService;
    private final KnowledgeRouteProfileCoordinator routeProfileCoordinator;
    private final KnowledgeBaseGraphCleanupService graphCleanupService;
    @Nullable
    private final PersistentIndexTaskDispatcher persistentIndexTaskDispatcher;

    @Autowired
    public KnowledgeBaseCleanupService(
            KnowledgeBaseItemService knowledgeBaseItemService,
            IKnowledgeEmbeddingService embeddingService,
            Bm25IndexService bm25IndexService,
            CanonicalChunkIndexService canonicalChunkIndexService,
            KnowledgeRouteProfileCoordinator routeProfileCoordinator,
            KnowledgeBaseGraphCleanupService graphCleanupService,
            @Lazy @Autowired(required = false) @Nullable PersistentIndexTaskDispatcher persistentIndexTaskDispatcher) {
        this.knowledgeBaseItemService = knowledgeBaseItemService;
        this.embeddingService = embeddingService;
        this.bm25IndexService = bm25IndexService;
        this.canonicalChunkIndexService = canonicalChunkIndexService;
        this.routeProfileCoordinator = routeProfileCoordinator;
        this.graphCleanupService = graphCleanupService;
        this.persistentIndexTaskDispatcher = persistentIndexTaskDispatcher;
    }

    /**
     * Cleans every derived store of a knowledge base whose row has already been
     * deleted. Each step is isolated in its own try/catch so a failure in one
     * store never aborts the remaining cleanups.
     *
     * <p>Physical files ({@code adi_file} rows plus local/OSS objects) are
     * deliberately NOT removed here because files are deduplicated across
     * knowledge bases by sha256.
     */
    public void cleanupDeletedKnowledgeBase(KnowledgeBase knowledgeBase) {
        String uuid = knowledgeBase.getUuid();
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
        cleanupKnowledgeBaseItems(uuid);
        cleanupKnowledgeBaseEmbeddings(uuid);
        cleanupKnowledgeBaseBm25Index(uuid);
        cleanupKnowledgeBaseCanonicalChunks(uuid);
        graphCleanupService.cleanupKnowledgeBaseForDeletion(uuid);
    }

    private void cleanupKnowledgeBaseItems(String kbUuid) {
        try {
            knowledgeBaseItemService.remove(new LambdaQueryWrapper<KnowledgeBaseItem>()
                    .eq(KnowledgeBaseItem::getKbUuid, kbUuid));
        } catch (Exception exception) {
            log.error("Unable to delete items of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }

    private void cleanupKnowledgeBaseEmbeddings(String kbUuid) {
        try {
            embeddingService.deleteByKbUuid(kbUuid);
        } catch (Exception exception) {
            log.error("Unable to delete embeddings of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }

    private void cleanupKnowledgeBaseBm25Index(String kbUuid) {
        try {
            bm25IndexService.deleteByKbUuid(kbUuid);
        } catch (Exception exception) {
            log.error("Unable to delete BM25 index of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }

    private void cleanupKnowledgeBaseCanonicalChunks(String kbUuid) {
        try {
            canonicalChunkIndexService.deleteByKbUuid(kbUuid);
        } catch (Exception exception) {
            log.error("Unable to delete canonical chunks of deleted knowledge base, kbUuid:{}", kbUuid, exception);
        }
    }
}
