-- 046: 每消息回答耗时落库（测量基建）。adi_character_message 新增 duration_ms
-- 列，AI 回答消息（message_role=3）落本轮回答的总耗时（毫秒）。此前该值只随
-- SSE meta 事件（AnswerMeta.duration）发给前端、从不持久化，无法做 p50/p95
-- 等延迟聚合；本列让聚合直接走消息表（一条助手消息一行，挂起轮收尾消息同
-- 照常落值），与 CharacterChatService#saveAfterAiResponse 的落库点同源同值。
-- 工具级耗时已由 adi_character_message_tool_call.duration_ms 按 message_id
-- 聚合可得，不重复建列；调用级记录仍由 adi_llm_call_record.duration 承载。
-- 列可空：存量行无值，用户消息（message_role=1）恒不落值。
-- Idempotent: ADD COLUMN IF NOT EXISTS, safe to re-run.

ALTER TABLE adi_character_message
    ADD COLUMN IF NOT EXISTS duration_ms bigint;

COMMENT ON COLUMN adi_character_message.duration_ms IS
    'AI 回答总耗时，毫秒（仅 message_role=3 助手消息落值；存量行与用户消息为空） | Total AI answer duration in ms (set on assistant rows only)';
