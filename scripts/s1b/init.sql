-- Only for a fresh, isolated S1-B database.
\set ON_ERROR_STOP on
\i /sql/all_ddl.sql
\getenv pass S1B_HASH
\getenv admin_email S1B_ADMIN_EMAIL
SET zhimesh.admin_email = :'admin_email';
SET zhimesh.admin_password_hash = :'pass';
\i /sql/all_dml.sql
\i /sql/all_dml_cn.sql
\i /sql/verify_schema.sql
\i /vector.sql
\i /sql/051_split_service_db_roles.sql

INSERT INTO adi_user(name, password, uuid, email, user_status, is_admin)
VALUES ('S1B', :'pass', replace(gen_random_uuid()::text, '-', ''), 'user@s1b.invalid', 2, false);

INSERT INTO adi_character(uuid, user_id, is_agentic)
SELECT replace(gen_random_uuid()::text, '-', ''), id, false FROM adi_user WHERE email = 'user@s1b.invalid';

UPDATE adi_ai_model SET is_enable = false;
INSERT INTO adi_model_platform(name, base_url, api_key, is_openai_api_compatible)
VALUES ('stub', 'http://stub:8000/v1', gen_random_uuid()::text, true);
INSERT INTO adi_ai_model(name, platform, is_enable, is_free, max_input_tokens)
VALUES ('local-test', 'stub', true, true, 8192);
