-- S5-03: Idempotent least-privilege PostgreSQL group roles for 2+1 topology
-- (core / knowledge / indexing-worker).
--
-- Creates NOLOGIN group roles only (no passwords in repository!). Operators bind
-- dedicated login accounts in deployment:
--   CREATE ROLE svc_core LOGIN PASSWORD '...';
--   GRANT zhimesh_core_app TO svc_core;
--
-- Safe to re-run repeatedly; skips optional extension/dynamic tables (e.g.
-- adi_knowledge_base_embedding) if not yet initialized in the target database.

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'zhimesh_core_app') THEN
        CREATE ROLE zhimesh_core_app NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'zhimesh_knowledge_app') THEN
        CREATE ROLE zhimesh_knowledge_app NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'zhimesh_worker_app') THEN
        CREATE ROLE zhimesh_worker_app NOLOGIN;
    END IF;
END $$;

REVOKE ALL ON SCHEMA public FROM zhimesh_core_app, zhimesh_knowledge_app, zhimesh_worker_app;
GRANT USAGE ON SCHEMA public TO zhimesh_core_app, zhimesh_knowledge_app, zhimesh_worker_app;

-- Helper: reset any previous grants for the three service roles on public tables/sequences.
DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN
        SELECT tablename FROM pg_tables WHERE schemaname = 'public'
    LOOP
        EXECUTE format('REVOKE ALL ON TABLE public.%I FROM zhimesh_core_app, zhimesh_knowledge_app, zhimesh_worker_app', r.tablename);
    END LOOP;
    FOR r IN
        SELECT sequence_name FROM information_schema.sequences WHERE sequence_schema = 'public'
    LOOP
        EXECUTE format('REVOKE ALL ON SEQUENCE public.%I FROM zhimesh_core_app, zhimesh_knowledge_app, zhimesh_worker_app', r.sequence_name);
    END LOOP;
END $$;

-- ---------------------------------------------------------------------------
-- 1. zhimesh_core_app: users, teams, chat, QA & message snapshots, workflows,
--    models, cost/usage, files, ext API keys. NO direct access to KB internals.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    tbl TEXT;
    core_tables TEXT[] := ARRAY[
        'adi_agent_pending_checkpoint',
        'adi_ai_model',
        'adi_character',
        'adi_character_message',
        'adi_character_message_ref_bm25',
        'adi_character_message_ref_embedding',
        'adi_character_message_ref_graph',
        'adi_character_message_ref_memory_embedding',
        'adi_character_message_tool_call',
        'adi_character_preset',
        'adi_character_preset_rel',
        'adi_conversation',
        'adi_conversation_backfill',
        'adi_draw',
        'adi_draw_comment',
        'adi_draw_star',
        'adi_file',
        'adi_knowledge_base_qa',
        'adi_knowledge_base_qa_ref_embedding',
        'adi_knowledge_base_qa_ref_graph',
        'adi_llm_call_record',
        'adi_mcp',
        'adi_model_platform',
        'adi_openrouter_model_state',
        'adi_openrouter_sync_run',
        'adi_prompt',
        'adi_sys_config',
        'adi_team',
        'adi_team_member',
        'adi_user',
        'adi_user_day_cost',
        'adi_user_ext_api_key',
        'adi_user_mcp',
        'adi_workflow',
        'adi_workflow_component',
        'adi_workflow_edge',
        'adi_workflow_node',
        'adi_workflow_runtime',
        'adi_workflow_runtime_node'
    ];
    seq_name TEXT;
BEGIN
    FOREACH tbl IN ARRAY core_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO zhimesh_core_app', tbl);
            IF EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = tbl AND column_name = 'id'
            ) THEN
                seq_name := pg_get_serial_sequence('public.' || tbl, 'id');
                IF seq_name IS NOT NULL THEN
                    EXECUTE format('GRANT USAGE, SELECT ON SEQUENCE %s TO zhimesh_core_app', seq_name);
                END IF;
            END IF;
        END IF;
    END LOOP;
END $$;

-- ---------------------------------------------------------------------------
-- 2. zhimesh_knowledge_app: full ownership of KB, items, chunks, builds, BM25,
--    graph metadata/locks, route profiles, persistent index batches/tasks, and
--    KB embeddings. Read-only lookup on auth/model/file metadata; NO writes to
--    users, conversations, messages, workflows, or billing.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    tbl TEXT;
    kb_rw_tables TEXT[] := ARRAY[
        'adi_knowledge_base',
        'adi_knowledge_base_bm25_document',
        'adi_knowledge_base_bm25_posting',
        'adi_knowledge_base_chunk',
        'adi_knowledge_base_chunk_set',
        'adi_knowledge_base_embedding',
        'adi_knowledge_base_graph_element_source',
        'adi_knowledge_base_graph_lock',
        'adi_knowledge_base_graph_release',
        'adi_knowledge_base_graph_segment',
        'adi_knowledge_base_index_batch',
        'adi_knowledge_base_index_build',
        'adi_knowledge_base_index_task',
        'adi_knowledge_base_item',
        'adi_knowledge_base_route_profile',
        'adi_knowledge_base_route_profile_set',
        'adi_knowledge_base_star'
    ];
    kb_ro_tables TEXT[] := ARRAY[
        'adi_ai_model',
        'adi_file',
        'adi_model_platform',
        'adi_sys_config',
        'adi_team',
        'adi_team_member',
        'adi_user',
        'adi_user_ext_api_key'
    ];
    seq_name TEXT;
BEGIN
    FOREACH tbl IN ARRAY kb_rw_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO zhimesh_knowledge_app', tbl);
            IF EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = tbl AND column_name = 'id'
            ) THEN
                seq_name := pg_get_serial_sequence('public.' || tbl, 'id');
                IF seq_name IS NOT NULL THEN
                    EXECUTE format('GRANT USAGE, SELECT ON SEQUENCE %s TO zhimesh_knowledge_app', seq_name);
                END IF;
            END IF;
        END IF;
    END LOOP;
    FOREACH tbl IN ARRAY kb_ro_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('GRANT SELECT ON TABLE public.%I TO zhimesh_knowledge_app', tbl);
        END IF;
    END LOOP;
    -- PostgreSQL requires UPDATE on at least one column for SELECT ... FOR UPDATE
    -- used by KnowledgeBaseService#getTeamOrThrow to serialize team-KB creation/transfer
    -- against team deletion. Grant column-level UPDATE on update_time only so
    -- name/creator_id/uuid/id remain immutable to zhimesh_knowledge_app.
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = 'public' AND table_name = 'adi_team' AND column_name = 'update_time'
    ) THEN
        GRANT UPDATE (update_time) ON TABLE public.adi_team TO zhimesh_knowledge_app;
    END IF;
END $$;

-- ---------------------------------------------------------------------------
-- 3. zhimesh_worker_app: R/W only on indexing execution/artifact tables;
--    status UPDATE on adi_knowledge_base_item; read-only on KB & model config.
--    NO access to users, teams, conversations, messages, workflows, or billing.
-- ---------------------------------------------------------------------------
DO $$
DECLARE
    tbl TEXT;
    worker_rw_tables TEXT[] := ARRAY[
        'adi_knowledge_base_bm25_document',
        'adi_knowledge_base_bm25_posting',
        'adi_knowledge_base_chunk',
        'adi_knowledge_base_chunk_set',
        'adi_knowledge_base_embedding',
        'adi_knowledge_base_graph_element_source',
        'adi_knowledge_base_graph_lock',
        'adi_knowledge_base_graph_release',
        'adi_knowledge_base_graph_segment',
        'adi_knowledge_base_index_batch',
        'adi_knowledge_base_index_build',
        'adi_knowledge_base_index_task',
        'adi_knowledge_base_route_profile',
        'adi_knowledge_base_route_profile_set'
    ];
    worker_ro_tables TEXT[] := ARRAY[
        'adi_ai_model',
        'adi_file',
        'adi_knowledge_base',
        'adi_model_platform',
        'adi_sys_config'
    ];
    seq_name TEXT;
BEGIN
    FOREACH tbl IN ARRAY worker_rw_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO zhimesh_worker_app', tbl);
            IF EXISTS (
                SELECT 1 FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = tbl AND column_name = 'id'
            ) THEN
                seq_name := pg_get_serial_sequence('public.' || tbl, 'id');
                IF seq_name IS NOT NULL THEN
                    EXECUTE format('GRANT USAGE, SELECT ON SEQUENCE %s TO zhimesh_worker_app', seq_name);
                END IF;
            END IF;
        END IF;
    END LOOP;
    FOREACH tbl IN ARRAY worker_ro_tables LOOP
        IF to_regclass('public.' || tbl) IS NOT NULL THEN
            EXECUTE format('GRANT SELECT ON TABLE public.%I TO zhimesh_worker_app', tbl);
        END IF;
    END LOOP;
    IF to_regclass('public.adi_knowledge_base_item') IS NOT NULL THEN
        GRANT SELECT, UPDATE ON TABLE public.adi_knowledge_base_item TO zhimesh_worker_app;
    END IF;
END $$;

-- Grant R/W on any dimension-suffixed KB embedding table (e.g. _bge_512, _qwen_1024, _openai_1536).
DO $$
DECLARE
    r RECORD;
BEGIN
    FOR r IN
        SELECT tablename FROM pg_tables
        WHERE schemaname = 'public'
          AND tablename LIKE 'adi_knowledge_base_embedding%'
    LOOP
        EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO zhimesh_knowledge_app, zhimesh_worker_app', r.tablename);
    END LOOP;
END $$;
