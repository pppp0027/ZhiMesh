-- 049: S3 persistent indexing batches and lease-fenced indexing tasks.
-- Complements adi_knowledge_base_chunk_set and adi_knowledge_base_index_build
-- (which describe chunk snapshots and published/building artifacts) by adding
-- durable execution, retry, lease, claim-epoch fencing, and batch bookkeeping.
-- Idempotent and backward-compatible with existing data.

CREATE TABLE IF NOT EXISTS adi_knowledge_base_index_batch (
    id bigserial PRIMARY KEY,
    uuid varchar(32) NOT NULL,
    kb_id bigint NOT NULL,
    kb_uuid varchar(32) NOT NULL,
    owner_id bigint NOT NULL,
    requested_by_user_id bigint NOT NULL DEFAULT 0,
    requested_by_user_uuid varchar(32) NOT NULL DEFAULT '',
    requested_by_admin boolean NOT NULL DEFAULT false,
    trace_id varchar(64) NOT NULL DEFAULT '',
    index_types varchar(128) NOT NULL DEFAULT '',
    full_kb_rebuild boolean NOT NULL DEFAULT false,
    route_profile_generation bigint NOT NULL DEFAULT 0,
    route_profile_signaled boolean NOT NULL DEFAULT false,
    submission_finished boolean NOT NULL DEFAULT false,
    status varchar(16) NOT NULL,
    expected_task_count integer NOT NULL DEFAULT 0,
    completed_task_count integer NOT NULL DEFAULT 0,
    failed_task_count integer NOT NULL DEFAULT 0,
    cancelled_task_count integer NOT NULL DEFAULT 0,
    create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_kb_index_batch_status CHECK (status IN ('OPEN', 'COMPLETED', 'PARTIAL_FAILED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_kb_index_batch_counts CHECK (
        expected_task_count >= 0
        AND completed_task_count >= 0
        AND failed_task_count >= 0
        AND cancelled_task_count >= 0
    )
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_kb_index_batch_uuid ON adi_knowledge_base_index_batch(uuid);
CREATE INDEX IF NOT EXISTS idx_kb_index_batch_owner_open
    ON adi_knowledge_base_index_batch(owner_id, status) WHERE status = 'OPEN';
CREATE INDEX IF NOT EXISTS idx_kb_index_batch_kb_status
    ON adi_knowledge_base_index_batch(kb_uuid, status, update_time);
DROP TRIGGER IF EXISTS trigger_kb_index_batch_update_time ON adi_knowledge_base_index_batch;
CREATE TRIGGER trigger_kb_index_batch_update_time BEFORE UPDATE ON adi_knowledge_base_index_batch
    FOR EACH ROW EXECUTE PROCEDURE update_modified_column();
COMMENT ON TABLE adi_knowledge_base_index_batch IS 'Persistent knowledge-base indexing batch bookkeeping and route-profile completion coordination';

CREATE TABLE IF NOT EXISTS adi_knowledge_base_index_task (
    id bigserial PRIMARY KEY,
    uuid varchar(32) NOT NULL,
    batch_uuid varchar(32) NOT NULL,
    kb_id bigint NOT NULL,
    kb_uuid varchar(32) NOT NULL,
    owner_id bigint NOT NULL,
    kb_item_id bigint NOT NULL,
    kb_item_uuid varchar(32) NOT NULL,
    target_version varchar(64) NOT NULL,
    rebuild_generation bigint NOT NULL DEFAULT 1,
    index_type varchar(16) NOT NULL,
    config_version varchar(64) NOT NULL,
    idempotency_key varchar(128) NOT NULL DEFAULT '',
    requested_by_user_id bigint NOT NULL DEFAULT 0,
    requested_by_user_uuid varchar(32) NOT NULL DEFAULT '',
    requested_by_admin boolean NOT NULL DEFAULT false,
    trace_id varchar(64) NOT NULL DEFAULT '',
    status varchar(16) NOT NULL,
    attempt integer NOT NULL DEFAULT 0,
    max_attempts integer NOT NULL DEFAULT 3,
    available_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    worker_id varchar(128) NOT NULL DEFAULT '',
    lease_expires_at timestamp,
    claim_epoch bigint NOT NULL DEFAULT 0,
    artifact_build_uuid varchar(32) NOT NULL DEFAULT '',
    error_type varchar(128),
    error_message text,
    started_at timestamp,
    completed_at timestamp,
    create_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_kb_index_task_type CHECK (index_type IN ('EMBEDDING', 'GRAPH', 'FULLTEXT')),
    CONSTRAINT ck_kb_index_task_status CHECK (status IN ('PENDING', 'RUNNING', 'RETRY_WAIT', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_kb_index_task_attempts CHECK (attempt >= 0 AND max_attempts >= 1),
    CONSTRAINT ck_kb_index_task_epoch CHECK (claim_epoch >= 0 AND rebuild_generation >= 1)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_kb_index_task_uuid ON adi_knowledge_base_index_task(uuid);
CREATE UNIQUE INDEX IF NOT EXISTS uk_kb_index_task_active_dedup
    ON adi_knowledge_base_index_task(kb_item_uuid, target_version, index_type, config_version)
    WHERE status IN ('PENDING', 'RUNNING', 'RETRY_WAIT');
CREATE UNIQUE INDEX IF NOT EXISTS uk_kb_index_task_idempotency
    ON adi_knowledge_base_index_task(kb_item_uuid, index_type, idempotency_key)
    WHERE idempotency_key <> '';
CREATE INDEX IF NOT EXISTS idx_kb_index_task_claimable
    ON adi_knowledge_base_index_task(index_type, status, available_at, id)
    WHERE status IN ('PENDING', 'RETRY_WAIT');
CREATE INDEX IF NOT EXISTS idx_kb_index_task_lease_recovery
    ON adi_knowledge_base_index_task(status, lease_expires_at)
    WHERE status = 'RUNNING';
CREATE INDEX IF NOT EXISTS idx_kb_index_task_batch
    ON adi_knowledge_base_index_task(batch_uuid, status);
CREATE INDEX IF NOT EXISTS idx_kb_index_task_owner_active
    ON adi_knowledge_base_index_task(owner_id, status)
    WHERE status IN ('PENDING', 'RUNNING', 'RETRY_WAIT');
DROP TRIGGER IF EXISTS trigger_kb_index_task_update_time ON adi_knowledge_base_index_task;
CREATE TRIGGER trigger_kb_index_task_update_time BEFORE UPDATE ON adi_knowledge_base_index_task
    FOR EACH ROW EXECUTE PROCEDURE update_modified_column();
COMMENT ON TABLE adi_knowledge_base_index_task IS 'Durable lease-fenced indexing tasks for knowledge-base documents (FULLTEXT/EMBEDDING/GRAPH)';
