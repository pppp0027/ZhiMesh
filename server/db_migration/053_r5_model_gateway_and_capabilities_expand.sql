-- R5-C Phase 1 (Expand + Backfill): non-destructive schema expansion for unified
-- ArgusGate model gateway, structured capabilities/spec JSONB, reasoning effort,
-- and model-level billing/observability fields.
--
-- Safe to run repeatedly (idempotent) before cutover; drops NO legacy columns/tables.
-- After verifying application behavior and running the AES API-key encryption tool,
-- run 054_r5_drop_legacy_model_voice_and_openrouter.sql to remove legacy columns/tables.

BEGIN;

-- ============================================================
-- 1. adi_model_platform: gateway channel metadata & constraints
-- ============================================================
ALTER TABLE adi_model_platform
    ALTER COLUMN name TYPE varchar(64),
    ALTER COLUMN name DROP DEFAULT,
    ALTER COLUMN title TYPE varchar(100),
    ALTER COLUMN base_url TYPE varchar(255),
    ALTER COLUMN api_key TYPE varchar(512),
    ADD COLUMN IF NOT EXISTS is_enable boolean DEFAULT true NOT NULL,
    ADD COLUMN IF NOT EXISTS config jsonb DEFAULT '{}'::jsonb NOT NULL;

UPDATE adi_model_platform
SET config = jsonb_build_object(
        'gateway_kind', 'argusgate',
        'models_path', '/models',
        'max_retries', 0,
        'trace_child_prefix', 'llm_',
        'timeout_seconds', 120,
        'custom_headers', '{}'::jsonb
    )
WHERE lower(btrim(name)) = 'argusgate'
  AND config = '{}'::jsonb;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_model_platform'::regclass
          AND conname = 'uk_model_platform_name'
    ) THEN
        ALTER TABLE adi_model_platform
            ADD CONSTRAINT uk_model_platform_name UNIQUE (name);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_model_platform'::regclass
          AND conname = 'ck_model_platform_name_not_empty'
    ) THEN
        ALTER TABLE adi_model_platform
            ADD CONSTRAINT ck_model_platform_name_not_empty CHECK (length(btrim(name)) > 0);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_model_platform'::regclass
          AND conname = 'ck_model_platform_config_object'
    ) THEN
        ALTER TABLE adi_model_platform
            ADD CONSTRAINT ck_model_platform_config_object CHECK (jsonb_typeof(config) = 'object');
    END IF;
END $$;

COMMENT ON TABLE adi_model_platform IS 'Model gateway channel configuration (unified OpenAI-compatible / ArgusGate routing)';
COMMENT ON COLUMN adi_model_platform.name IS 'Unique gateway channel identifier, e.g. argusgate';
COMMENT ON COLUMN adi_model_platform.title IS 'Human-readable channel display name';
COMMENT ON COLUMN adi_model_platform.base_url IS 'Gateway API base URL (e.g. http://argusgate:8080/v1)';
COMMENT ON COLUMN adi_model_platform.api_key IS 'AES-encrypted gateway API key (enc:v1:... prefix); never returned in plaintext';
COMMENT ON COLUMN adi_model_platform.is_enable IS 'Whether this gateway channel is active; disabling hides all models under it';
COMMENT ON COLUMN adi_model_platform.is_proxy_enable IS 'Whether to route requests through global zhimesh.proxy';
COMMENT ON COLUMN adi_model_platform.config IS 'Structured gateway channel config JSON (gateway_kind, models_path, max_retries, trace_child_prefix, timeout_seconds, custom_headers)';
COMMENT ON COLUMN adi_model_platform.remark IS 'Additional remarks about the gateway channel';

-- ============================================================
-- 2. adi_ai_model: platform_id FK, capabilities/spec JSONB, source, sort_order
-- ============================================================
UPDATE adi_ai_model SET remark = '' WHERE remark IS NULL;

ALTER TABLE adi_ai_model
    ALTER COLUMN name DROP DEFAULT,
    ALTER COLUMN type TYPE varchar(32),
    ALTER COLUMN type SET DEFAULT 'chat',
    ALTER COLUMN remark SET DEFAULT '',
    ALTER COLUMN remark SET NOT NULL,
    ADD COLUMN IF NOT EXISTS platform_id bigint,
    ADD COLUMN IF NOT EXISTS capabilities jsonb DEFAULT '{}'::jsonb NOT NULL,
    ADD COLUMN IF NOT EXISTS spec jsonb DEFAULT '{}'::jsonb NOT NULL,
    ADD COLUMN IF NOT EXISTS source varchar(16) DEFAULT 'MANUAL' NOT NULL,
    ADD COLUMN IF NOT EXISTS sort_order integer DEFAULT 0 NOT NULL;

-- Backfill platform_id, normalized type, capabilities, and spec from legacy columns
-- only when those legacy columns are still present (keeps 053 idempotent even after 054).
DO $$
DECLARE
    has_legacy_platform boolean;
    has_legacy_caps boolean;
    has_legacy_props boolean;
BEGIN
    SELECT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'adi_ai_model' AND column_name = 'platform'
    ) INTO has_legacy_platform;

    SELECT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'adi_ai_model' AND column_name = 'is_reasoner'
    ) INTO has_legacy_caps;

    SELECT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'adi_ai_model' AND column_name = 'properties'
    ) INTO has_legacy_props;

    IF has_legacy_platform THEN
        -- Ensure every referenced platform string has a parent row in adi_model_platform
        -- so platform_id backfill and FK creation never fail on orphaned legacy rows.
        INSERT INTO adi_model_platform (name, title, base_url, api_key, is_enable, remark)
        SELECT DISTINCT m.platform, m.platform, '', '', false, 'Auto-created during R5-053 migration backfill'
        FROM adi_ai_model m
        WHERE m.platform IS NOT NULL
          AND length(btrim(m.platform)) > 0
          AND NOT EXISTS (
              SELECT 1 FROM adi_model_platform p WHERE p.name = m.platform
          )
        ON CONFLICT (name) DO NOTHING;

        UPDATE adi_ai_model m
        SET platform_id = p.id
        FROM adi_model_platform p
        WHERE m.platform_id IS NULL
          AND p.name = m.platform;
    END IF;

    IF has_legacy_caps THEN
        UPDATE adi_ai_model
        SET capabilities = jsonb_build_object(
                'input_modalities', (
                    SELECT COALESCE(jsonb_agg(DISTINCT mod_val ORDER BY mod_val), '["text"]'::jsonb)
                    FROM (
                        SELECT lower(btrim(tok)) AS mod_val
                        FROM unnest(string_to_array(COALESCE(NULLIF(btrim(input_types), ''), 'text'), ',')) AS tok
                        WHERE lower(btrim(tok)) IN ('text', 'image')
                        UNION ALL
                        SELECT 'image' WHERE lower(btrim(type)) = 'vision'
                        UNION ALL
                        SELECT 'text' WHERE lower(btrim(type)) IN ('text', 'vision', 'chat', 'embedding', 'rerank', 'image', 'image_gen')
                    ) mods
                ),
                'output_modalities', CASE
                    WHEN lower(btrim(type)) IN ('image', 'image_gen') THEN '["image"]'::jsonb
                    ELSE '["text"]'::jsonb
                END,
                'context_window', GREATEST(COALESCE(max_input_tokens, 0), 0),
                'max_output_tokens', 0,
                'tool_calling', lower(btrim(type)) IN ('text', 'vision', 'chat'),
                'structured_output', (
                    SELECT COALESCE(jsonb_agg(DISTINCT fmt_val ORDER BY fmt_val), '[]'::jsonb)
                    FROM (
                        SELECT lower(btrim(tok)) AS fmt_val
                        FROM unnest(string_to_array(COALESCE(response_format_types, ''), ',')) AS tok
                        WHERE lower(btrim(tok)) IN ('json_object', 'json_schema')
                    ) fmts
                ),
                'web_search', COALESCE(is_support_web_search, false),
                'thinking', CASE
                    WHEN COALESCE(is_reasoner, false) = false THEN
                        jsonb_build_object(
                            'mode', 'NONE',
                            'supported_efforts', '[]'::jsonb,
                            'default_effort', 'none',
                            'compatible_with_tools', true
                        )
                    WHEN COALESCE(is_thinking_closable, false) = true THEN
                        jsonb_build_object(
                            'mode', 'OPTIONAL',
                            'supported_efforts', '["low", "medium", "high"]'::jsonb,
                            'default_effort', CASE WHEN COALESCE(is_default_close_thinking, false) THEN 'none' ELSE 'medium' END,
                            'compatible_with_tools', CASE WHEN lower(btrim(COALESCE(platform, ''))) = 'deepseek' THEN false ELSE true END
                        )
                    ELSE
                        jsonb_build_object(
                            'mode', 'ALWAYS_ON',
                            'supported_efforts', '["low", "medium", "high"]'::jsonb,
                            'default_effort', 'medium',
                            'compatible_with_tools', CASE WHEN lower(btrim(COALESCE(platform, ''))) = 'deepseek' THEN false ELSE true END
                        )
                END
            )
        WHERE capabilities = '{}'::jsonb
          AND lower(btrim(type)) NOT IN ('asr', 'tts');
    END IF;

    IF has_legacy_props THEN
        UPDATE adi_ai_model
        SET spec = (
            SELECT COALESCE(jsonb_object_agg(kv.key, kv.value), '{}'::jsonb)
            FROM jsonb_each(COALESCE(properties, '{}'::jsonb)) AS kv(key, value)
            WHERE kv.key IN ('dimension', 'max_images', 'sizes', 'image_sizes')
        )
        WHERE spec = '{}'::jsonb
          AND properties IS NOT NULL
          AND properties <> '{}'::jsonb
          AND lower(btrim(type)) NOT IN ('asr', 'tts');
    END IF;
END $$;

-- Normalize active endpoint types (merge vision -> chat, text -> chat, image -> image_gen).
-- Legacy asr/tts rows are left untouched here and removed in 054.
UPDATE adi_ai_model
SET type = 'chat'
WHERE lower(btrim(type)) IN ('text', 'vision');

UPDATE adi_ai_model
SET type = 'image_gen'
WHERE lower(btrim(type)) = 'image';

-- Normalize any pre-existing default_effort='off' JSONB rows to the unified protocol value 'none'.
UPDATE adi_ai_model
SET capabilities = jsonb_set(capabilities, '{thinking,default_effort}', '"none"'::jsonb, false)
WHERE capabilities #>> '{thinking,default_effort}' = 'off';

-- Normalize legacy spec.image_sizes -> spec.sizes and flatten [{"value":"1024x1024",...}] to ["1024x1024"]
-- so spec.sizes strictly matches ArgusGate LlmModel.Spec string array contract (WxH).
UPDATE adi_ai_model
SET spec = (spec - 'image_sizes') || jsonb_build_object('sizes', spec -> 'image_sizes')
WHERE spec ? 'image_sizes'
  AND NOT (spec ? 'sizes');

UPDATE adi_ai_model
SET spec = spec - 'image_sizes'
WHERE spec ? 'image_sizes';

UPDATE adi_ai_model
SET spec = jsonb_set(
    spec,
    '{sizes}',
    COALESCE((
        SELECT jsonb_agg(size_val ORDER BY ord)
        FROM (
            SELECT CASE
                       WHEN jsonb_typeof(elem) = 'string' THEN elem #>> '{}'
                       WHEN jsonb_typeof(elem) = 'object' THEN elem ->> 'value'
                       ELSE NULL
                   END AS size_val,
                   ord
            FROM jsonb_array_elements(spec -> 'sizes') WITH ORDINALITY AS t(elem, ord)
        ) extracted
        WHERE size_val ~ '^[0-9]{2,5}x[0-9]{2,5}$'
    ), '[]'::jsonb),
    false
)
WHERE spec ? 'sizes'
  AND jsonb_typeof(spec -> 'sizes') = 'array';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_ai_model'::regclass
          AND conname = 'fk_ai_model_platform'
    ) THEN
        ALTER TABLE adi_ai_model
            ADD CONSTRAINT fk_ai_model_platform
            FOREIGN KEY (platform_id) REFERENCES adi_model_platform (id);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_ai_model'::regclass
          AND conname = 'uk_ai_model_platform_id_name'
    ) THEN
        ALTER TABLE adi_ai_model
            ADD CONSTRAINT uk_ai_model_platform_id_name UNIQUE (platform_id, name);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_ai_model'::regclass
          AND conname = 'ck_ai_model_name_not_empty'
    ) THEN
        ALTER TABLE adi_ai_model
            ADD CONSTRAINT ck_ai_model_name_not_empty CHECK (length(btrim(name)) > 0);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_ai_model'::regclass
          AND conname = 'ck_ai_model_source'
    ) THEN
        ALTER TABLE adi_ai_model
            ADD CONSTRAINT ck_ai_model_source CHECK (source IN ('MANUAL', 'GATEWAY_SYNC'));
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_ai_model'::regclass
          AND conname = 'ck_ai_model_capabilities_object'
    ) THEN
        ALTER TABLE adi_ai_model
            ADD CONSTRAINT ck_ai_model_capabilities_object CHECK (jsonb_typeof(capabilities) = 'object');
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_ai_model'::regclass
          AND conname = 'ck_ai_model_spec_object'
    ) THEN
        ALTER TABLE adi_ai_model
            ADD CONSTRAINT ck_ai_model_spec_object CHECK (jsonb_typeof(spec) = 'object');
    END IF;
END $$;

CREATE INDEX IF NOT EXISTS idx_ai_model_type_enable_sort
    ON adi_ai_model (type, is_enable, sort_order, id);

COMMENT ON COLUMN adi_ai_model.platform_id IS 'Owning gateway channel ID (references adi_model_platform.id)';
COMMENT ON COLUMN adi_ai_model.type IS 'Endpoint type: chat, embedding, rerank, image_gen';
COMMENT ON COLUMN adi_ai_model.capabilities IS 'Structured capability contract JSON (input_modalities, output_modalities, context_window, max_output_tokens, tool_calling, structured_output, web_search, thinking)';
COMMENT ON COLUMN adi_ai_model.spec IS 'Endpoint-specific specs JSON (e.g. {"dimension":1536} for embedding, {"max_images":4,"sizes":[...]} for image_gen)';
COMMENT ON COLUMN adi_ai_model.source IS 'Catalog entry origin: MANUAL or GATEWAY_SYNC';
COMMENT ON COLUMN adi_ai_model.sort_order IS 'Display and fallback ordering priority (ascending)';

-- ============================================================
-- 3. adi_sys_config: widen value to text for structured JSON configs (default_models)
-- ============================================================
ALTER TABLE adi_sys_config
    ALTER COLUMN value TYPE text;

-- ============================================================
-- 4. adi_character_message & adi_llm_call_record: reasoning effort & model-level metrics
-- ============================================================
ALTER TABLE adi_character_message
    ADD COLUMN IF NOT EXISTS reasoning_effort varchar(16) DEFAULT '' NOT NULL;

UPDATE adi_character_message
SET reasoning_effort = 'none'
WHERE reasoning_effort = 'off';

ALTER TABLE adi_llm_call_record
    ADD COLUMN IF NOT EXISTS ai_model_id bigint DEFAULT 0 NOT NULL,
    ADD COLUMN IF NOT EXISTS reasoning_effort varchar(16) DEFAULT '' NOT NULL,
    ADD COLUMN IF NOT EXISTS reasoning_tokens integer DEFAULT 0 NOT NULL;

UPDATE adi_llm_call_record
SET reasoning_effort = 'none'
WHERE reasoning_effort = 'off';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_character_message'::regclass
          AND conname = 'ck_character_message_reasoning_effort'
    ) THEN
        ALTER TABLE adi_character_message
            ADD CONSTRAINT ck_character_message_reasoning_effort
            CHECK (reasoning_effort IN ('', 'none', 'low', 'medium', 'high'));
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_llm_call_record'::regclass
          AND conname = 'ck_llm_call_record_reasoning_effort'
    ) THEN
        ALTER TABLE adi_llm_call_record
            ADD CONSTRAINT ck_llm_call_record_reasoning_effort
            CHECK (reasoning_effort IN ('', 'none', 'low', 'medium', 'high'));
    END IF;
END $$;

COMMENT ON COLUMN adi_character_message.reasoning_effort IS 'Effective reasoning effort for assistant messages: "", none, low, medium, high';
COMMENT ON COLUMN adi_llm_call_record.ai_model_id IS 'adi_ai_model.id at call time (0 for legacy rows)';
COMMENT ON COLUMN adi_llm_call_record.reasoning_effort IS 'Effective reasoning effort sent upstream: "", none, low, medium, high';
COMMENT ON COLUMN adi_llm_call_record.reasoning_tokens IS 'Reasoning/thinking token count reported by upstream gateway';

COMMIT;
