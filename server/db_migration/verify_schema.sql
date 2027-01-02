-- Read-only schema verification for the current application version.
-- Run after all_ddl.sql or after incremental migrations 001 through 054.

WITH required_tables(table_name) AS (
    VALUES
        ('adi_agent_pending_checkpoint'),
        ('adi_ai_model'),
        ('adi_character'),
        ('adi_character_message'),
        ('adi_character_message_ref_embedding'),
        ('adi_character_message_ref_graph'),
        ('adi_character_message_ref_memory_embedding'),
        ('adi_character_message_ref_bm25'),
        ('adi_character_message_tool_call'),
        ('adi_character_preset'),
        ('adi_character_preset_rel'),
        ('adi_conversation'),
        ('adi_conversation_backfill'),
        ('adi_draw'),
        ('adi_draw_comment'),
        ('adi_draw_star'),
        ('adi_file'),
        ('adi_knowledge_base'),
        ('adi_knowledge_base_bm25_document'),
        ('adi_knowledge_base_bm25_posting'),
        ('adi_knowledge_base_chunk'),
        ('adi_knowledge_base_chunk_set'),
        ('adi_knowledge_base_graph_element_source'),
        ('adi_knowledge_base_graph_lock'),
        ('adi_knowledge_base_graph_release'),
        ('adi_knowledge_base_graph_segment'),
        ('adi_knowledge_base_index_batch'),
        ('adi_knowledge_base_index_build'),
        ('adi_knowledge_base_index_task'),
        ('adi_knowledge_base_item'),
        ('adi_knowledge_base_qa'),
        ('adi_knowledge_base_qa_ref_embedding'),
        ('adi_knowledge_base_qa_ref_graph'),
        ('adi_knowledge_base_route_profile'),
        ('adi_knowledge_base_route_profile_set'),
        ('adi_knowledge_base_star'),
        ('adi_llm_call_record'),
        ('adi_mcp'),
        ('adi_model_platform'),
        ('adi_sys_config'),
        ('adi_team'),
        ('adi_team_member'),
        ('adi_user'),
        ('adi_user_day_cost'),
        ('adi_user_ext_api_key'),
        ('adi_user_mcp'),
        ('adi_workflow'),
        ('adi_workflow_component'),
        ('adi_workflow_edge'),
        ('adi_workflow_node'),
        ('adi_workflow_runtime'),
        ('adi_workflow_runtime_node')
), missing AS (
    SELECT r.table_name
    FROM required_tables r
    LEFT JOIN information_schema.tables t
      ON t.table_schema = 'public' AND t.table_name = r.table_name
    WHERE t.table_name IS NULL
)
SELECT count(*) AS missing_required_table_count,
       coalesce(string_agg(table_name, ', ' ORDER BY table_name), '') AS missing_required_tables
FROM missing;

WITH retired_tables(table_name) AS (
    VALUES
        ('adi_openrouter_model_state'),
        ('adi_openrouter_sync_run')
)
SELECT count(*) AS retired_table_count,
       coalesce(string_agg(r.table_name, ', ' ORDER BY r.table_name), '') AS retired_tables
FROM retired_tables r
JOIN information_schema.tables t
  ON t.table_schema = 'public' AND t.table_name = r.table_name;

WITH required_indexes(index_name) AS (
    VALUES
        ('idx_wf_runtime_open_update_time'),
        ('idx_wf_runtime_workflow_user_update'),
        ('idx_wf_runtime_workflow_update'),
        ('idx_wf_runtime_node_runtime_id'),
        ('uk_model_platform_name'),
        ('uk_ai_model_platform_id_name'),
        ('idx_ai_model_type_enable_sort'),
        ('uk_team_uuid'),
        ('uk_team_member'),
        ('uk_kb_index_batch_uuid'),
        ('uk_kb_index_task_uuid'),
        ('uk_kb_index_task_active_dedup'),
        ('uk_kb_index_task_idempotency'),
        ('idx_kb_index_task_claimable'),
        ('idx_kb_index_task_lease_recovery'),
        ('idx_kb_graph_lock_expiry')
), missing AS (
    SELECT required.index_name
    FROM required_indexes required
    LEFT JOIN pg_indexes installed
      ON installed.schemaname = 'public'
     AND installed.indexname = required.index_name
    WHERE installed.indexname IS NULL
)
SELECT count(*) AS missing_required_index_count,
       coalesce(string_agg(index_name, ', ' ORDER BY index_name), '') AS missing_required_indexes
FROM missing;

WITH removed_columns(table_name, column_name) AS (
    VALUES
        ('adi_model_platform', 'secret_key'),
        ('adi_model_platform', 'is_openai_api_compatible'),
        ('adi_ai_model', 'setting'),
        ('adi_ai_model', 'context_window'),
        ('adi_ai_model', 'max_output_tokens'),
        ('adi_ai_model', 'platform'),
        ('adi_ai_model', 'max_input_tokens'),
        ('adi_ai_model', 'input_types'),
        ('adi_ai_model', 'properties'),
        ('adi_ai_model', 'response_format_types'),
        ('adi_ai_model', 'is_support_web_search'),
        ('adi_ai_model', 'is_reasoner'),
        ('adi_ai_model', 'is_thinking_closable'),
        ('adi_ai_model', 'is_default_close_thinking'),
        ('adi_character', 'understand_context_enable'),
        ('adi_character', 'is_enable_thinking'),
        ('adi_character', 'answer_content_type'),
        ('adi_character', 'is_autoplay_answer'),
        ('adi_character', 'audio_config'),
        ('adi_character_message', 'content_type'),
        ('adi_character_message', 'audio_uuid'),
        ('adi_character_message', 'audio_duration')
)
SELECT count(*) AS legacy_column_count,
       coalesce(string_agg(r.table_name || '.' || r.column_name, ', '
                           ORDER BY r.table_name, r.column_name), '') AS legacy_columns
FROM removed_columns r
JOIN information_schema.columns c
  ON c.table_schema = 'public'
 AND c.table_name = r.table_name
 AND c.column_name = r.column_name;

SELECT count(*) AS leftover_is_deleted_column_count,
       coalesce(string_agg(table_name || '.' || column_name, ', ' ORDER BY table_name), '')
           AS leftover_is_deleted_columns
FROM information_schema.columns
WHERE table_schema = 'public'
  AND column_name = 'is_deleted';

WITH required_columns(table_name, column_name) AS (
    VALUES
        ('adi_model_platform', 'is_enable'),
        ('adi_model_platform', 'config'),
        ('adi_ai_model', 'platform_id'),
        ('adi_ai_model', 'capabilities'),
        ('adi_ai_model', 'spec'),
        ('adi_ai_model', 'source'),
        ('adi_ai_model', 'sort_order'),
        ('adi_character_message', 'reasoning_effort'),
        ('adi_llm_call_record', 'ai_model_id'),
        ('adi_llm_call_record', 'reasoning_effort'),
        ('adi_llm_call_record', 'reasoning_tokens'),
        ('adi_user', 'avatar'),
        ('adi_knowledge_base_item', 'fulltext_chunk_set_uuid'),
        ('adi_knowledge_base_item', 'fulltext_status'),
        ('adi_knowledge_base_item', 'fulltext_status_change_time'),
        ('adi_knowledge_base_item', 'fulltext_started_at'),
        ('adi_knowledge_base_item', 'fulltext_completed_at'),
        ('adi_character', 'is_agentic'),
        ('adi_character', 'tool_policy'),
        ('adi_character_message', 'is_ref_bm25'),
        ('adi_character_message', 'duration_ms'),
        ('adi_character_preset', 'tool_policy'),
        ('adi_knowledge_base', 'route_profile_status'),
        ('adi_knowledge_base', 'route_profile_generation'),
        ('adi_knowledge_base', 'route_profile_active_generation'),
        ('adi_knowledge_base', 'route_profile_set_uuid'),
        ('adi_knowledge_base', 'route_profile_model_identity'),
        ('adi_knowledge_base', 'owner_type'),
        ('adi_knowledge_base', 'is_system'),
        ('adi_knowledge_base', 'is_enabled'),
        ('adi_knowledge_base', 'team_id'),
        ('adi_knowledge_base', 'company_scope'),
        ('adi_knowledge_base_index_task', 'batch_uuid'),
        ('adi_knowledge_base_index_task', 'target_version'),
        ('adi_knowledge_base_index_task', 'rebuild_generation'),
        ('adi_knowledge_base_index_task', 'index_type'),
        ('adi_knowledge_base_index_task', 'config_version'),
        ('adi_knowledge_base_index_task', 'claim_epoch'),
        ('adi_knowledge_base_index_task', 'lease_expires_at'),
        ('adi_knowledge_base_index_task', 'available_at'),
        ('adi_knowledge_base_index_task', 'worker_id'),
        ('adi_knowledge_base_index_task', 'trace_id')
), missing AS (
    SELECT r.table_name, r.column_name
    FROM required_columns r
    LEFT JOIN information_schema.columns c
      ON c.table_schema = 'public'
     AND c.table_name = r.table_name
     AND c.column_name = r.column_name
    WHERE c.column_name IS NULL
)
SELECT count(*) AS missing_required_column_count,
       coalesce(string_agg(table_name || '.' || column_name, ', ' ORDER BY table_name, column_name), '')
           AS missing_required_columns
FROM missing;

SELECT count(*) AS invalid_model_identity_column_count,
       coalesce(string_agg(column_name || '=' || coalesce(character_maximum_length::text, 'null'), ', '
                           ORDER BY column_name), '') AS invalid_model_identity_columns
FROM information_schema.columns
WHERE table_schema = 'public'
  AND table_name = 'adi_ai_model'
  AND column_name IN ('name', 'title')
  AND character_maximum_length IS DISTINCT FROM 255;

WITH required_constraints(table_name, constraint_name) AS (
    VALUES
        ('adi_character_message', 'ck_character_message_reasoning_effort'),
        ('adi_llm_call_record', 'ck_llm_call_record_reasoning_effort')
), missing AS (
    SELECT r.table_name, r.constraint_name
    FROM required_constraints r
    LEFT JOIN pg_constraint c
      ON c.conrelid = ('public.' || r.table_name)::regclass
     AND c.conname = r.constraint_name
    WHERE c.conname IS NULL
)
SELECT count(*) AS missing_required_constraint_count,
       coalesce(string_agg(table_name || '.' || constraint_name, ', ' ORDER BY table_name, constraint_name), '')
           AS missing_required_constraints
FROM missing;

SELECT count(*) AS legacy_off_default_effort_count,
       coalesce(string_agg(name, ', ' ORDER BY name), '') AS legacy_off_default_effort_models
FROM adi_ai_model
WHERE capabilities #>> '{thinking,default_effort}' = 'off';

SELECT extname AS installed_extension, extversion
FROM pg_extension
WHERE extname IN ('vector', 'age')
ORDER BY extname;

SELECT table_name AS runtime_embedding_table
FROM information_schema.tables
WHERE table_schema = 'public'
  AND table_name LIKE 'zhimesh\_%\_embedding%' ESCAPE '\'
ORDER BY table_name;
