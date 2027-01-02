-- ============================================================
-- Initial Data: seed data inserts (post-R5 unified ArgusGate schema)
-- ============================================================

-- Admin bootstrap: no default credentials are embedded. In the same psql session, set:
--   SET zhimesh.admin_email = 'admin@example.com';
--   SET zhimesh.admin_password_hash = '$2a$12$...';  -- BCrypt $2a$ cost 10-16
--   \i server/db_migration/all_dml.sql
DO $bootstrap$
BEGIN
    IF coalesce(current_setting('zhimesh.admin_password_hash', true), '') !~ '^\$2a\$(1[0-6])\$[./A-Za-z0-9]{53}$'
        OR coalesce(current_setting('zhimesh.admin_email', true), '') !~ '^[^[:space:]@]+@[^[:space:]@]+$' THEN
        RAISE EXCEPTION 'Set zhimesh.admin_email and zhimesh.admin_password_hash (BCrypt 2a cost 10-16) in this session before all_dml.sql';
    END IF;
END
$bootstrap$;

INSERT INTO adi_user (name, password, uuid, email, avatar, user_status, is_admin)
VALUES ('Admin', current_setting('zhimesh.admin_password_hash'),
        replace(gen_random_uuid()::text, '-', ''), current_setting('zhimesh.admin_email'),
        '/avatars/users/avatar-' || lpad(((floor(random() * 13) + 1)::integer)::text, 2, '0') || '.png',
        2, true);

-- 系统配置
INSERT INTO adi_sys_config (name, value)
VALUES ('google_setting',
        '{"url":"https://www.googleapis.com/customsearch/v1","key":"","cx":""}');
INSERT INTO adi_sys_config (name, value)
VALUES ('request_text_rate_limit', '{"times":24,"minutes":3}');
INSERT INTO adi_sys_config (name, value)
VALUES ('request_image_rate_limit', '{"times":6,"minutes":3}');
INSERT INTO adi_sys_config (name, value)
VALUES ('character_max_num', '50');
INSERT INTO adi_sys_config (name, value)
VALUES ('quota_by_token_daily', '10000');
INSERT INTO adi_sys_config (name, value)
VALUES ('quota_by_token_monthly', '200000');
INSERT INTO adi_sys_config (name, value)
VALUES ('quota_by_request_daily', '150');
INSERT INTO adi_sys_config (name, value)
VALUES ('quota_by_request_monthly', '3000');
INSERT INTO adi_sys_config (name, value)
VALUES ('quota_by_image_daily', '30');
INSERT INTO adi_sys_config (name, value)
VALUES ('quota_by_image_monthly', '300');
INSERT INTO adi_sys_config (name, value)
VALUES ('quota_by_qa_ask_daily', '50');
INSERT INTO adi_sys_config (name, value)
VALUES ('quota_by_qa_item_monthly', '100');

-- 文件存储位置，本地开发默认存储到本地；生产默认策略应切换为 OSS(2) 并单独配置凭据
-- store_location: 1表示存储到本地,2表示存储到阿里云oss
INSERT INTO adi_sys_config (name, value)
VALUES ('storage_location', '1');
INSERT INTO adi_sys_config (name, value)
VALUES ('storage_location_ali_oss', '{"access_key_id":"","access_key_secret":"","endpoint":"","bucket_name":""}');

-- 场景默认模型路由（管理端配置具体启用后的模型 ID；null 表示按 sort_order 回退至首个健康启用模型）
INSERT INTO adi_sys_config (name, value)
VALUES ('default_models',
        '{"chat_model_id":null,"kb_ingest_model_id":null,"intent_router_model_id":null,"rerank_model_id":null,"image_gen_model_id":null}');

-- 统一模型网关通道（ArgusGate）：API Key 留空，部署后在管理端配置并自动 AES 加密入库，
-- 或通过「从网关同步模型」一键导入授权模型目录。
INSERT INTO adi_model_platform (name, title, base_url, api_key, is_enable, is_proxy_enable, config, remark)
VALUES ('argusgate',
        'ArgusGate',
        'http://127.0.0.1:8080/v1',
        '',
        true,
        false,
        '{"gateway_kind":"argusgate","models_path":"/models","max_retries":0,"trace_child_prefix":"llm_","timeout_seconds":120,"custom_headers":{}}'::jsonb,
        'Unified ArgusGate model routing gateway');

-- 示例模型目录（默认全部禁用，部署后可通过网关同步或在管理端按需启用）
INSERT INTO adi_ai_model (platform_id, name, title, type, capabilities, spec, source, is_free, is_enable, sort_order, remark)
VALUES ((SELECT id FROM adi_model_platform WHERE name = 'argusgate'),
        'gpt-5.4-mini',
        'GPT-5.4 Mini',
        'chat',
        '{"input_modalities":["text","image"],"output_modalities":["text"],"context_window":272000,"max_output_tokens":16384,"tool_calling":true,"structured_output":["json_object","json_schema"],"web_search":false,"thinking":{"mode":"OPTIONAL","supported_efforts":["low","medium","high"],"default_effort":"off","compatible_with_tools":true}}'::jsonb,
        '{}'::jsonb,
        'MANUAL',
        false,
        false,
        10,
        'Default general-purpose multimodal chat model routed through ArgusGate');

INSERT INTO adi_ai_model (platform_id, name, title, type, capabilities, spec, source, is_free, is_enable, sort_order, remark)
VALUES ((SELECT id FROM adi_model_platform WHERE name = 'argusgate'),
        'text-embedding-3-small',
        'Text Embedding 3 Small',
        'embedding',
        '{"input_modalities":["text"],"output_modalities":["text"],"context_window":8191,"max_output_tokens":0,"tool_calling":false,"structured_output":[],"web_search":false,"thinking":{"mode":"NONE","supported_efforts":[],"default_effort":"off","compatible_with_tools":true}}'::jsonb,
        '{"dimension":1536}'::jsonb,
        'MANUAL',
        false,
        false,
        20,
        'Remote embedding model routed through ArgusGate /v1/embeddings');

INSERT INTO adi_ai_model (platform_id, name, title, type, capabilities, spec, source, is_free, is_enable, sort_order, remark)
VALUES ((SELECT id FROM adi_model_platform WHERE name = 'argusgate'),
        'bge-reranker-v2-m3',
        'BGE Reranker v2 M3',
        'rerank',
        '{"input_modalities":["text"],"output_modalities":["text"],"context_window":8192,"max_output_tokens":0,"tool_calling":false,"structured_output":[],"web_search":false,"thinking":{"mode":"NONE","supported_efforts":[],"default_effort":"off","compatible_with_tools":true}}'::jsonb,
        '{}'::jsonb,
        'MANUAL',
        false,
        false,
        30,
        'Remote reranker model routed through ArgusGate /v1/rerank');

INSERT INTO adi_ai_model (platform_id, name, title, type, capabilities, spec, source, is_free, is_enable, sort_order, remark)
VALUES ((SELECT id FROM adi_model_platform WHERE name = 'argusgate'),
        'gpt-image-1',
        'GPT Image 1',
        'image_gen',
        '{"input_modalities":["text"],"output_modalities":["image"],"context_window":0,"max_output_tokens":0,"tool_calling":false,"structured_output":[],"web_search":false,"thinking":{"mode":"NONE","supported_efforts":[],"default_effort":"off","compatible_with_tools":true}}'::jsonb,
        '{"max_images":4,"sizes":[{"value":"1024x1024","label":"1024×1024"},{"value":"1024x1536","label":"1024×1536"},{"value":"1536x1024","label":"1536×1024"}]}'::jsonb,
        'MANUAL',
        false,
        false,
        40,
        'Image generation model routed through ArgusGate /v1/images/generations');
