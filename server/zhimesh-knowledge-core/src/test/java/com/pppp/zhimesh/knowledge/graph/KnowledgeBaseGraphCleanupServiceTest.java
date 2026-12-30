package com.pppp.zhimesh.knowledge.graph;

import com.pppp.zhimesh.knowledge.indexing.persistent.GraphWriteLockCoordinator;
import com.pppp.zhimesh.knowledge.indexing.persistent.GraphWriteLockCoordinator.GraphWriteLease;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link KnowledgeBaseGraphCleanupService} (S6 L4):
 * verifies KB and item deletion graph cleanups acquire and release
 * {@link GraphWriteLockCoordinator} leases and never run unlocked when busy.
 */
class KnowledgeBaseGraphCleanupServiceTest {

    private GraphWriteLockCoordinator lockCoordinator;
    private GraphRag graphRag;
    private ZhiMeshProperties properties;
    private KnowledgeBaseGraphCleanupService service;

    @BeforeEach
    void setUp() {
        lockCoordinator = mock(GraphWriteLockCoordinator.class);
        graphRag = mock(GraphRag.class);
        properties = new ZhiMeshProperties();
        service = new KnowledgeBaseGraphCleanupService(lockCoordinator, properties) {
            @Override
            protected GraphRag knowledgeBaseGraphRag() {
                return graphRag;
            }
        };
    }

    @Test
    void kbDeletionAcquiresFullWipeLeaseBeforeCleanupAndReleasesAfter() {
        GraphWriteLease lease = new GraphWriteLease("kb-1", "tok-1",
                GraphWriteLockCoordinator.MODE_FULL_WIPE, "kb-delete", 1L);
        when(lockCoordinator.acquire(eq("kb-1"), anyString(),
                eq(GraphWriteLockCoordinator.MODE_FULL_WIPE), anyLong(), any(Duration.class)))
                .thenReturn(Optional.of(lease));

        assertThat(service.cleanupKnowledgeBaseForDeletion("kb-1")).isTrue();

        InOrder order = inOrder(lockCoordinator, graphRag);
        order.verify(lockCoordinator).acquire(eq("kb-1"), anyString(),
                eq(GraphWriteLockCoordinator.MODE_FULL_WIPE), anyLong(), any(Duration.class));
        order.verify(graphRag).cleanupKnowledgeBase("kb-1");
        order.verify(lockCoordinator).release(lease);
    }

    @Test
    void kbDeletionSkipsUnlockedCleanupWhenGraphLockIsBusy() {
        when(lockCoordinator.acquire(eq("kb-busy"), anyString(),
                eq(GraphWriteLockCoordinator.MODE_FULL_WIPE), anyLong(), any(Duration.class)))
                .thenReturn(Optional.empty());

        assertThat(service.cleanupKnowledgeBaseForDeletion("kb-busy")).isFalse();

        verifyNoInteractions(graphRag);
        verify(lockCoordinator, never()).release(any());
    }

    @Test
    void kbDeletionReleasesLeaseEvenWhenGraphStoreFails() {
        GraphWriteLease lease = new GraphWriteLease("kb-err", "tok-2",
                GraphWriteLockCoordinator.MODE_FULL_WIPE, "kb-delete", 2L);
        when(lockCoordinator.acquire(eq("kb-err"), anyString(),
                eq(GraphWriteLockCoordinator.MODE_FULL_WIPE), anyLong(), any(Duration.class)))
                .thenReturn(Optional.of(lease));
        doThrow(new IllegalStateException("graph store down")).when(graphRag).cleanupKnowledgeBase("kb-err");

        assertThat(service.cleanupKnowledgeBaseForDeletion("kb-err")).isFalse();

        verify(lockCoordinator).release(lease);
    }

    @Test
    void itemDeletionAcquiresDocBuildLeaseAndReturnsFalseWhenBusy() {
        GraphWriteLease lease = new GraphWriteLease("kb-1", "tok-3",
                GraphWriteLockCoordinator.MODE_DOC_BUILD, "item-delete", 3L);
        when(lockCoordinator.acquire(eq("kb-1"), anyString(),
                eq(GraphWriteLockCoordinator.MODE_DOC_BUILD), anyLong(), any(Duration.class)))
                .thenReturn(Optional.of(lease))
                .thenReturn(Optional.empty());

        assertThat(service.cleanupDocumentForDeletion("kb-1", "item-1")).isTrue();
        InOrder order = inOrder(lockCoordinator, graphRag);
        order.verify(lockCoordinator).acquire(eq("kb-1"), anyString(),
                eq(GraphWriteLockCoordinator.MODE_DOC_BUILD), anyLong(), any(Duration.class));
        order.verify(graphRag).cleanupDocument("kb-1", "item-1");
        order.verify(lockCoordinator).release(lease);

        assertThat(service.cleanupDocumentForDeletion("kb-1", "item-2")).isFalse();
        verify(graphRag, never()).cleanupDocument("kb-1", "item-2");
    }

    @Test
    void retryCleanupUsesNonBlockingTryAcquireAndReleasesLease() {
        GraphWriteLease lease = new GraphWriteLease("kb-1", "tok-4",
                GraphWriteLockCoordinator.MODE_DOC_BUILD, "cleanup-retry", 4L);
        when(lockCoordinator.tryAcquire(eq("kb-1"), anyString(),
                eq(GraphWriteLockCoordinator.MODE_DOC_BUILD), anyLong()))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(lease));

        assertThat(service.cleanupDocumentForRetry(graphRag, "kb-1", "item-1")).isFalse();
        verifyNoInteractions(graphRag);

        assertThat(service.cleanupDocumentForRetry(graphRag, "kb-1", "item-1")).isTrue();
        verify(graphRag).cleanupDocument("kb-1", "item-1");
        verify(lockCoordinator).release(lease);
    }

    @Test
    void absentGraphRagSkipsLockAcquisition() {
        KnowledgeBaseGraphCleanupService noGraphService =
                new KnowledgeBaseGraphCleanupService(lockCoordinator, properties) {
                    @Override
                    protected GraphRag knowledgeBaseGraphRag() {
                        return null;
                    }
                };

        assertThat(noGraphService.cleanupKnowledgeBaseForDeletion("kb-1")).isTrue();
        assertThat(noGraphService.cleanupDocumentForDeletion("kb-1", "item-1")).isTrue();
        verifyNoInteractions(lockCoordinator);
    }
}
