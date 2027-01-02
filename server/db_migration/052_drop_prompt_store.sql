-- Remove the Prompt Store table (`adi_prompt`) and its owned trigger/sequence.
-- Idempotent: safe to re-run and safe on schemas created from updated all_ddl.sql.
DROP TABLE IF EXISTS public.adi_prompt;
