package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.util.UuidUtil;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * In-process consumer for durable PostgreSQL indexing tasks.
 *
 * <p>Polls on a short schedule and also responds to post-commit nudges so
 * interactive manual indexing requests start immediately while keeping
 * PostgreSQL as the sole source of truth across restarts.
 */
@Slf4j
@Component
public class PersistentIndexTaskConsumer {

    private final PersistentIndexTaskDispatcher dispatcher;
    private final AsyncTaskExecutor indexingExecutor;
    private final ZhiMeshProperties properties;
    private final String workerId;
    private final AtomicBoolean draining = new AtomicBoolean(false);

    public PersistentIndexTaskConsumer(
            PersistentIndexTaskDispatcher dispatcher,
            @Qualifier("indexingExecutor") AsyncTaskExecutor indexingExecutor,
            ZhiMeshProperties properties) {
        this.dispatcher = dispatcher;
        this.indexingExecutor = indexingExecutor;
        this.properties = properties;
        this.workerId = buildWorkerId();
    }

    @PostConstruct
    void init() {
        dispatcher.registerCommitListener(this::nudge);
    }

    public String workerId() {
        return workerId;
    }

    /** Trigger an immediate async drain after a task transaction commits. */
    public void nudge() {
        if (!isConsumerEnabled()) {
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
        if (!isConsumerEnabled()) {
            return;
        }
        try {
            dispatcher.recoverExpiredLeases();
        } catch (RuntimeException exception) {
            log.warn("Expired lease scan failed on poll tick, workerId:{}", workerId, exception);
        }
        try {
            dispatcher.reconcileOpenBatches();
        } catch (RuntimeException exception) {
            log.warn("Open batch reconciliation failed on poll tick, workerId:{}", workerId, exception);
        }
        drainAvailable();
    }

    /** Claims and executes due FULLTEXT tasks until none remain due. */
    public int drainAvailable() {
        if (!isConsumerEnabled()) {
            return 0;
        }
        if (!draining.compareAndSet(false, true)) {
            return 0;
        }
        int processed = 0;
        try {
            while (isConsumerEnabled()) {
                boolean claimed = dispatcher.claimAndExecuteNextTask(workerId);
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

    private boolean isConsumerEnabled() {
        return properties.getIndexing().getPersistent().isConsumerEnabled();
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
