-- Desensitized pre-049 (schema 048) legacy database fixture for S6-03 upgrade drill.
-- Only for a fresh, isolated S6 test PostgreSQL instance. Zero real credentials.
\set ON_ERROR_STOP on
\i /sql/all_ddl.sql
\getenv pass S6_PASS_HASH
\getenv admin_email S6_ADMIN_EMAIL
SET zhimesh.admin_email = :'admin_email';
SET zhimesh.admin_password_hash = :'pass';
\i /sql/all_dml.sql
\i /sql/all_dml_cn.sql

-- Roll schema back to pre-049 (048) state so upgrade drill exercises 049 -> 050 -> vector -> 051.
DROP TABLE IF EXISTS adi_knowledge_base_index_task CASCADE;
DROP TABLE IF EXISTS adi_knowledge_base_index_batch CASCADE;
DROP TABLE IF EXISTS adi_knowledge_base_graph_lock CASCADE;

-- Seed legacy business users (owner + team member).
INSERT INTO adi_user(name, password, uuid, email, user_status, is_admin)
VALUES
    ('LegacyOwner', :'pass', '11111111111111111111111111111101', 'legacy_owner@s6.invalid', 2, false),
    ('LegacyMember', :'pass', '11111111111111111111111111111102', 'legacy_member@s6.invalid', 2, false);

INSERT INTO adi_character(uuid, user_id, is_agentic)
SELECT '22222222222222222222222222222201', id, false FROM adi_user WHERE email = 'legacy_owner@s6.invalid';
INSERT INTO adi_character(uuid, user_id, is_agentic)
SELECT '22222222222222222222222222222202', id, false FROM adi_user WHERE email = 'legacy_member@s6.invalid';

-- Seed legacy team & membership.
INSERT INTO adi_team(uuid, name, remark, creator_id)
SELECT '33333333333333333333333333333301', 'Legacy-S6-Team', 'Desensitized legacy team fixture', id
FROM adi_user WHERE email = 'legacy_owner@s6.invalid';

INSERT INTO adi_team_member(team_id, user_id, role)
SELECT t.id, u.id, 'OWNER'
FROM adi_team t, adi_user u
WHERE t.uuid = '33333333333333333333333333333301' AND u.email = 'legacy_owner@s6.invalid';

INSERT INTO adi_team_member(team_id, user_id, role)
SELECT t.id, u.id, 'CONTRIBUTOR'
FROM adi_team t, adi_user u
WHERE t.uuid = '33333333333333333333333333333301' AND u.email = 'legacy_member@s6.invalid';

-- Seed stub platform & model.
UPDATE adi_ai_model SET is_enable = false;
INSERT INTO adi_model_platform(name, base_url, api_key, is_openai_api_compatible)
VALUES ('stub', 'http://stub:8000/v1', gen_random_uuid()::text, true);
INSERT INTO adi_ai_model(name, platform, is_enable, is_free, max_input_tokens)
VALUES ('s6-chat', 'stub', true, true, 8192);

-- Seed legacy conversations & messages.
INSERT INTO adi_conversation(uuid, user_id, character_id, title, status, is_default)
SELECT '44444444444444444444444444444401', u.id, c.id, 'Legacy-Chat-1', 1, true
FROM adi_user u JOIN adi_character c ON c.user_id = u.id
WHERE u.email = 'legacy_owner@s6.invalid';

INSERT INTO adi_character_message(
    uuid, character_id, character_uuid, conversation_id, conversation_uuid,
    user_id, ai_model_id, message_role, remark, processed_remark
)
SELECT
    '55555555555555555555555555555501', c.id, c.uuid, conv.id, conv.uuid,
    u.id, m.id, 1, 'Legacy question before upgrade', 'Legacy question before upgrade'
FROM adi_user u
JOIN adi_character c ON c.user_id = u.id
JOIN adi_conversation conv ON conv.user_id = u.id
JOIN adi_ai_model m ON m.name = 's6-chat'
WHERE u.email = 'legacy_owner@s6.invalid';

INSERT INTO adi_character_message(
    uuid, character_id, character_uuid, conversation_id, conversation_uuid,
    user_id, ai_model_id, message_role, remark, processed_remark
)
SELECT
    '55555555555555555555555555555502', c.id, c.uuid, conv.id, conv.uuid,
    u.id, m.id, 2, 'Legacy answer preserved across upgrade', 'Legacy answer preserved across upgrade'
FROM adi_user u
JOIN adi_character c ON c.user_id = u.id
JOIN adi_conversation conv ON conv.user_id = u.id
JOIN adi_ai_model m ON m.name = 's6-chat'
WHERE u.email = 'legacy_owner@s6.invalid';

-- Seed legacy personal & team knowledge bases and documents.
INSERT INTO adi_knowledge_base(
    uuid, title, remark, owner_type, owner_id, owner_uuid, owner_name, team_id,
    is_strict, ingest_token_estimator, is_enabled
)
SELECT
    '66666666666666666666666666666601', 'Legacy-Personal-KB', 'Pre-049 personal KB',
    'PERSONAL', u.id, u.uuid, u.name, 0, false, 'openai', true
FROM adi_user u WHERE u.email = 'legacy_owner@s6.invalid';

INSERT INTO adi_knowledge_base(
    uuid, title, remark, owner_type, owner_id, owner_uuid, owner_name, team_id,
    is_strict, ingest_token_estimator, is_enabled
)
SELECT
    '66666666666666666666666666666602', 'Legacy-Team-KB', 'Pre-049 team KB',
    'TEAM', u.id, u.uuid, u.name, t.id, false, 'openai', true
FROM adi_user u, adi_team t
WHERE u.email = 'legacy_owner@s6.invalid' AND t.uuid = '33333333333333333333333333333301';

INSERT INTO adi_knowledge_base_item(uuid, kb_id, kb_uuid, title, brief, remark, embedding_status, fulltext_status)
SELECT
    '77777777777777777777777777777701', kb.id, kb.uuid,
    'legacy-doc-1.txt', 'Legacy personal doc',
    'The pre-upgrade legacy observatory archive code is S6_UPGRADE_77.', 1, 1
FROM adi_knowledge_base kb WHERE kb.uuid = '66666666666666666666666666666601';

INSERT INTO adi_knowledge_base_item(uuid, kb_id, kb_uuid, title, brief, remark, embedding_status, fulltext_status)
SELECT
    '77777777777777777777777777777702', kb.id, kb.uuid,
    'legacy-team-doc-1.txt', 'Legacy team doc',
    'The pre-upgrade legacy team archive code is S6_UPGRADE_77.', 1, 1
FROM adi_knowledge_base kb WHERE kb.uuid = '66666666666666666666666666666602';

-- Seed legacy KB QA record and LLM cost record.
INSERT INTO adi_knowledge_base_qa(uuid, kb_id, kb_uuid, question, prompt, answer, user_id, ai_model_id)
SELECT
    '88888888888888888888888888888801', kb.id, kb.uuid,
    'What is the legacy code?', 'prompt', 'S6_UPGRADE_77', u.id, m.id
FROM adi_knowledge_base kb, adi_user u, adi_ai_model m
WHERE kb.uuid = '66666666666666666666666666666601'
  AND u.email = 'legacy_owner@s6.invalid'
  AND m.name = 's6-chat';

INSERT INTO adi_llm_call_record(uuid, source_type, source_id, user_id, model_platform, model_name, input_tokens, output_tokens, duration)
SELECT
    '99999999999999999999999999999901', 1, msg.id, u.id, 'stub', 's6-chat', 15, 6, 120
FROM adi_character_message msg, adi_user u
WHERE msg.uuid = '55555555555555555555555555555502' AND u.email = 'legacy_owner@s6.invalid';
