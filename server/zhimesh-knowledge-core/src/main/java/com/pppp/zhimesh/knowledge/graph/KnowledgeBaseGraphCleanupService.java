package com.pppp.zhimesh.knowledge.graph;

import com.pppp.zhimesh.knowledge.indexing.persistent.GraphWriteLockCoordinator;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Optional;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE;

/**
 * Serializes destructive graph cleanup (knowledge-base deletion, item deletion,
 * and failed-build cleanup retries) through {@link GraphWriteLockCoordinator}
 * so multi-process graph mutations never race active indexing workers (S6 L4).
 */
@Slf4j
@Service
public class KnowledgeBaseGraphCleanupService {

    private static final long DEFAULT_LEASE_SECONDS = 180L;
    private static final long DEFAULT_WAIT_SECONDS = 10L;

    @Nullable
    private final GraphWriteLockCoordinator graphWriteLockCoordinator;
    @Nullable
    private final ZhiMeshProperties adiProperties;

    @Autowired
    public KnowledgeBaseGraphCleanupService(
            @Autowired(required = false) @Nullable GraphWriteLockCoordinator graphWriteLockCoordinator,
            @Autowired(required = false) @Nullable ZhiMeshProperties adiProperties) {
        this.graphWriteLockCoordinator = graphWriteLockCoordinator;
        this.adiProperties = adiProperties;
    }

    /**
     * Best-effort full-KB graph cleanup for a deleted knowledge base, guarded by
     * a cross-process {@code FULL_WIPE} lease so it never races an active graph
     * build in another process. Never throws to callers.
     *
     * @return {@code true} if no graph store is configured or the cleanup ran
     * successfully; {@code false} if lock acquisition timed out or cleanup failed
     */
    public boolean cleanupKnowledgeBaseForDeletion(String kbUuid) {
        GraphRag graphRag = knowledgeBaseGraphRag();
        if (graphRag == null) {
            return true;
        }
        GraphWriteLockCoordinator.GraphWriteLease lease = null;
        try {
            if (graphWriteLockCoordinator != null) {
                Optional<GraphWriteLockCoordinator.GraphWriteLease> acquired = graphWriteLockCoordinator.acquire(
                        kbUuid,
                        "kb-delete-" + ProcessHandle.current().pid(),
                        GraphWriteLockCoordinator.MODE_FULL_WIPE,
                        leaseSeconds(),
                        Duration.ofSeconds(waitSeconds()));
                if (acquired.isEmpty()) {
                    log.error("Unable to acquire cross-process graph lock for deleted knowledge base, "
                            + "skipping unlocked cleanup, kbUuid:{}", kbUuid);
                    return false;
                }
                lease = acquired.get();
            }
            graphRag.cleanupKnowledgeBase(kbUuid);
            return true;
        } catch (Exception exception) {
            log.error("Unable to clean graph of deleted knowledge base, kbUuid:{}", kbUuid, exception);
            return false;
        } finally {
            releaseSafely(lease);
        }
    }

    /**
     * Best-effort single-document graph cleanup for a deleted item, guarded by
     * a cross-process {@code DOC_BUILD} lease. Returns {@code false} when the
     * lock is busy or cleanup fails so callers can queue a deferred retry.
     */
    public boolean cleanupDocumentForDeletion(String kbUuid, String kbItemUuid) {
        GraphRag graphRag = knowledgeBaseGraphRag();
        if (graphRag == null) {
            return true;
        }
        GraphWriteLockCoordinator.GraphWriteLease lease = null;
        try {
            if (graphWriteLockCoordinator != null) {
                Optional<GraphWriteLockCoordinator.GraphWriteLease> acquired = graphWriteLockCoordinator.acquire(
                        kbUuid,
                        "item-delete-" + ProcessHandle.current().pid(),
                        GraphWriteLockCoordinator.MODE_DOC_BUILD,
                        leaseSeconds(),
                        Duration.ofSeconds(waitSeconds()));
                if (acquired.isEmpty()) {
                    log.warn("Unable to acquire cross-process graph lock for deleted item cleanup, "
                            + "kbUuid:{}, kbItemUuid:{}", kbUuid, kbItemUuid);
                    return false;
                }
                lease = acquired.get();
            }
            graphRag.cleanupDocument(kbUuid, kbItemUuid);
            return true;
        } catch (Exception exception) {
            log.error("Unable to clean graph contribution of deleted item, kbUuid:{}, kbItemUuid:{}",
                    kbUuid, kbItemUuid, exception);
            return false;
        } finally {
            releaseSafely(lease);
        }
    }

    /**
     * Non-blocking single-document graph cleanup for scheduled retry ticks.
     * Uses {@code tryAcquire} so a busy KB never stalls unrelated retry markers;
     * returns {@code false} when the lock is held so the marker stays queued.
     */
    public boolean cleanupDocumentForRetry(GraphRag graphRag, String kbUuid, String kbItemUuid) {
        if (graphRag == null) {
            return false;
        }
        GraphWriteLockCoordinator.GraphWriteLease lease = null;
        try {
            if (graphWriteLockCoordinator != null) {
                Optional<GraphWriteLockCoordinator.GraphWriteLease> acquired = graphWriteLockCoordinator.tryAcquire(
                        kbUuid,
                        "cleanup-retry-" + ProcessHandle.current().pid(),
                        GraphWriteLockCoordinator.MODE_DOC_BUILD,
                        leaseSeconds());
                if (acquired.isEmpty()) {
                    log.info("Graph cleanup retry deferred while graph write lock is held, "
                            + "kbUuid:{}, kbItemUuid:{}", kbUuid, kbItemUuid);
                    return false;
                }
                lease = acquired.get();
            }
            graphRag.cleanupDocument(kbUuid, kbItemUuid);
            return true;
        } finally {
            releaseSafely(lease);
        }
    }

    /** Test seam: resolves the knowledge-base GraphRag without a static context. */
    protected GraphRag knowledgeBaseGraphRag() {
        return GraphRagContext.get(KNOWLEDGE_BASE);
    }

    private long leaseSeconds() {
        return adiProperties == null
                ? DEFAULT_LEASE_SECONDS
                : Math.max(5L, adiProperties.getIndexing().getPersistent().getGraphLockLeaseSeconds());
    }

    private long waitSeconds() {
        return adiProperties == null
                ? DEFAULT_WAIT_SECONDS
                : Math.max(1L, adiProperties.getIndexing().getPersistent().getGraphLockWaitSeconds());
    }

    private void releaseSafely(@Nullable GraphWriteLockCoordinator.GraphWriteLease lease) {
        if (lease == null || graphWriteLockCoordinator == null) {
            return;
        }
        try {
            graphWriteLockCoordinator.release(lease);
        } catch (Exception releaseException) {
            log.warn("Unable to release cross-process graph lock, kbUuid:{}, lockMode:{}",
                    lease.kbUuid(), lease.lockMode(), releaseException);
        }
    }
}
