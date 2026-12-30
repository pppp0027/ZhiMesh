package com.pppp.zhimesh.knowledge.indexing.service;

import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemCleanupService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemRecoveryService;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.platform.config.KnowledgeServiceProperties;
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
        KnowledgeBaseItemRecoveryService legacyIndexing = mock(KnowledgeBaseItemRecoveryService.class);
        KnowledgeBaseItemCleanupService itemCleanup = mock(KnowledgeBaseItemCleanupService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        IndexingRecoveryJob job = new IndexingRecoveryJob(legacyIndexing, itemCleanup, dispatcher);

        job.recoverAbandonedIndexing();

        verify(dispatcher).recoverExpiredLeases();
        verify(legacyIndexing).failTimedOutEmbeddingIndexing();
        verify(legacyIndexing).failTimedOutGraphIndexing();
        verify(legacyIndexing).failTimedOutFulltextIndexing();
        verify(itemCleanup).retryPendingGraphCleanups();
    }

    @Test
    void cleanupRetryFailureDoesNotAffectTheStatusRecoveries() {
        KnowledgeBaseItemRecoveryService legacyIndexing = mock(KnowledgeBaseItemRecoveryService.class);
        KnowledgeBaseItemCleanupService itemCleanup = mock(KnowledgeBaseItemCleanupService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        doThrow(new RuntimeException("redis down")).when(itemCleanup).retryPendingGraphCleanups();
        IndexingRecoveryJob job = new IndexingRecoveryJob(legacyIndexing, itemCleanup, dispatcher);

        assertDoesNotThrow(job::recoverAbandonedIndexing);

        verify(dispatcher).recoverExpiredLeases();
        verify(legacyIndexing).failTimedOutEmbeddingIndexing();
        verify(legacyIndexing).failTimedOutGraphIndexing();
        verify(legacyIndexing).failTimedOutFulltextIndexing();
    }

    @Test
    void startupListenerRecoversOnlyExpiredLeasesAndNeverClobbersLiveDoingRowsGlobally() {
        KnowledgeBaseItemRecoveryService legacyIndexing = mock(KnowledgeBaseItemRecoveryService.class);
        KnowledgeBaseItemCleanupService itemCleanup = mock(KnowledgeBaseItemCleanupService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        IndexingRecoveryJob job = new IndexingRecoveryJob(legacyIndexing, itemCleanup, dispatcher);

        job.recoverExpiredLeasesOnStartup();

        verify(dispatcher).recoverExpiredLeases();
        verify(legacyIndexing, never()).failGraphIndexingStartedBefore(any(LocalDateTime.class));
    }

    @Test
    void startupListenerFailureDoesNotBreakStartup() {
        KnowledgeBaseItemRecoveryService legacyIndexing = mock(KnowledgeBaseItemRecoveryService.class);
        KnowledgeBaseItemCleanupService itemCleanup = mock(KnowledgeBaseItemCleanupService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        when(dispatcher.recoverExpiredLeases()).thenThrow(new RuntimeException("db down"));
        IndexingRecoveryJob job = new IndexingRecoveryJob(legacyIndexing, itemCleanup, dispatcher);

        assertDoesNotThrow(job::recoverExpiredLeasesOnStartup);
    }

    @Test
    void swallowsRecoveryFailuresSoTheNextTickRetries() {
        KnowledgeBaseItemRecoveryService legacyIndexing = mock(KnowledgeBaseItemRecoveryService.class);
        KnowledgeBaseItemCleanupService itemCleanup = mock(KnowledgeBaseItemCleanupService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        when(dispatcher.recoverExpiredLeases()).thenThrow(new RuntimeException("db down"));
        when(legacyIndexing.failTimedOutGraphIndexing()).thenThrow(new RuntimeException("db down"));
        IndexingRecoveryJob job = new IndexingRecoveryJob(legacyIndexing, itemCleanup, dispatcher);

        assertDoesNotThrow(job::recoverAbandonedIndexing);

        verify(legacyIndexing).failTimedOutEmbeddingIndexing();
        verify(legacyIndexing).failTimedOutFulltextIndexing();
        verify(itemCleanup).retryPendingGraphCleanups();
    }

    @Test
    void oneFailingRecoveryStillRunsTheRemainingKinds() {
        KnowledgeBaseItemRecoveryService legacyIndexing = mock(KnowledgeBaseItemRecoveryService.class);
        KnowledgeBaseItemCleanupService itemCleanup = mock(KnowledgeBaseItemCleanupService.class);
        IndexingRecoveryJob job = new IndexingRecoveryJob(legacyIndexing, itemCleanup);
        when(legacyIndexing.failTimedOutEmbeddingIndexing()).thenThrow(new RuntimeException("db down"));

        assertDoesNotThrow(job::recoverAbandonedIndexing);

        verify(legacyIndexing).failTimedOutGraphIndexing();
        verify(legacyIndexing).failTimedOutFulltextIndexing();
    }

    @Test
    void remoteIndexingModeTurnsScheduledAndStartupRecoveryIntoNoOps() {
        KnowledgeBaseItemRecoveryService legacyIndexing = mock(KnowledgeBaseItemRecoveryService.class);
        KnowledgeBaseItemCleanupService itemCleanup = mock(KnowledgeBaseItemCleanupService.class);
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        KnowledgeServiceProperties knowledge = new KnowledgeServiceProperties();
        knowledge.setIndexingMode("remote");
        IndexingRecoveryJob job = new IndexingRecoveryJob(
                legacyIndexing, itemCleanup, dispatcher, null, knowledge);

        job.recoverAbandonedIndexing();
        job.recoverExpiredLeasesOnStartup();

        verifyNoInteractions(legacyIndexing, itemCleanup, dispatcher);
    }
}
