package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import org.apache.commons.lang3.StringUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * PostgreSQL-backed durable repository for {@code adi_knowledge_base_index_batch}
 * and {@code adi_knowledge_base_index_task}.
 */
@Repository
public class PersistentIndexTaskRepository {

    private static final RowMapper<PersistentIndexTask> TASK_MAPPER = (rs, rowNum) -> new PersistentIndexTask(
            rs.getLong("id"),
            rs.getString("uuid"),
            rs.getString("batch_uuid"),
            rs.getLong("kb_id"),
            rs.getString("kb_uuid"),
            rs.getLong("owner_id"),
            rs.getLong("kb_item_id"),
            rs.getString("kb_item_uuid"),
            rs.getString("target_version"),
            rs.getLong("rebuild_generation"),
            IndexTaskType.valueOf(rs.getString("index_type")),
            rs.getString("config_version"),
            rs.getString("idempotency_key"),
            rs.getLong("requested_by_user_id"),
            rs.getString("requested_by_user_uuid"),
            rs.getBoolean("requested_by_admin"),
            rs.getString("trace_id"),
            IndexTaskStatus.valueOf(rs.getString("status")),
            rs.getInt("attempt"),
            rs.getInt("max_attempts"),
            toLocalDateTime(rs.getTimestamp("available_at")),
            rs.getString("worker_id"),
            toLocalDateTime(rs.getTimestamp("lease_expires_at")),
            rs.getLong("claim_epoch"),
            rs.getString("artifact_build_uuid"),
            rs.getString("error_type"),
            rs.getString("error_message"),
            toLocalDateTime(rs.getTimestamp("started_at")),
            toLocalDateTime(rs.getTimestamp("completed_at")),
            toLocalDateTime(rs.getTimestamp("create_time")),
            toLocalDateTime(rs.getTimestamp("update_time"))
    );

    private static final RowMapper<PersistentIndexBatch> BATCH_MAPPER = (rs, rowNum) -> new PersistentIndexBatch(
            rs.getLong("id"),
            rs.getString("uuid"),
            rs.getLong("kb_id"),
            rs.getString("kb_uuid"),
            rs.getLong("owner_id"),
            rs.getLong("requested_by_user_id"),
            rs.getString("requested_by_user_uuid"),
            rs.getBoolean("requested_by_admin"),
            rs.getString("trace_id"),
            rs.getString("index_types"),
            rs.getBoolean("full_kb_rebuild"),
            rs.getLong("route_profile_generation"),
            rs.getBoolean("route_profile_signaled"),
            rs.getBoolean("submission_finished"),
            IndexBatchStatus.valueOf(rs.getString("status")),
            rs.getInt("expected_task_count"),
            rs.getInt("completed_task_count"),
            rs.getInt("failed_task_count"),
            rs.getInt("cancelled_task_count"),
            toLocalDateTime(rs.getTimestamp("create_time")),
            toLocalDateTime(rs.getTimestamp("update_time"))
    );

    private final JdbcTemplate jdbcTemplate;

    public PersistentIndexTaskRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void insertBatch(String batchUuid, long kbId, String kbUuid, long ownerId,
                            long requestedByUserId, String requestedByUserUuid, boolean requestedByAdmin,
                            String traceId, String indexTypes, boolean fullKbRebuild,
                            long routeProfileGeneration, boolean submissionFinished, int expectedTaskCount) {
        jdbcTemplate.update("""
                INSERT INTO adi_knowledge_base_index_batch (
                    uuid, kb_id, kb_uuid, owner_id,
                    requested_by_user_id, requested_by_user_uuid, requested_by_admin,
                    trace_id, index_types, full_kb_rebuild,
                    route_profile_generation, route_profile_signaled, submission_finished,
                    status, expected_task_count
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false, ?, 'OPEN', ?)
                """,
                batchUuid, kbId, kbUuid, ownerId,
                requestedByUserId, StringUtils.defaultString(requestedByUserUuid), requestedByAdmin,
                StringUtils.defaultString(traceId), StringUtils.defaultString(indexTypes), fullKbRebuild,
                Math.max(0L, routeProfileGeneration), submissionFinished, Math.max(0, expectedTaskCount));
    }

    public void markBatchCancelledEmpty(String batchUuid) {
        jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_batch
                SET status = 'CANCELLED',
                    submission_finished = true,
                    expected_task_count = 0,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                """, batchUuid);
    }

    public Optional<PersistentIndexTask> findByUuid(String taskUuid) {
        List<PersistentIndexTask> rows = jdbcTemplate.query(
                "SELECT * FROM adi_knowledge_base_index_task WHERE uuid = ?",
                TASK_MAPPER, taskUuid);
        return rows.stream().findFirst();
    }

    public Optional<PersistentIndexTask> findByIdempotencyKey(String kbItemUuid, IndexTaskType indexType,
                                                              String idempotencyKey) {
        if (StringUtils.isBlank(idempotencyKey)) {
            return Optional.empty();
        }
        List<PersistentIndexTask> rows = jdbcTemplate.query("""
                SELECT * FROM adi_knowledge_base_index_task
                WHERE kb_item_uuid = ? AND index_type = ? AND idempotency_key = ?
                LIMIT 1
                """, TASK_MAPPER, kbItemUuid, indexType.name(), idempotencyKey);
        return rows.stream().findFirst();
    }

    public Optional<PersistentIndexTask> findActiveTask(String kbItemUuid, String targetVersion,
                                                        IndexTaskType indexType, String configVersion) {
        List<PersistentIndexTask> rows = jdbcTemplate.query("""
                SELECT * FROM adi_knowledge_base_index_task
                WHERE kb_item_uuid = ?
                  AND target_version = ?
                  AND index_type = ?
                  AND config_version = ?
                  AND status IN ('PENDING', 'RUNNING', 'RETRY_WAIT')
                ORDER BY id ASC
                LIMIT 1
                """, TASK_MAPPER, kbItemUuid, targetVersion, indexType.name(), configVersion);
        return rows.stream().findFirst();
    }

    public long nextRebuildGeneration(String kbItemUuid, IndexTaskType indexType) {
        Long next = jdbcTemplate.queryForObject("""
                SELECT COALESCE(MAX(rebuild_generation), 0) + 1
                FROM adi_knowledge_base_index_task
                WHERE kb_item_uuid = ? AND index_type = ?
                """, Long.class, kbItemUuid, indexType.name());
        return next == null || next < 1L ? 1L : next;
    }

    public Optional<PersistentIndexTask> tryInsertTask(
            String taskUuid, String batchUuid, long kbId, String kbUuid, long ownerId,
            long kbItemId, String kbItemUuid, String targetVersion, long rebuildGeneration,
            IndexTaskType indexType, String configVersion, String idempotencyKey,
            long requestedByUserId, String requestedByUserUuid, boolean requestedByAdmin,
            String traceId, int maxAttempts) {
        List<PersistentIndexTask> inserted = jdbcTemplate.query("""
                INSERT INTO adi_knowledge_base_index_task (
                    uuid, batch_uuid, kb_id, kb_uuid, owner_id,
                    kb_item_id, kb_item_uuid, target_version, rebuild_generation,
                    index_type, config_version, idempotency_key,
                    requested_by_user_id, requested_by_user_uuid, requested_by_admin,
                    trace_id, status, attempt, max_attempts, available_at
                ) VALUES (
                    ?, ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    ?, ?, ?,
                    ?, ?, ?,
                    ?, 'PENDING', 0, ?, CURRENT_TIMESTAMP
                )
                ON CONFLICT DO NOTHING
                RETURNING *
                """,
                TASK_MAPPER,
                taskUuid, batchUuid, kbId, kbUuid, ownerId,
                kbItemId, kbItemUuid, targetVersion, Math.max(1L, rebuildGeneration),
                indexType.name(), configVersion, StringUtils.defaultString(idempotencyKey),
                requestedByUserId, StringUtils.defaultString(requestedByUserUuid), requestedByAdmin,
                StringUtils.defaultString(traceId), Math.max(1, maxAttempts));
        return inserted.stream().findFirst();
    }

    /**
     * Atomically claims the next due task using {@code FOR UPDATE SKIP LOCKED}
     * and PostgreSQL database time for the lease deadline.
     */
    public Optional<PersistentIndexTask> claimNextDueTask(String workerId, long leaseSeconds,
                                                          Collection<IndexTaskType> types) {
        if (StringUtils.isBlank(workerId) || types == null || types.isEmpty()) {
            return Optional.empty();
        }
        String[] typeNames = types.stream().map(Enum::name).toArray(String[]::new);
        long safeLease = Math.max(1L, leaseSeconds);
        List<PersistentIndexTask> claimed = jdbcTemplate.query(con -> {
            var ps = con.prepareStatement("""
                    WITH candidate AS (
                        SELECT id
                        FROM adi_knowledge_base_index_task
                        WHERE status IN ('PENDING', 'RETRY_WAIT')
                          AND available_at <= CURRENT_TIMESTAMP
                          AND index_type = ANY(?)
                        ORDER BY available_at ASC, id ASC
                        FOR UPDATE SKIP LOCKED
                        LIMIT 1
                    )
                    UPDATE adi_knowledge_base_index_task t
                    SET status = 'RUNNING',
                        worker_id = ?,
                        claim_epoch = t.claim_epoch + 1,
                        attempt = t.attempt + 1,
                        lease_expires_at = CURRENT_TIMESTAMP + make_interval(secs => ?),
                        started_at = COALESCE(t.started_at, CURRENT_TIMESTAMP),
                        update_time = CURRENT_TIMESTAMP
                    FROM candidate
                    WHERE t.id = candidate.id
                    RETURNING t.*
                    """);
            Array sqlArray = con.createArrayOf("varchar", typeNames);
            ps.setArray(1, sqlArray);
            ps.setString(2, workerId);
            ps.setDouble(3, (double) safeLease);
            return ps;
        }, TASK_MAPPER);
        return claimed.stream().findFirst();
    }

    public boolean renewLease(String taskUuid, String workerId, long claimEpoch, long leaseSeconds) {
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_task
                SET lease_expires_at = CURRENT_TIMESTAMP + make_interval(secs => ?),
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND status = 'RUNNING'
                  AND worker_id = ?
                  AND claim_epoch = ?
                  AND lease_expires_at > CURRENT_TIMESTAMP
                """, (double) Math.max(1L, leaseSeconds), taskUuid, workerId, claimEpoch);
        return updated == 1;
    }

    public boolean markSucceeded(String taskUuid, String workerId, long claimEpoch, String artifactBuildUuid) {
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_task
                SET status = 'SUCCEEDED',
                    artifact_build_uuid = ?,
                    error_type = NULL,
                    error_message = NULL,
                    lease_expires_at = NULL,
                    completed_at = CURRENT_TIMESTAMP,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND status = 'RUNNING'
                  AND worker_id = ?
                  AND claim_epoch = ?
                  AND lease_expires_at > CURRENT_TIMESTAMP
                """, StringUtils.defaultString(artifactBuildUuid), taskUuid, workerId, claimEpoch);
        return updated == 1;
    }

    public boolean markRetryWait(String taskUuid, String workerId, long claimEpoch,
                                 long delaySeconds, String errorType, String errorMessage) {
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_task
                SET status = 'RETRY_WAIT',
                    available_at = CURRENT_TIMESTAMP + make_interval(secs => ?),
                    lease_expires_at = NULL,
                    error_type = ?,
                    error_message = ?,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND status = 'RUNNING'
                  AND worker_id = ?
                  AND claim_epoch = ?
                  AND lease_expires_at > CURRENT_TIMESTAMP
                """, (double) Math.max(0L, delaySeconds), errorType, errorMessage,
                taskUuid, workerId, claimEpoch);
        return updated == 1;
    }

    public boolean markFailed(String taskUuid, String workerId, long claimEpoch,
                              String errorType, String errorMessage) {
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_task
                SET status = 'FAILED',
                    lease_expires_at = NULL,
                    error_type = ?,
                    error_message = ?,
                    completed_at = CURRENT_TIMESTAMP,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND status = 'RUNNING'
                  AND worker_id = ?
                  AND claim_epoch = ?
                  AND lease_expires_at > CURRENT_TIMESTAMP
                """, errorType, errorMessage, taskUuid, workerId, claimEpoch);
        return updated == 1;
    }

    public boolean markCancelled(String taskUuid, String workerId, long claimEpoch, String reason) {
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_task
                SET status = 'CANCELLED',
                    lease_expires_at = NULL,
                    error_type = 'CANCELLED',
                    error_message = ?,
                    completed_at = CURRENT_TIMESTAMP,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND status = 'RUNNING'
                  AND worker_id = ?
                  AND claim_epoch = ?
                  AND lease_expires_at > CURRENT_TIMESTAMP
                """, reason, taskUuid, workerId, claimEpoch);
        return updated == 1;
    }

    /**
     * Recovers RUNNING tasks whose PostgreSQL lease deadline has expired.
     * Tasks with remaining attempt budget move to {@code RETRY_WAIT} with backoff;
     * tasks that exhausted their budget move to terminal {@code FAILED}.
     */
    public List<PersistentIndexTask> recoverExpiredLeases(long baseRetryDelaySeconds, int batchLimit) {
        long safeDelay = Math.max(0L, baseRetryDelaySeconds);
        int safeLimit = Math.max(1, batchLimit);
        return jdbcTemplate.query("""
                WITH expired AS (
                    SELECT id
                    FROM adi_knowledge_base_index_task
                    WHERE status = 'RUNNING'
                      AND lease_expires_at IS NOT NULL
                      AND lease_expires_at <= CURRENT_TIMESTAMP
                    ORDER BY lease_expires_at ASC, id ASC
                    FOR UPDATE SKIP LOCKED
                    LIMIT ?
                )
                UPDATE adi_knowledge_base_index_task t
                SET status = CASE WHEN t.attempt < t.max_attempts THEN 'RETRY_WAIT' ELSE 'FAILED' END,
                    available_at = CASE
                        WHEN t.attempt < t.max_attempts THEN
                            CURRENT_TIMESTAMP + make_interval(secs => ? * power(2, LEAST(6, GREATEST(0, t.attempt - 1))))
                        ELSE t.available_at
                    END,
                    lease_expires_at = NULL,
                    completed_at = CASE WHEN t.attempt >= t.max_attempts THEN CURRENT_TIMESTAMP ELSE t.completed_at END,
                    error_type = 'LEASE_EXPIRED',
                    error_message = CASE
                        WHEN t.attempt < t.max_attempts THEN 'Worker lease expired before completion; scheduled for retry'
                        ELSE 'Worker lease expired and max attempts exhausted'
                    END,
                    update_time = CURRENT_TIMESTAMP
                FROM expired
                WHERE t.id = expired.id
                RETURNING t.*
                """, TASK_MAPPER, safeLimit, (double) safeDelay);
    }

    /**
     * Cancels all non-terminal tasks for a deleted or content-edited item,
     * preventing any in-flight worker from publishing stale artifacts.
     */
    public List<PersistentIndexTask> cancelActiveTasksForItem(String kbItemUuid, String reason) {
        if (StringUtils.isBlank(kbItemUuid)) {
            return List.of();
        }
        return jdbcTemplate.query("""
                UPDATE adi_knowledge_base_index_task
                SET status = 'CANCELLED',
                    lease_expires_at = NULL,
                    error_type = 'CANCELLED',
                    error_message = ?,
                    completed_at = CURRENT_TIMESTAMP,
                    update_time = CURRENT_TIMESTAMP
                WHERE kb_item_uuid = ?
                  AND status IN ('PENDING', 'RUNNING', 'RETRY_WAIT')
                RETURNING *
                """, TASK_MAPPER, StringUtils.defaultString(reason), kbItemUuid);
    }

    /**
     * Cancels all non-terminal tasks belonging to a deleted knowledge base.
     */
    public List<PersistentIndexTask> cancelActiveTasksForKnowledgeBase(String kbUuid, String reason) {
        if (StringUtils.isBlank(kbUuid)) {
            return List.of();
        }
        return jdbcTemplate.query("""
                UPDATE adi_knowledge_base_index_task
                SET status = 'CANCELLED',
                    lease_expires_at = NULL,
                    error_type = 'CANCELLED',
                    error_message = ?,
                    completed_at = CURRENT_TIMESTAMP,
                    update_time = CURRENT_TIMESTAMP
                WHERE kb_uuid = ?
                  AND status IN ('PENDING', 'RUNNING', 'RETRY_WAIT')
                RETURNING *
                """, TASK_MAPPER, StringUtils.defaultString(reason), kbUuid);
    }

    public boolean hasActiveTasksForOwner(long ownerId) {
        Boolean exists = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM adi_knowledge_base_index_task
                    WHERE owner_id = ?
                      AND status IN ('PENDING', 'RUNNING', 'RETRY_WAIT')
                )
                """, Boolean.class, ownerId);
        return Boolean.TRUE.equals(exists);
    }

    public List<PersistentIndexTask> listByItemAndType(String kbItemUuid, IndexTaskType indexType) {
        return jdbcTemplate.query("""
                SELECT * FROM adi_knowledge_base_index_task
                WHERE kb_item_uuid = ? AND index_type = ?
                ORDER BY id ASC
                """, TASK_MAPPER, kbItemUuid, indexType.name());
    }

    public Optional<PersistentIndexBatch> findBatchByUuid(String batchUuid) {
        if (StringUtils.isBlank(batchUuid)) {
            return Optional.empty();
        }
        List<PersistentIndexBatch> rows = jdbcTemplate.query(
                "SELECT * FROM adi_knowledge_base_index_batch WHERE uuid = ?",
                BATCH_MAPPER, batchUuid);
        return rows.stream().findFirst();
    }

    public List<PersistentIndexTask> listTasksByBatchUuid(String batchUuid) {
        if (StringUtils.isBlank(batchUuid)) {
            return List.of();
        }
        return jdbcTemplate.query("""
                SELECT * FROM adi_knowledge_base_index_task
                WHERE batch_uuid = ?
                ORDER BY id ASC
                """, TASK_MAPPER, batchUuid);
    }

    public List<String> findOpenFinishedBatchUuids(int limit) {
        return jdbcTemplate.queryForList("""
                SELECT uuid
                FROM adi_knowledge_base_index_batch
                WHERE status = 'OPEN'
                  AND submission_finished = true
                ORDER BY update_time ASC, id ASC
                LIMIT ?
                """, String.class, Math.max(1, limit));
    }

    public void markBatchSubmissionFinished(String batchUuid, int expectedTaskCount) {
        jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_batch
                SET submission_finished = true,
                    expected_task_count = ?,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                """, Math.max(0, expectedTaskCount), batchUuid);
    }

    /** Counts active persistent tasks grouped by KB owner ID for Redis progress recovery. */
    public java.util.Map<Long, Long> countActiveTasksByOwner() {
        java.util.Map<Long, Long> counts = new java.util.LinkedHashMap<>();
        jdbcTemplate.query("""
                SELECT owner_id, COUNT(*) AS cnt
                FROM adi_knowledge_base_index_task
                WHERE status IN ('PENDING', 'RUNNING', 'RETRY_WAIT')
                GROUP BY owner_id
                """, rs -> {
            counts.put(rs.getLong("owner_id"), rs.getLong("cnt"));
        });
        return counts;
    }

    /**
     * Releases a claimed task back to {@code RETRY_WAIT} without consuming an
     * attempt (used when a cross-process graph write lock is temporarily busy).
     */
    public boolean deferClaimedTask(String taskUuid, String workerId, long claimEpoch,
                                    long delaySeconds, String reason) {
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_task
                SET status = 'RETRY_WAIT',
                    attempt = GREATEST(0, attempt - 1),
                    available_at = CURRENT_TIMESTAMP + make_interval(secs => ?),
                    lease_expires_at = NULL,
                    error_type = 'LOCK_BUSY',
                    error_message = ?,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND status = 'RUNNING'
                  AND worker_id = ?
                  AND claim_epoch = ?
                  AND lease_expires_at > CURRENT_TIMESTAMP
                """, (double) Math.max(1L, delaySeconds), StringUtils.defaultString(reason),
                taskUuid, workerId, claimEpoch);
        return updated == 1;
    }

    /** Inserts a new versioned {@code BUILDING} record in {@code adi_knowledge_base_index_build}. */
    public void insertBuildingIndexBuild(String buildUuid, long kbId, String kbUuid,
                                         long kbItemId, String kbItemUuid, String chunkSetUuid,
                                         IndexTaskType indexType, long modelId, String modelIdentity,
                                         String buildKeyHash, int attempt,
                                         String graphReleaseUuid, String graphNamespace) {
        jdbcTemplate.update("""
                INSERT INTO adi_knowledge_base_index_build (
                    uuid, kb_id, kb_uuid, kb_item_id, kb_item_uuid, chunk_set_uuid,
                    index_type, model_id, model_identity, build_key_hash,
                    prompt_version, graph_release_uuid, graph_namespace,
                    status, attempt, is_active, started_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?,
                    ?, ?, ?, ?,
                    '', ?, ?,
                    'BUILDING', ?, false, CURRENT_TIMESTAMP
                )
                """,
                buildUuid, kbId, kbUuid, kbItemId, kbItemUuid, chunkSetUuid,
                indexType.name(), modelId, StringUtils.defaultString(modelIdentity), buildKeyHash,
                StringUtils.defaultString(graphReleaseUuid), StringUtils.defaultString(graphNamespace),
                Math.max(1, attempt));
    }

    /** Atomically switches the active build for {@code (kbItemUuid, indexType)} to {@code buildUuid}. */
    public boolean activateIndexBuild(String kbItemUuid, IndexTaskType indexType, String buildUuid) {
        jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_build
                SET status = 'SUPERSEDED',
                    is_active = false,
                    update_time = CURRENT_TIMESTAMP
                WHERE kb_item_uuid = ?
                  AND index_type = ?
                  AND is_active = true
                  AND uuid <> ?
                  AND is_deleted = false
                """, kbItemUuid, indexType.name(), buildUuid);
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_build
                SET status = 'ACTIVE',
                    is_active = true,
                    completed_at = COALESCE(completed_at, CURRENT_TIMESTAMP),
                    activated_at = CURRENT_TIMESTAMP,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND kb_item_uuid = ?
                  AND index_type = ?
                  AND is_deleted = false
                """, buildUuid, kbItemUuid, indexType.name());
        return updated == 1;
    }

    /** Marks a single non-active build row as FAILED without affecting any newer or active build. */
    public boolean failIndexBuild(String buildUuid, String errorType, String errorMessage) {
        if (StringUtils.isBlank(buildUuid)) {
            return false;
        }
        return jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_build
                SET status = 'FAILED',
                    is_active = false,
                    error_type = ?,
                    error_message = ?,
                    completed_at = CURRENT_TIMESTAMP,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND is_active = false
                  AND status = 'BUILDING'
                """, StringUtils.defaultString(errorType), StringUtils.defaultString(errorMessage), buildUuid) == 1;
    }

    /**
     * S4-02: Lists non-active {@code BUILDING} artifacts whose owning task no longer
     * holds an unexpired PostgreSQL lease (e.g. after a worker was force-killed mid-build).
     */
    public List<OrphanedBuildingBuild> findOrphanedBuildingBuilds(int limit) {
        return jdbcTemplate.query("""
                SELECT b.uuid, b.kb_uuid, b.kb_item_uuid, b.index_type
                FROM adi_knowledge_base_index_build b
                WHERE b.status = 'BUILDING'
                  AND b.is_active = false
                  AND b.is_deleted = false
                  AND b.index_type IN ('EMBEDDING', 'GRAPH')
                  AND NOT EXISTS (
                      SELECT 1
                      FROM adi_knowledge_base_index_task t
                      WHERE t.artifact_build_uuid = b.uuid
                        AND t.status = 'RUNNING'
                        AND t.lease_expires_at IS NOT NULL
                        AND t.lease_expires_at > CURRENT_TIMESTAMP
                  )
                ORDER BY b.started_at ASC NULLS FIRST, b.id ASC
                LIMIT ?
                """,
                (rs, rowNum) -> new OrphanedBuildingBuild(
                        rs.getString("uuid"),
                        rs.getString("kb_uuid"),
                        rs.getString("kb_item_uuid"),
                        IndexTaskType.valueOf(rs.getString("index_type"))),
                Math.max(1, limit));
    }

    /**
     * Marks a task's {@code artifact_build_uuid} early (right before external writes)
     * so lease recovery / debugging can always trace temporary artifacts.
     */
    public boolean recordArtifactBuildUuid(String taskUuid, String workerId, long claimEpoch, String buildUuid) {
        int updated = jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_task
                SET artifact_build_uuid = ?,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                  AND status = 'RUNNING'
                  AND worker_id = ?
                  AND claim_epoch = ?
                  AND lease_expires_at > CURRENT_TIMESTAMP
                """, StringUtils.defaultString(buildUuid), taskUuid, workerId, claimEpoch);
        return updated == 1;
    }

    /**
     * Reconciles batch terminal counters and returns a route-profile completion
     * signal once (and only once) when all tasks in the batch reach a terminal state.
     */
    public Optional<RouteProfileSignal> reconcileBatchCompletion(String batchUuid) {
        if (StringUtils.isBlank(batchUuid)) {
            return Optional.empty();
        }
        List<PersistentIndexBatch> locked = jdbcTemplate.query("""
                SELECT * FROM adi_knowledge_base_index_batch
                WHERE uuid = ?
                FOR UPDATE
                """, BATCH_MAPPER, batchUuid);
        if (locked.isEmpty()) {
            return Optional.empty();
        }
        PersistentIndexBatch batch = locked.get(0);
        var counts = jdbcTemplate.queryForMap("""
                SELECT
                    COUNT(*) FILTER (WHERE status IN ('PENDING', 'RUNNING', 'RETRY_WAIT')) AS active_cnt,
                    COUNT(*) FILTER (WHERE status = 'SUCCEEDED') AS succeeded_cnt,
                    COUNT(*) FILTER (WHERE status = 'FAILED') AS failed_cnt,
                    COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancelled_cnt
                FROM adi_knowledge_base_index_task
                WHERE batch_uuid = ?
                """, batchUuid);
        int active = ((Number) counts.get("active_cnt")).intValue();
        int succeeded = ((Number) counts.get("succeeded_cnt")).intValue();
        int failed = ((Number) counts.get("failed_cnt")).intValue();
        int cancelled = ((Number) counts.get("cancelled_cnt")).intValue();

        IndexBatchStatus nextStatus = batch.status();
        boolean shouldSignalProfile = false;
        if (batch.submissionFinished() && active == 0) {
            if (succeeded > 0 && failed == 0) {
                nextStatus = IndexBatchStatus.COMPLETED;
            } else if (succeeded > 0 && failed > 0) {
                nextStatus = IndexBatchStatus.PARTIAL_FAILED;
            } else if (failed > 0) {
                nextStatus = IndexBatchStatus.FAILED;
            } else {
                nextStatus = IndexBatchStatus.CANCELLED;
            }
            if (batch.routeProfileGeneration() > 0 && !batch.routeProfileSignaled()) {
                shouldSignalProfile = true;
            }
        }

        jdbcTemplate.update("""
                UPDATE adi_knowledge_base_index_batch
                SET status = ?,
                    completed_task_count = ?,
                    failed_task_count = ?,
                    cancelled_task_count = ?,
                    route_profile_signaled = CASE WHEN ? THEN true ELSE route_profile_signaled END,
                    update_time = CURRENT_TIMESTAMP
                WHERE uuid = ?
                """, nextStatus.name(), succeeded, failed, cancelled, shouldSignalProfile, batchUuid);

        if (shouldSignalProfile) {
            return Optional.of(new RouteProfileSignal(batch.kbUuid(), batch.routeProfileGeneration()));
        }
        return Optional.empty();
    }

    public record RouteProfileSignal(String kbUuid, long generation) {
    }

    public record OrphanedBuildingBuild(String buildUuid, String kbUuid, String kbItemUuid, IndexTaskType indexType) {
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }
}
