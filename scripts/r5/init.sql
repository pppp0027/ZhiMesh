-- Isolated fresh R5 joint-verification database fixture.
\set ON_ERROR_STOP on
\i /sql/all_ddl.sql
\getenv pass S1B_HASH
\getenv admin_email S1B_ADMIN_EMAIL
\getenv r5_gw_key R5_GW_KEY
SET zhimesh.admin_email = :'admin_email';
SET zhimesh.admin_password_hash = :'pass';
\i /sql/all_dml.sql
\i /sql/all_dml_cn.sql
\i /sql/verify_schema.sql

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS adi_knowledge_base_embedding_argusgate_1536 (
    embedding_id UUID PRIMARY KEY,
    embedding vector(1536),
    text TEXT NULL,
    metadata JSON NULL
);

CREATE TABLE IF NOT EXISTS adi_character_memory_embedding_argusgate_1536 (
    embedding_id UUID PRIMARY KEY,
    embedding vector(1536),
    text TEXT NULL,
    metadata JSON NULL
);

CREATE TABLE IF NOT EXISTS adi_character_episodic_memory_embedding_argusgate_1536 (
    embedding_id UUID PRIMARY KEY,
    embedding vector(1536),
    text TEXT NULL,
    metadata JSON NULL
);

\i /sql/051_split_service_db_roles.sql

GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.adi_character_memory_embedding_argusgate_1536 TO zhimesh_core_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.adi_character_episodic_memory_embedding_argusgate_1536 TO zhimesh_core_app;

INSERT INTO adi_user(name, password, uuid, email, user_status, is_admin,
                     quota_by_token_daily, quota_by_token_monthly,
                     quota_by_request_daily, quota_by_request_monthly,
                     quota_by_image_daily, quota_by_image_monthly)
VALUES ('R5User', :'pass', replace(gen_random_uuid()::text, '-', ''), 'user@r5.invalid', 2, false,
        1000000, 10000000, 500, 5000, 50, 500);

INSERT INTO adi_character(uuid, user_id, title, is_agentic)
SELECT replace(gen_random_uuid()::text, '-', ''), id, 'R5 Test Character', false
FROM adi_user WHERE email = 'user@r5.invalid';

-- Configure argusgate gateway channel initially with plaintext key so verify.py can test
-- live migration via POST /admin/model-platform/encrypt-legacy-keys.
UPDATE adi_model_platform
SET base_url = 'http://argusgate:8080/v1',
    api_key = :'r5_gw_key',
    is_enable = true
WHERE name = 'argusgate';

-- Keep only text-embedding-3-small enabled at boot (required by ZHIMESH_EMBEDDING_MODEL=argusgate:text-embedding-3-small),
-- and remove the other seed models so /admin/model-platform/{id}/sync-models proves live sync from ArgusGate /v1/models.
DELETE FROM adi_ai_model WHERE name <> 'text-embedding-3-small';
UPDATE adi_ai_model
SET is_enable = true, is_free = true, source = 'GATEWAY_SYNC'
WHERE name = 'text-embedding-3-small';
