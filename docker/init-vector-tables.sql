-- Default Compose embedding model: local:bge-small-zh-v1.5 (512 dimensions).
-- Run this as the database migration owner before 051_split_service_db_roles.sql
-- so the least-privilege KB/worker roles receive grants on the table.
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS adi_knowledge_base_embedding_bge_512 (
    embedding_id UUID PRIMARY KEY,
    embedding vector(512),
    text TEXT NULL,
    metadata JSON NULL
);
