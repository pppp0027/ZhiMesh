package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import com.pppp.zhimesh.kernel.util.UuidUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * Cross-process PostgreSQL lease lock serializing full-KB graph wipes and
 * single-document incremental graph builds across multiple app/worker JVMs.
 *
 * <p>Uses {@code adi_knowledge_base_graph_lock} with PostgreSQL DB time and a
 * monotonically increasing {@code fencing_token}, so a paused or crashed holder
 * can never renew or release a lock taken over by another process.
 */
@Slf4j
@Component
public class GraphWriteLockCoordinator {

    public static final String MODE_FULL_WIPE = "FULL_WIPE";
    public static final String MODE_DOC_BUILD = "DOC_BUILD";

    private final JdbcTemplate jdbcTemplate;

    public GraphWriteLockCoordinator(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Attempts a single non-blocking acquisition for {@code kbUuid}.
     * Succeeds only when no active (unexpired) lease exists.
     */
    public Optional<GraphWriteLease> tryAcquire(String kbUuid, String workerId,
                                                String lockMode, long leaseSeconds) {
        if (StringUtils.isBlank(kbUuid)) {
            return Optional.empty();
        }
        String normalizedMode = MODE_FULL_WIPE.equals(lockMode) ? MODE_FULL_WIPE : MODE_DOC_BUILD;
        String safeWorker = StringUtils.defaultIfBlank(workerId, "unknown");
        String ownerToken = UuidUtil.createShort() + UuidUtil.createShort();
        long safeLease = Math.max(1L, leaseSeconds);
        List<Long> tokens = jdbcTemplate.query("""
                INSERT INTO adi_knowledge_base_graph_lock (
                    kb_uuid, owner_token, lock_mode, holder_worker_id,
                    lease_expires_at, fencing_token, update_time
                ) VALUES (
                    ?, ?, ?, ?,
                    CURRENT_TIMESTAMP + make_interval(secs => ?), 1, CURRENT_TIMESTAMP
                )
                ON CONFLICT (kb_uuid) DO UPDATE
                SET owner_token = EXCLUDED.owner_token,
                    lock_mode = EXCLUDED.lock_mode,
                    holder_worker_id = EXCLUDED.holder_worker_id,
                    lease_expires_at = EXCLUDED.lease_expires_at,
                    fencing_token = adi_knowledge_base_graph_lock.fencing_token + 1,
                    update_time = CURRENT_TIMESTAMP
                WHERE adi_knowledge_base_graph_lock.lease_expires_at <= CURRENT_TIMESTAMP
                RETURNING fencing_token
                """,
                (rs, rowNum) -> rs.getLong("fencing_token"),
                kbUuid, ownerToken, normalizedMode, safeWorker, (double) safeLease);
        if (tokens.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new GraphWriteLease(kbUuid, ownerToken, normalizedMode, safeWorker, tokens.get(0)));
    }

    /**
     * Blocks with short polling up to {@code waitTimeout} until the lock is acquired.
     */
    public Optional<GraphWriteLease> acquire(String kbUuid, String workerId,
                                             String lockMode, long leaseSeconds, Duration waitTimeout) {
        long deadlineNanos = System.nanoTime() + Math.max(0L, waitTimeout == null ? 0L : waitTimeout.toNanos());
        while (true) {
            Optional<GraphWriteLease> acquired = tryAcquire(kbUuid, workerId, lockMode, leaseSeconds);
            if (acquired.isPresent()) {
                return acquired;
            }
            if (System.nanoTime() >= deadlineNanos) {
                return Optional.empty();
            }
            try {
                Thread.sleep(50L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        }
    }

    public boolean renew(GraphWriteLease lease, long leaseSeconds) {
        if (lease == null) {
            return false;
        }
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_graph_lock
                SET lease_expires_at = CURRENT_TIMESTAMP + make_interval(secs => ?),
                    update_time = CURRENT_TIMESTAMP
                WHERE kb_uuid = ?
                  AND owner_token = ?
                  AND fencing_token = ?
                  AND lease_expires_at > CURRENT_TIMESTAMP
                """, (double) Math.max(1L, leaseSeconds),
                lease.kbUuid(), lease.ownerToken(), lease.fencingToken());
        return updated == 1;
    }

    public boolean release(GraphWriteLease lease) {
        if (lease == null) {
            return false;
        }
        int deleted = jdbcTemplate.update("""
                DELETE FROM adi_knowledge_base_graph_lock
                WHERE kb_uuid = ?
                  AND owner_token = ?
                  AND fencing_token = ?
                """, lease.kbUuid(), lease.ownerToken(), lease.fencingToken());
        return deleted == 1;
    }

    public boolean isLocked(String kbUuid) {
        if (StringUtils.isBlank(kbUuid)) {
            return false;
        }
        Boolean locked = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM adi_knowledge_base_graph_lock
                    WHERE kb_uuid = ?
                      AND lease_expires_at > CURRENT_TIMESTAMP
                )
                """, Boolean.class, kbUuid);
        return Boolean.TRUE.equals(locked);
    }

    public record GraphWriteLease(
            String kbUuid,
            String ownerToken,
            String lockMode,
            String holderWorkerId,
            long fencingToken) {
    }
}
