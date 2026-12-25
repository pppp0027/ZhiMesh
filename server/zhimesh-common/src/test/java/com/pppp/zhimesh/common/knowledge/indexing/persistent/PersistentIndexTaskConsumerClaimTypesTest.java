package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.knowledge.remote.KnowledgeServiceProperties;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.support.TaskExecutorAdapter;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PersistentIndexTaskConsumerClaimTypesTest {

    @Test
    void parseClaimTypesSupportsAliasesEmptyAndRejectsUnknownTokens() {
        assertThat(PersistentIndexTaskConsumer.parseClaimTypes(null))
                .containsExactlyInAnyOrder(IndexTaskType.FULLTEXT, IndexTaskType.EMBEDDING, IndexTaskType.GRAPH);
        assertThat(PersistentIndexTaskConsumer.parseClaimTypes(List.of())).isEmpty();
        assertThat(PersistentIndexTaskConsumer.parseClaimTypes(List.of(" ", ""))).isEmpty();
        assertThat(PersistentIndexTaskConsumer.parseClaimTypes(List.of("FULLTEXT")))
                .containsExactly(IndexTaskType.FULLTEXT);
        assertThat(PersistentIndexTaskConsumer.parseClaimTypes(List.of("bm25", "graphical")))
                .containsExactlyInAnyOrder(IndexTaskType.FULLTEXT, IndexTaskType.GRAPH);
        assertThatThrownBy(() -> PersistentIndexTaskConsumer.parseClaimTypes(List.of("UNKNOWN_TYPE")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void pollAndDrainRespectClaimTypesAndRecoveryReconcileToggles() {
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getIndexing().getPersistent().setConsumerEnabled(true);
        properties.getIndexing().getPersistent().setClaimTypes(List.of("FULLTEXT"));
        properties.getIndexing().getPersistent().setRecoveryEnabled(false);
        properties.getIndexing().getPersistent().setReconcileEnabled(false);
        TaskExecutor sync = new SyncTaskExecutor();
        PersistentIndexTaskConsumer consumer = new PersistentIndexTaskConsumer(
                dispatcher, new TaskExecutorAdapter(sync), properties);

        when(dispatcher.claimAndExecuteNextTask(anyString(), eq(Set.of(IndexTaskType.FULLTEXT))))
                .thenReturn(true, false);

        consumer.poll();

        verify(dispatcher, never()).recoverExpiredLeases();
        verify(dispatcher, never()).reconcileOpenBatches();
        verify(dispatcher, never()).cleanupOrphanedBuildingArtifacts(50);
        verify(dispatcher, never()).claimAndExecuteNextTask(anyString());
        verify(dispatcher, org.mockito.Mockito.times(2))
                .claimAndExecuteNextTask(eq(consumer.workerId()), eq(Set.of(IndexTaskType.FULLTEXT)));
    }

    @Test
    void remoteIndexingModeDisablesCoreConsumerEvenWhenLocalConsumerFlagIsEnabled() {
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getIndexing().getPersistent().setConsumerEnabled(true);
        properties.getIndexing().getPersistent().setRecoveryEnabled(true);
        properties.getIndexing().getPersistent().setReconcileEnabled(true);
        properties.getIndexing().getPersistent().setClaimTypes(List.of("FULLTEXT"));
        KnowledgeServiceProperties knowledge = new KnowledgeServiceProperties();
        knowledge.setIndexingMode("remote");
        PersistentIndexTaskConsumer consumer = new PersistentIndexTaskConsumer(
                dispatcher, new TaskExecutorAdapter(new SyncTaskExecutor()), properties, knowledge);

        consumer.poll();
        consumer.nudge();

        assertThat(consumer.drainAvailable()).isZero();
        org.mockito.Mockito.verifyNoInteractions(dispatcher);
    }

    @Test
    void pollCallsOrphanCleanupWhenReconcileEnabledAndSmartLifecycleStopsFirst() {
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getIndexing().getPersistent().setConsumerEnabled(true);
        properties.getIndexing().getPersistent().setClaimTypes(List.of("FULLTEXT", "EMBEDDING"));
        properties.getIndexing().getPersistent().setRecoveryEnabled(true);
        properties.getIndexing().getPersistent().setReconcileEnabled(true);
        properties.getIndexing().getPersistent().setShutdownDrainTimeoutMs(100L);
        PersistentIndexTaskConsumer consumer = new PersistentIndexTaskConsumer(
                dispatcher, new TaskExecutorAdapter(new SyncTaskExecutor()), properties);

        assertThat(consumer.getPhase()).isEqualTo(Integer.MAX_VALUE - 100);
        assertThat(consumer.isAutoStartup()).isTrue();
        consumer.start();
        assertThat(consumer.isRunning()).isTrue();

        consumer.poll();
        verify(dispatcher).recoverExpiredLeases();
        verify(dispatcher).reconcileOpenBatches();
        verify(dispatcher).cleanupOrphanedBuildingArtifacts(50);

        consumer.stop();
        assertThat(consumer.isRunning()).isFalse();
        assertThat(consumer.drainAvailable()).isZero();
    }

    @Test
    void emptyClaimTypesAndShutdownStopClaimingImmediately() {
        PersistentIndexTaskDispatcher dispatcher = mock(PersistentIndexTaskDispatcher.class);
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getIndexing().getPersistent().setConsumerEnabled(true);
        properties.getIndexing().getPersistent().setClaimTypes(List.of());
        PersistentIndexTaskConsumer consumer = new PersistentIndexTaskConsumer(
                dispatcher, new TaskExecutorAdapter(new SyncTaskExecutor()), properties);

        assertThat(consumer.drainAvailable()).isZero();
        consumer.nudge();
        verify(dispatcher, never()).claimAndExecuteNextTask(anyString(), any());

        properties.getIndexing().getPersistent().setClaimTypes(List.of("FULLTEXT"));
        consumer.beginShutdown();
        consumer.poll();
        consumer.nudge();
        assertThat(consumer.drainAvailable()).isZero();
        verify(dispatcher, never()).recoverExpiredLeases();
        verify(dispatcher, never()).reconcileOpenBatches();
        verify(dispatcher, never()).claimAndExecuteNextTask(anyString(), any());
    }
}
