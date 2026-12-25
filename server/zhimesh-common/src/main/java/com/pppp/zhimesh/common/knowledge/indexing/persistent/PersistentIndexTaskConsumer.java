package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.knowledge.remote.KnowledgeServiceProperties;
import com.pppp.zhimesh.common.util.UuidUtil;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.SmartLifecycle;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Consumer for durable PostgreSQL indexing tasks.
 *
 * <p>Polls on a short schedule and also responds to post-commit nudges so
 * interactive manual indexing requests start immediately while keeping
 * PostgreSQL as the sole source of truth across restarts. Claimable task
 * types can be partitioned across API and standalone worker processes via
 * {@code zhimesh.indexing.persistent.claim-types}.
 *
 * <p>Implements {@link SmartLifecycle} with a high phase so shutdown stops
 * claiming new tasks and waits briefly for any in-flight task to finish before
 * executors, lease renewers, or the datasource close.
 */
@Slf4j
@Component
public class PersistentIndexTaskConsumer implements SmartLifecycle {

    private final PersistentIndexTaskDispatcher dispatcher;
    private final AsyncTaskExecutor indexingExecutor;
    private final ZhiMeshProperties properties;
    private final KnowledgeServiceProperties knowledgeProperties;
    private final String workerId;
    private final AtomicBoolean draining = new AtomicBoolean(false);
    private final AtomicBoolean shuttingDown = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);

    public PersistentIndexTaskConsumer(
            PersistentIndexTaskDispatcher dispatcher,
            @Qualifier("indexingExecutor") AsyncTaskExecutor indexingExecutor,
            ZhiMeshProperties properties) {
        this(dispatcher, indexingExecutor, properties, new KnowledgeServiceProperties());
    }

    @Autowired
    public PersistentIndexTaskConsumer(
            PersistentIndexTaskDispatcher dispatcher,
            @Qualifier("indexingExecutor") AsyncTaskExecutor indexingExecutor,
            ZhiMeshProperties properties,
            KnowledgeServiceProperties knowledgeProperties) {
        this.dispatcher = dispatcher;
        this.indexingExecutor = indexingExecutor;
        this.properties = properties;
        this.knowledgeProperties = knowledgeProperties;
        this.workerId = buildWorkerId();
    }

    @PostConstruct
    void init() {
        Set<IndexTaskType> configuredTypes = claimTypes();
        dispatcher.registerCommitListener(this::nudge);
        log.info("Initialized persistent indexing consumer, workerId:{}, enabled:{}, claimTypes:{}, recovery:{}, reconcile:{}",
                workerId,
                isConsumerEnabled(),
                configuredTypes,
                properties.getIndexing().getPersistent().isRecoveryEnabled(),
                properties.getIndexing().getPersistent().isReconcileEnabled());
    }

    @Override
    public void start() {
        shuttingDown.set(false);
        running.set(true);
    }

    @Override
    public void stop() {
        beginShutdown();
        awaitInFlightDrain();
        running.set(false);
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        // Stop claiming BEFORE executors, schedulers, and DataSource begin shutting down.
        return Integer.MAX_VALUE - 100;
    }

    /** Stops claiming new tasks immediately while letting any in-flight task drain cleanly. */
    @PreDestroy
    public void beginShutdown() {
        if (shuttingDown.compareAndSet(false, true)) {
            log.info("Stopping new persistent indexing task claims for shutdown, workerId:{}", workerId);
        }
    }

    private void awaitInFlightDrain() {
        long timeoutMs = Math.max(0L, properties.getIndexing().getPersistent().getShutdownDrainTimeoutMs());
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (draining.get() && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (draining.get()) {
            log.warn("Shutdown drain window ({}ms) elapsed while task still running; peer will recover expired lease, workerId:{}",
                    timeoutMs, workerId);
        }
    }

    public String workerId() {
        return workerId;
    }

    /** Resolves configured claimable task types; fails fast on unknown tokens. */
    public Set<IndexTaskType> claimTypes() {
        return parseClaimTypes(properties.getIndexing().getPersistent().getClaimTypes());
    }

    static Set<IndexTaskType> parseClaimTypes(List<String> rawTypes) {
        if (rawTypes == null) {
            return Collections.unmodifiableSet(EnumSet.allOf(IndexTaskType.class));
        }
        EnumSet<IndexTaskType> parsed = EnumSet.noneOf(IndexTaskType.class);
        for (String raw : rawTypes) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String token = raw.trim();
            IndexTaskType type = IndexTaskType.fromLegacyType(token);
            if (type == null) {
                type = IndexTaskType.valueOf(token.toUpperCase(Locale.ROOT));
            }
            parsed.add(type);
        }
        return Collections.unmodifiableSet(parsed);
    }

    /** Trigger an immediate async drain after a task transaction commits. */
    public void nudge() {
        if (!canClaim()) {
            return;
        }
        try {
            indexingExecutor.execute(this::drainAvailable);
        } catch (RuntimeException exception) {
            // Queue saturation is safe: the scheduled poll will pick up the durable DB row.
            log.debug("Deferred persistent indexing nudge to scheduled poller: {}", exception.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${zhimesh.indexing.persistent.poll-interval-ms:500}")
    public void poll() {
        if (!isConsumerEnabled() || shuttingDown.get()) {
            return;
        }
        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        if (cfg.isRecoveryEnabled()) {
            try {
                dispatcher.recoverExpiredLeases();
            } catch (RuntimeException exception) {
                log.warn("Expired lease scan failed on poll tick, workerId:{}", workerId, exception);
            }
        }
        if (cfg.isReconcileEnabled()) {
            try {
                dispatcher.reconcileOpenBatches();
            } catch (RuntimeException exception) {
                log.warn("Open batch reconciliation failed on poll tick, workerId:{}", workerId, exception);
            }
            try {
                dispatcher.cleanupOrphanedBuildingArtifacts(50);
            } catch (RuntimeException exception) {
                log.warn("Orphaned artifact cleanup failed on poll tick, workerId:{}", workerId, exception);
            }
        }
        drainAvailable();
    }

    /** Claims and executes due tasks matching {@link #claimTypes()} until none remain due. */
    public int drainAvailable() {
        Set<IndexTaskType> allowedTypes = claimTypes();
        if (!isConsumerEnabled() || shuttingDown.get() || allowedTypes.isEmpty()) {
            return 0;
        }
        if (!draining.compareAndSet(false, true)) {
            return 0;
        }
        int processed = 0;
        try {
            while (isConsumerEnabled() && !shuttingDown.get()) {
                Set<IndexTaskType> currentTypes = claimTypes();
                if (currentTypes.isEmpty()) {
                    break;
                }
                boolean claimed = dispatcher.claimAndExecuteNextTask(workerId, currentTypes);
                if (!claimed) {
                    break;
                }
                processed++;
            }
        } catch (RuntimeException exception) {
            log.error("Persistent indexing consumer loop failed, workerId:{}", workerId, exception);
        } finally {
            draining.set(false);
        }
        return processed;
    }

    private boolean canClaim() {
        return isConsumerEnabled() && !shuttingDown.get() && !claimTypes().isEmpty();
    }

    private boolean isConsumerEnabled() {
        return properties.getIndexing().getPersistent().isConsumerEnabled()
                && !knowledgeProperties.isRemoteIndexing();
    }

    private static String buildWorkerId() {
        String host = "local";
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception ignored) {
            // Fallback to local
        }
        long pid = ProcessHandle.current().pid();
        return host + "-" + pid + "-" + UuidUtil.createShort().substring(0, 8);
    }
}
