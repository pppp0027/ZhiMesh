-- R5-C Phase 2 (Contract / Cleanup): drops legacy flat model capability columns,
-- direct-provider compatibility flag, voice/dead columns on character & messages,
-- legacy voice/vendor sys_config entries, and OpenRouter sync tables.
--
-- Preconditions:
--   1. 053_r5_model_gateway_and_capabilities_expand.sql has been applied.
--   2. Application version R5-C+ is deployed and verified.
--   3. adi_conversation_backfill is intentionally KEPT until CharacterService no longer calls it.
--
-- Safe to run repeatedly (idempotent).

BEGIN;

-- ============================================================
-- 1. Remove legacy ASR/TTS model rows and enforce strict endpoint type constraint
-- ============================================================
DELETE FROM adi_ai_model
WHERE lower(btrim(type)) IN ('asr', 'tts');

-- Ensure platform_id is NOT NULL now that all remaining rows are backfilled.
ALTER TABLE adi_ai_model
    ALTER COLUMN platform_id SET NOT NULL;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conrelid = 'public.adi_ai_model'::regclass
          AND conname = 'ck_ai_model_type'
    ) THEN
        ALTER TABLE adi_ai_model
            ADD CONSTRAINT ck_ai_model_type CHECK (type IN ('chat', 'embedding', 'rerank', 'image_gen'));
    END IF;
END $$;

-- ============================================================
-- 2. Drop legacy columns & obsolete index on adi_ai_model and adi_model_platform
-- ============================================================
DROP INDEX IF EXISTS uk_ai_model_platform_name;

ALTER TABLE adi_ai_model
    DROP COLUMN IF EXISTS platform,
    DROP COLUMN IF EXISTS max_input_tokens,
    DROP COLUMN IF EXISTS input_types,
    DROP COLUMN IF EXISTS properties,
    DROP COLUMN IF EXISTS response_format_types,
    DROP COLUMN IF EXISTS is_support_web_search,
    DROP COLUMN IF EXISTS is_reasoner,
    DROP COLUMN IF EXISTS is_thinking_closable,
    DROP COLUMN IF EXISTS is_default_close_thinking;

ALTER TABLE adi_model_platform
    DROP COLUMN IF EXISTS is_openai_api_compatible;

-- ============================================================
-- 3. Drop dead/voice columns on adi_character and adi_character_message
-- ============================================================
ALTER TABLE adi_character
    DROP COLUMN IF EXISTS understand_context_enable,
    DROP COLUMN IF EXISTS is_enable_thinking,
    DROP COLUMN IF EXISTS answer_content_type,
    DROP COLUMN IF EXISTS is_autoplay_answer,
    DROP COLUMN IF EXISTS audio_config;

ALTER TABLE adi_character_message
    DROP COLUMN IF EXISTS content_type,
    DROP COLUMN IF EXISTS audio_uuid,
    DROP COLUMN IF EXISTS audio_duration;

-- ============================================================
-- 4. Clean retired sys_config keys and disabled legacy image workflow components
-- ============================================================
DELETE FROM adi_sys_config
WHERE name IN (
    'asr_setting',
    'tts_setting',
    'deepseek_setting',
    'openai_setting',
    'dashscope_setting',
    'ollama_setting',
    'siliconflow_setting'
);

DELETE FROM adi_workflow_component
WHERE name IN ('Tongyiwanx', 'OpenAiImage');

-- ============================================================
-- 5. Drop retired OpenRouter sync tables (routing & sync moved to ArgusGate)
-- ============================================================
DROP TABLE IF EXISTS adi_openrouter_model_state;
DROP TABLE IF EXISTS adi_openrouter_sync_run;

COMMIT;
