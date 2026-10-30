-- 047: 模型级「默认关思考」开关（agent-latency-round2 S1，首字延迟主降点）。
-- adi_ai_model 新增 is_default_close_thinking 列：reasoner 模型当前每条回答恒开
-- 思考且无任何配置口（2026-09-24 产品决策下线前端开关后，思考 token 成为
-- gpt-5.6-terra 主通道首字延迟的主税）。本列让管理端可按模型声明「默认关闭思考」；
-- 默认 false = 全部模型行为逐字节现状。判定链见 CharacterChatHelper#checkIfReturnThinking：
-- reasoner && is_thinking_closable && is_default_close_thinking 三条件齐才关思考
-- （is_thinking_closable=false 的模型如 nemotron 天然不满足，不会被误关）。
-- <p>
-- Model-level "default close thinking" switch (agent-latency-round2 S1, the
-- main first-token-latency lever). Adds adi_ai_model.is_default_close_thinking:
-- reasoner models currently think on every answer with no configuration knob
-- (the frontend toggle was retired on 2026-09-24), so thinking tokens are the
-- main tax on the gpt-5.6-terra primary channel. The column lets the admin
-- console declare "close thinking by default" per model; default false keeps
-- every model byte-identical to today. Decision chain in
-- CharacterChatHelper#checkIfReturnThinking: thinking is closed only when
-- reasoner && is_thinking_closable && is_default_close_thinking all hold
-- (models with is_thinking_closable=false, e.g. nemotron, never qualify).
-- Idempotent: ADD COLUMN IF NOT EXISTS, safe to re-run.

ALTER TABLE adi_ai_model
    ADD COLUMN IF NOT EXISTS is_default_close_thinking boolean default false not null;

COMMENT ON COLUMN adi_ai_model.is_default_close_thinking IS
    '是否默认关闭思考（需 is_thinking_closable=true 才生效；默认 false=维持现状） | Whether to close thinking by default (effective only when is_thinking_closable=true; default false keeps current behavior)';
