package com.pppp.zhimesh.knowledge.indexing.service;

import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.platform.config.KnowledgeServiceProperties;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemCleanupService;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemRecoveryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 索引故障恢复调度器：
 * <ul>
 *   <li>持久化任务（S3）：基于 PostgreSQL 租约截止时间（{@code lease_expires_at <= CURRENT_TIMESTAMP}）
 *       回收失联执行者的过期任务，不会误杀仍在续租的同集群实例任务；</li>
 *   <li>旧版无租约任务（待 S3-03 迁完向量与图谱后下线）：仅按长超时窗口收敛遗留 DOING 状态并重试
 *       未完成的图谱清理，不再在进程启动时按全局时间盲目将 DOING 置为 FAIL。</li>
 * </ul>
 */
@Slf4j
@Component
public class IndexingRecoveryJob {

    private final KnowledgeBaseItemRecoveryService itemRecoveryService;
    private final KnowledgeBaseItemCleanupService itemCleanupService;
    private final PersistentIndexTaskDispatcher persistentIndexTaskDispatcher;
    private final ZhiMeshProperties properties;
    private final KnowledgeServiceProperties knowledgeProperties;

    public IndexingRecoveryJob(KnowledgeBaseItemRecoveryService itemRecoveryService,
                               KnowledgeBaseItemCleanupService itemCleanupService) {
        this(itemRecoveryService, itemCleanupService, null, null, null);
    }

    public IndexingRecoveryJob(KnowledgeBaseItemRecoveryService itemRecoveryService,
                               KnowledgeBaseItemCleanupService itemCleanupService,
                               PersistentIndexTaskDispatcher persistentIndexTaskDispatcher) {
        this(itemRecoveryService, itemCleanupService, persistentIndexTaskDispatcher, null, null);
    }

    public IndexingRecoveryJob(KnowledgeBaseItemRecoveryService itemRecoveryService,
                               KnowledgeBaseItemCleanupService itemCleanupService,
                               PersistentIndexTaskDispatcher persistentIndexTaskDispatcher,
                               ZhiMeshProperties properties) {
        this(itemRecoveryService, itemCleanupService, persistentIndexTaskDispatcher, properties, null);
    }

    @Autowired
    public IndexingRecoveryJob(KnowledgeBaseItemRecoveryService itemRecoveryService,
                               KnowledgeBaseItemCleanupService itemCleanupService,
                               PersistentIndexTaskDispatcher persistentIndexTaskDispatcher,
                               ZhiMeshProperties properties,
                               KnowledgeServiceProperties knowledgeProperties) {
        this.itemRecoveryService = itemRecoveryService;
        this.itemCleanupService = itemCleanupService;
        this.persistentIndexTaskDispatcher = persistentIndexTaskDispatcher;
        this.properties = properties;
        this.knowledgeProperties = knowledgeProperties;
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void recoverAbandonedIndexing() {
        if (isRemoteIndexing()) {
            return;
        }
        // Each recovery runs in its own try/catch: a database outage while
        // failing one index kind must not skip the remaining branches, and must
        // never take down the scheduler — the next tick retries.
        boolean recoveryEnabled = properties == null || properties.getIndexing().getPersistent().isRecoveryEnabled();
        boolean reconcileEnabled = properties == null || properties.getIndexing().getPersistent().isReconcileEnabled();
        boolean legacyEnabled = properties == null || properties.getIndexing().getPersistent().isLegacyRecoveryEnabled();
        if (persistentIndexTaskDispatcher != null && (recoveryEnabled || reconcileEnabled)) {
            try {
                if (recoveryEnabled) {
                    int recovered = persistentIndexTaskDispatcher.recoverExpiredLeases();
                    if (recovered > 0) {
                        log.warn("Recovered {} persistent indexing task(s) with expired leases", recovered);
                    }
                }
                if (reconcileEnabled) {
                    int closedBatches = persistentIndexTaskDispatcher.reconcileOpenBatches();
                    if (closedBatches > 0) {
                        log.info("Reconciled {} open persistent indexing batch(es)", closedBatches);
                    }
                    int cleanedArtifacts = persistentIndexTaskDispatcher.cleanupOrphanedBuildingArtifacts(50);
                    if (cleanedArtifacts > 0) {
                        log.warn("Cleaned {} orphaned temporary index build(s)", cleanedArtifacts);
                    }
                    persistentIndexTaskDispatcher.reconcileOwnerIndexingRedisCounters();
                }
            } catch (Exception exception) {
                log.error("Persistent indexing lease recovery failed", exception);
            }
        }
        if (!legacyEnabled) {
            return;
        }
        try {
            itemRecoveryService.failTimedOutEmbeddingIndexing();
        } catch (Exception exception) {
            log.error("Embedding indexing recovery failed", exception);
        }
        try {
            itemRecoveryService.failTimedOutGraphIndexing();
        } catch (Exception exception) {
            log.error("Graph indexing recovery failed", exception);
        }
        try {
            itemRecoveryService.failTimedOutFulltextIndexing();
        } catch (Exception exception) {
            log.error("Fulltext indexing recovery failed", exception);
        }
        try {
            itemCleanupService.retryPendingGraphCleanups();
        } catch (Exception exception) {
            log.error("Pending graph cleanup retry failed", exception);
        }
    }

    /**
     * S3-02 startup recovery: only reclaims persistent tasks whose database
     * lease has already expired. Never flips in-flight DOING rows globally by
     * wall-clock time, so rolling restarts or peer instances cannot clobber
     * active work owned by another live process.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverExpiredLeasesOnStartup() {
        if (persistentIndexTaskDispatcher == null || isRemoteIndexing()) {
            return;
        }
        boolean recoveryEnabled = properties == null || properties.getIndexing().getPersistent().isRecoveryEnabled();
        boolean reconcileEnabled = properties == null || properties.getIndexing().getPersistent().isReconcileEnabled();
        if (!recoveryEnabled && !reconcileEnabled) {
            return;
        }
        try {
            if (recoveryEnabled) {
                int recovered = persistentIndexTaskDispatcher.recoverExpiredLeases();
                if (recovered > 0) {
                    log.warn("Recovered {} expired-lease persistent indexing task(s) on startup", recovered);
                }
            }
            if (reconcileEnabled) {
                persistentIndexTaskDispatcher.reconcileOpenBatches();
                persistentIndexTaskDispatcher.cleanupOrphanedBuildingArtifacts(50);
                persistentIndexTaskDispatcher.reconcileOwnerIndexingRedisCounters();
            }
        } catch (Exception exception) {
            log.error("Startup expired-lease indexing recovery failed", exception);
        }
    }

    private boolean isRemoteIndexing() {
        return knowledgeProperties != null && knowledgeProperties.isRemoteIndexing();
    }
}
