package com.pppp.zhimesh.knowledge.kb;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.enums.KbAccessType;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.document.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.knowledge.graph.KnowledgeBaseGraphCleanupService;
import com.pppp.zhimesh.knowledge.indexing.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25IndexService;
import com.pppp.zhimesh.knowledge.routeprofile.KnowledgeRouteProfileCoordinator;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.mapper.TeamMapper;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.platform.service.MybatisTableInfoTestSupport;
import com.pppp.zhimesh.platform.service.SpringMessageSourceStub;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 删库物理清理守卫：删行成功后条目/向量/BM25/canonical chunk/图谱五类清理全部触发，
 * 单项失败不影响其余清理与返回值，系统库仍被拒绝。
 */
class KnowledgeBaseServicePhysicalCleanupTest {

    private KnowledgeBaseLifecycleService lifecycleService;
    private KnowledgeBaseMapper knowledgeBaseMapper;
    private KnowledgeBaseAccessService accessService;
    private KnowledgeBaseItemService knowledgeBaseItemService;
    private IKnowledgeEmbeddingService embeddingService;
    private Bm25IndexService bm25IndexService;
    private CanonicalChunkIndexService canonicalChunkIndexService;
    private KnowledgeRouteProfileCoordinator routeProfileCoordinator;
    private KnowledgeBaseGraphCleanupService graphCleanupService;
    private SpringMessageSourceStub messageSourceStub;

    private KnowledgeBase kb;

    @BeforeAll
    static void initializeLambdaColumnCache() {
        MybatisTableInfoTestSupport.init(KnowledgeBase.class, KnowledgeBaseItem.class);
    }

    @BeforeEach
    void setUp() {
        knowledgeBaseMapper = mock(KnowledgeBaseMapper.class);
        accessService = mock(KnowledgeBaseAccessService.class);
        knowledgeBaseItemService = mock(KnowledgeBaseItemService.class);
        embeddingService = mock(IKnowledgeEmbeddingService.class);
        bm25IndexService = mock(Bm25IndexService.class);
        canonicalChunkIndexService = mock(CanonicalChunkIndexService.class);
        routeProfileCoordinator = mock(KnowledgeRouteProfileCoordinator.class);
        graphCleanupService = mock(KnowledgeBaseGraphCleanupService.class);

        KnowledgeBaseAuthorizationService authorizationService =
                new KnowledgeBaseAuthorizationService(knowledgeBaseMapper, accessService);
        KnowledgeBaseCleanupService cleanupService = new KnowledgeBaseCleanupService(
                knowledgeBaseItemService, embeddingService, bm25IndexService,
                canonicalChunkIndexService, routeProfileCoordinator, graphCleanupService, null);
        lifecycleService = new KnowledgeBaseLifecycleService(
                knowledgeBaseMapper, mock(TeamMapper.class), mock(AiModelService.class),
                accessService, authorizationService, cleanupService, null);

        User admin = new User();
        admin.setId(9L);
        admin.setUuid("admin-uuid");
        admin.setName("admin");
        admin.setIsAdmin(true);
        admin.setLocale("zh-CN");
        ThreadContext.setCurrentUser(admin);
        messageSourceStub = SpringMessageSourceStub.install();

        kb = new KnowledgeBase();
        kb.setId(100L);
        kb.setUuid("kb-uuid");
        kb.setOwnerType("PERSONAL");
        kb.setOwnerId(9L);
        kb.setIsSystem(false);
        when(knowledgeBaseMapper.selectOne(any())).thenReturn(kb);
        when(knowledgeBaseMapper.delete(any())).thenReturn(1);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unload();
        messageSourceStub.close();
    }

    @Test
    void deleteRunsEveryPhysicalCleanupAfterRowDeletion() {
        assertTrue(lifecycleService.softDelete("kb-uuid"));

        verify(knowledgeBaseMapper).delete(any());
        verify(routeProfileCoordinator).knowledgeBaseDeleted("kb-uuid", 0L);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<KnowledgeBaseItem>> itemWrapperCaptor =
                ArgumentCaptor.forClass(Wrapper.class);
        verify(knowledgeBaseItemService).remove(itemWrapperCaptor.capture());
        assertTrue(itemWrapperCaptor.getValue().getSqlSegment().contains("kb_uuid"));

        InOrder order = inOrder(knowledgeBaseItemService, embeddingService,
                bm25IndexService, canonicalChunkIndexService, graphCleanupService);
        order.verify(knowledgeBaseItemService).remove(any());
        order.verify(embeddingService).deleteByKbUuid("kb-uuid");
        order.verify(bm25IndexService).deleteByKbUuid("kb-uuid");
        order.verify(canonicalChunkIndexService).deleteByKbUuid("kb-uuid");
        order.verify(graphCleanupService).cleanupKnowledgeBaseForDeletion("kb-uuid");
    }

    @Test
    void failingCleanupStepsAreIndependentAndDeletionStillSucceeds() {
        doThrow(new IllegalStateException("item store down"))
                .when(knowledgeBaseItemService).remove(any());
        doThrow(new IllegalStateException("vector store down"))
                .when(embeddingService).deleteByKbUuid("kb-uuid");

        assertTrue(lifecycleService.softDelete("kb-uuid"));

        verify(knowledgeBaseItemService).remove(any());
        verify(embeddingService).deleteByKbUuid("kb-uuid");
        verify(bm25IndexService).deleteByKbUuid("kb-uuid");
        verify(canonicalChunkIndexService).deleteByKbUuid("kb-uuid");
        verify(graphCleanupService).cleanupKnowledgeBaseForDeletion("kb-uuid");
    }

    @Test
    void systemKnowledgeBaseIsRejectedBeforeAnyCleanup() {
        kb.setIsSystem(true);

        BaseException e = assertThrows(BaseException.class, () -> lifecycleService.softDelete("kb-uuid"));
        assertEquals(A_PARAMS_ERROR.getCode(), e.getCode());

        verify(knowledgeBaseMapper, never()).delete(any());
        verify(knowledgeBaseItemService, never()).remove(any());
        verify(embeddingService, never()).deleteByKbUuid(any());
        verify(bm25IndexService, never()).deleteByKbUuid(any());
        verify(canonicalChunkIndexService, never()).deleteByKbUuid(any());
        verify(graphCleanupService, never()).cleanupKnowledgeBaseForDeletion(any());
    }

    @Test
    void userWorkspaceDeletionRunsTheSameCleanups() {
        User owner = new User();
        owner.setId(1L);
        owner.setUuid("owner-uuid");
        owner.setName("owner");
        owner.setLocale("zh-CN");
        ThreadContext.setCurrentUser(owner);
        when(accessService.canWrite(owner, kb)).thenReturn(true);
        when(accessService.resolve(owner, kb)).thenReturn(KbAccessType.MANAGE);

        assertTrue(lifecycleService.softDeleteForUserWorkspace("kb-uuid"));

        verify(knowledgeBaseItemService).remove(any());
        verify(embeddingService).deleteByKbUuid("kb-uuid");
        verify(bm25IndexService).deleteByKbUuid("kb-uuid");
        verify(canonicalChunkIndexService).deleteByKbUuid("kb-uuid");
        verify(graphCleanupService).cleanupKnowledgeBaseForDeletion("kb-uuid");
    }
}
