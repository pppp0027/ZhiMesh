package com.pppp.zhimesh.common.indexing.service;

import com.pppp.zhimesh.common.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.common.knowledge.remote.KnowledgeServiceProperties;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseItemService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class IndexingRecoveryJobTest {

    @Test
    void delegatesLeaseAndLegacyRecoveriesOnScheduledTick() {
        KnowledgeBaseItemService itemService = mock(KnowledgeBaseItemService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        IndexingRecoveryJob job = new IndexingRecoveryJob(itemService, dispatcher);

        job.recoverAbandonedIndexing();

        verify(dispatcher).recoverExpiredLeases();
        verify(itemService).failTimedOutEmbeddingIndexing();
        verify(itemService).failTimedOutGraphIndexing();
        verify(itemService).failTimedOutFulltextIndexing();
        verify(itemService).retryPendingGraphCleanups();
    }

    @Test
    void cleanupRetryFailureDoesNotAffectTheStatusRecoveries() {
        KnowledgeBaseItemService itemService = mock(KnowledgeBaseItemService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        doThrow(new RuntimeException("redis down")).when(itemService).retryPendingGraphCleanups();
        IndexingRecoveryJob job = new IndexingRecoveryJob(itemService, dispatcher);

        assertDoesNotThrow(job::recoverAbandonedIndexing);

        verify(dispatcher).recoverExpiredLeases();
        verify(itemService).failTimedOutEmbeddingIndexing();
        verify(itemService).failTimedOutGraphIndexing();
        verify(itemService).failTimedOutFulltextIndexing();
    }

    @Test
    void startupListenerRecoversOnlyExpiredLeasesAndNeverClobbersLiveDoingRowsGlobally() {
        KnowledgeBaseItemService itemService = mock(KnowledgeBaseItemService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        IndexingRecoveryJob job = new IndexingRecoveryJob(itemService, dispatcher);

        job.recoverExpiredLeasesOnStartup();

        verify(dispatcher).recoverExpiredLeases();
        verify(itemService, never()).failGraphIndexingStartedBefore(any(LocalDateTime.class));
    }

    @Test
    void startupListenerFailureDoesNotBreakStartup() {
        KnowledgeBaseItemService itemService = mock(KnowledgeBaseItemService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        when(dispatcher.recoverExpiredLeases()).thenThrow(new RuntimeException("db down"));
        IndexingRecoveryJob job = new IndexingRecoveryJob(itemService, dispatcher);

        assertDoesNotThrow(job::recoverExpiredLeasesOnStartup);
    }

    @Test
    void swallowsRecoveryFailuresSoTheNextTickRetries() {
        KnowledgeBaseItemService itemService = mock(KnowledgeBaseItemService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        when(dispatcher.recoverExpiredLeases()).thenThrow(new RuntimeException("db down"));
        when(itemService.failTimedOutGraphIndexing()).thenThrow(new RuntimeException("db down"));
        IndexingRecoveryJob job = new IndexingRecoveryJob(itemService, dispatcher);

        assertDoesNotThrow(job::recoverAbandonedIndexing);

        verify(itemService).failTimedOutEmbeddingIndexing();
        verify(itemService).failTimedOutFulltextIndexing();
        verify(itemService).retryPendingGraphCleanups();
    }

    @Test
    void oneFailingRecoveryStillRunsTheRemainingKinds() {
        KnowledgeBaseItemService itemService = mock(KnowledgeBaseItemService.class);
        IndexingRecoveryJob job = new IndexingRecoveryJob(itemService);
        when(itemService.failTimedOutEmbeddingIndexing()).thenThrow(new RuntimeException("db down"));

        assertDoesNotThrow(job::recoverAbandonedIndexing);

        verify(itemService).failTimedOutGraphIndexing();
        verify(itemService).failTimedOutFulltextIndexing();
    }

    @Test
    void remoteIndexingModeTurnsScheduledAndStartupRecoveryIntoNoOps() {
        KnowledgeBaseItemService itemService = mock(KnowledgeBaseItemService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        KnowledgeServiceProperties knowledge = new KnowledgeServiceProperties();
        knowledge.setIndexingMode("remote");
        IndexingRecoveryJob job = new IndexingRecoveryJob(
                itemService, dispatcher, null, knowledge);

        job.recoverAbandonedIndexing();
        job.recoverExpiredLeasesOnStartup();

        verifyNoInteractions(itemService, dispatcher);
    }
}
