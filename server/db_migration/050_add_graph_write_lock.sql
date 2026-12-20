-- 050: S3-03 cross-process graph write lock table.
-- Replaces the JVM-local graphIngestSemaphore as the cross-process guard so
-- full-KB graph wipe and single-document incremental graph builds serialize
-- across multiple app / worker instances using PostgreSQL DB time and fencing tokens.
-- Idempotent and backward-compatible.

CREATE TABLE IF NOT EXISTS adi_knowledge_base_graph_lock (
    kb_uuid varchar(32) PRIMARY KEY,
    owner_token varchar(64) NOT NULL,
    lock_mode varchar(16) NOT NULL,
    holder_worker_id varchar(128) NOT NULL DEFAULT '',
    lease_expires_at timestamp NOT NULL,
    fencing_token bigint NOT NULL DEFAULT 1,
    update_time timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_kb_graph_lock_mode CHECK (lock_mode IN ('FULL_WIPE', 'DOC_BUILD')),
    CONSTRAINT ck_kb_graph_lock_fencing CHECK (fencing_token >= 1)
);
CREATE INDEX IF NOT EXISTS idx_kb_graph_lock_expiry
    ON adi_knowledge_base_graph_lock(lease_expires_at);
DROP TRIGGER IF EXISTS trigger_kb_graph_lock_update_time ON adi_knowledge_base_graph_lock;
CREATE TRIGGER trigger_kb_graph_lock_update_time BEFORE UPDATE ON adi_knowledge_base_graph_lock
    FOR EACH ROW EXECUTE PROCEDURE update_modified_column();
COMMENT ON TABLE adi_knowledge_base_graph_lock IS 'Cross-process PostgreSQL lease lock serializing full-KB graph wipes and per-document graph builds';
