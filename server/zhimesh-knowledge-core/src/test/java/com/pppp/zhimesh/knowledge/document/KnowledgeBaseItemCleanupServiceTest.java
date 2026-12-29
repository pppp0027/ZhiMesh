package com.pppp.zhimesh.knowledge.document;

import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.enums.GraphicalStatusEnum;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.knowledge.graph.GraphRag;
import com.pppp.zhimesh.knowledge.graph.GraphStore;
import com.pppp.zhimesh.knowledge.graph.KnowledgeBaseGraphCleanupService;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.knowledge.indexing.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25IndexService;
import com.pppp.zhimesh.platform.service.MybatisTableInfoTestSupport;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_GRAPH_CLEANUP_RETRY_SIGNAL;
import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_STATISTIC_RECALCULATE_SIGNAL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link KnowledgeBaseItemCleanupService} (S6 L4):
 * verifies soft-delete invokes cross-process locked graph cleanup and queues a
 * deferred retry marker when the lock is busy or cleanup fails.
 */
class KnowledgeBaseItemCleanupServiceTest {

    private KnowledgeBaseItemMapper itemMapper;
    private KnowledgeBaseItemService itemService;
    private Bm25IndexService bm25IndexService;
    private CanonicalChunkIndexService canonicalChunkIndexService;
    private IKnowledgeEmbeddingService embeddingService;
    private KnowledgeBaseGraphCleanupService graphCleanupService;
    private PersistentIndexTaskDispatcher taskDispatcher;
    private StringRedisTemplate stringRedisTemplate;
    private SetOperations<String, String> setOps;
    private KnowledgeBaseItemCleanupService cleanupService;

    @BeforeAll
    static void initTableInfo() {
        MybatisTableInfoTestSupport.init(KnowledgeBaseItem.class);
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        itemMapper = mock(KnowledgeBaseItemMapper.class);
        itemService = mock(KnowledgeBaseItemService.class);
        bm25IndexService = mock(Bm25IndexService.class);
        canonicalChunkIndexService = mock(CanonicalChunkIndexService.class);
        embeddingService = mock(IKnowledgeEmbeddingService.class);
        graphCleanupService = mock(KnowledgeBaseGraphCleanupService.class);
        taskDispatcher = mock(PersistentIndexTaskDispatcher.class);
        stringRedisTemplate = mock(StringRedisTemplate.class);
        setOps = mock(SetOperations.class);
        when(stringRedisTemplate.opsForSet()).thenReturn(setOps);
        cleanupService = new KnowledgeBaseItemCleanupService(
                itemMapper, itemService, bm25IndexService, canonicalChunkIndexService,
                embeddingService, graphCleanupService, stringRedisTemplate, taskDispatcher);
    }

    @Test
    void softDeleteInvokesLockedGraphCleanupAndQueuesRetryWhenLockBusy() {
        KnowledgeBaseItem item = new KnowledgeBaseItem();
        item.setUuid("item-1");
        item.setKbUuid("kb-1");
        item.setGraphicalStatus(GraphicalStatusEnum.DONE);
        when(itemMapper.getByUuid("item-1")).thenReturn(item);
        when(itemMapper.delete(any())).thenReturn(1);
        when(graphCleanupService.cleanupDocumentForDeletion("kb-1", "item-1")).thenReturn(false);

        assertThat(cleanupService.softDelete("item-1")).isTrue();

        verify(itemService).checkWritePrivilege("item-1");
        verify(taskDispatcher).cancelActiveTasksForItem("item-1", "Item deleted");
        verify(bm25IndexService).deleteByItemUuid("item-1");
        verify(canonicalChunkIndexService).deleteByItemUuid("item-1");
        verify(embeddingService).deleteByItemUuid("item-1");
        verify(graphCleanupService).cleanupDocumentForDeletion("kb-1", "item-1");
        verify(setOps).add(KB_GRAPH_CLEANUP_RETRY_SIGNAL, "kb-1:item-1");
        verify(setOps).add(KB_STATISTIC_RECALCULATE_SIGNAL, "kb-1");
    }

    @Test
    void softDeleteDoesNotQueueRetryWhenLockedGraphCleanupSucceeds() {
        KnowledgeBaseItem item = new KnowledgeBaseItem();
        item.setUuid("item-2");
        item.setKbUuid("kb-1");
        item.setGraphicalStatus(GraphicalStatusEnum.DONE);
        when(itemMapper.getByUuid("item-2")).thenReturn(item);
        when(itemMapper.delete(any())).thenReturn(1);
        when(graphCleanupService.cleanupDocumentForDeletion("kb-1", "item-2")).thenReturn(true);

        assertThat(cleanupService.softDelete("item-2")).isTrue();

        verify(graphCleanupService).cleanupDocumentForDeletion("kb-1", "item-2");
        verify(setOps, never()).add(KB_GRAPH_CLEANUP_RETRY_SIGNAL, "kb-1:item-2");
    }

    @Test
    void softDeleteSkipsGraphCleanupWhenItemWasNeverGraphed() {
        KnowledgeBaseItem item = new KnowledgeBaseItem();
        item.setUuid("item-3");
        item.setKbUuid("kb-1");
        item.setGraphicalStatus(GraphicalStatusEnum.NONE);
        when(itemMapper.getByUuid("item-3")).thenReturn(item);
        when(itemMapper.delete(any())).thenReturn(1);

        assertThat(cleanupService.softDelete("item-3")).isTrue();

        verifyNoInteractions(graphCleanupService);
    }

    @Test
    void retryKeepsMarkerWhenGraphWriteLockIsHeldByActiveWorker() {
        GraphRag rag = new GraphRag("test", mock(GraphStore.class));
        KnowledgeBaseItemCleanupService serviceWithRag = new KnowledgeBaseItemCleanupService(
                itemMapper, itemService, bm25IndexService, canonicalChunkIndexService,
                embeddingService, graphCleanupService, stringRedisTemplate, taskDispatcher) {
            @Override
            GraphRag knowledgeBaseGraphRag() {
                return rag;
            }
        };
        when(setOps.members(KB_GRAPH_CLEANUP_RETRY_SIGNAL)).thenReturn(Set.of("kb-1:item-1"));
        when(itemMapper.selectOne(any())).thenReturn(null);
        when(graphCleanupService.cleanupDocumentForRetry(rag, "kb-1", "item-1")).thenReturn(false);

        serviceWithRag.retryPendingGraphCleanups();

        verify(graphCleanupService).cleanupDocumentForRetry(rag, "kb-1", "item-1");
        verify(setOps, never()).remove(anyString(), any());
    }
}
