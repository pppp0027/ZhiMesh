package com.pppp.zhimesh.common.chat.helper;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * checkIfReturnThinking 模型能力 + 模型级配置判定的矩阵单测：非推理模型不表态（null）、
 * 推理模型默认思考（true）、DeepSeek 平台在工具/联网活跃时强制关闭思考（langchain4j #3461，
 * 工具优先）、DeepSeek 无工具/联网时照常思考、非 DeepSeek 平台不受工具/联网影响。
 * 角色列 is_enable_thinking 不再参与判定（2026-09-24 产品决策，开关按钮已下线）。
 * 迁移 047 追加模型级「默认关思考」矩阵：is_default_close_thinking 默认 false/null 时
 * 全部模型行为逐字节现状；三条件齐（reasoner + is_thinking_closable +
 * is_default_close_thinking）才关思考；is_thinking_closable=false（如 nemotron）即便
 * defaultClose=true 也不关；DeepSeek+工具特例先于该判定、defaultClose 配置不削弱特例。
 * <p>
 * Matrix tests for the model-capability plus model-level-config decision
 * behind checkIfReturnThinking: non-reasoner models give no opinion (null),
 * reasoner models think by default (true), the DeepSeek platform
 * force-disables thinking while tools/web search are active (langchain4j
 * #3461; tools take priority), DeepSeek without tools/web search still
 * thinks, and non-DeepSeek platforms are unaffected by tools/web search. The
 * character's is_enable_thinking column no longer participates (2026-09-24
 * product decision; the toggle button is gone). Migration 047 adds the
 * model-level "default close thinking" matrix: with is_default_close_thinking
 * at its default false/null every model behaves byte-identically; thinking is
 * closed only when all three conditions hold (reasoner +
 * is_thinking_closable + is_default_close_thinking); models with
 * is_thinking_closable=false (e.g. nemotron) are never closed even with
 * defaultClose=true; the DeepSeek+tools special case is evaluated before the
 * new rule and is not weakened by the defaultClose config.
 */
class CharacterChatHelperThinkingTest {

    /** 构造指定平台与 reasoner 能力的模型 / Build a model with the given platform name and reasoner flag. */
    private static AiModel model(Boolean isReasoner) {
        return model(isReasoner, null, null);
    }

    /** 构造指定思考开关三元组的模型 / Build a model with the given thinking-flag triple. */
    private static AiModel model(Boolean isReasoner, Boolean isThinkingClosable, Boolean isDefaultCloseThinking) {
        AiModel aiModel = new AiModel();
        aiModel.setIsReasoner(isReasoner);
        aiModel.setIsThinkingClosable(isThinkingClosable);
        aiModel.setIsDefaultCloseThinking(isDefaultCloseThinking);
        return aiModel;
    }

    @Test
    void nonReasonerReturnsNull() {
        // 非推理模型不表态：前端不渲染思考流，请求也不显式开关
        // Non-reasoner gives no opinion: no thinking stream rendered, no
        // explicit flag sent either way
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(false), ZhiMeshConstant.ModelPlatform.DEEPSEEK, true))
                .isNull();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(null), ZhiMeshConstant.ModelPlatform.DEEPSEEK, false))
                .isNull();
    }

    @Test
    void reasonerWithoutToolsReturnsTrue() {
        // 推理模型默认思考：无工具/联网时 DeepSeek 也照常开启
        // Reasoner models think by default: DeepSeek with no tools/web search
        // still enables thinking
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true), ZhiMeshConstant.ModelPlatform.DEEPSEEK, false))
                .isTrue();
    }

    @Test
    void deepSeekWithToolsOrWebSearchReturnsFalse() {
        // DeepSeek 思考流与工具调用不兼容（langchain4j #3461）：工具优先，强制关闭思考
        // DeepSeek's thinking stream is incompatible with tool calls
        // (langchain4j #3461): tools take priority, thinking is force-disabled
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true), ZhiMeshConstant.ModelPlatform.DEEPSEEK, true))
                .isFalse();
    }

    @Test
    void nonDeepSeekPlatformIgnoresToolsFlag() {
        // 非 DeepSeek 平台（如 openrouter）不受工具/联网影响：推理模型照常思考
        // Non-DeepSeek platforms (e.g. openrouter) ignore tools/web search:
        // reasoner models keep thinking
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true), "openrouter", true))
                .isTrue();
    }

    @Test
    void platformNameMatchIsExactNotSubstring() {
        // 平台判定按常量精确匹配：形如 "deepseek-reasoner" 的平台名不触发强制关闭
        // Platform matching is exact against the constant: a platform name like
        // "deepseek-reasoner" must not trigger the force-off
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true), "deepseek-reasoner", true))
                .isTrue();
        // 平台名为 null（理论上不发生）不触发强制关闭，按普通推理模型处理
        // A null platform name (should not happen) does not trigger force-off;
        // treated as an ordinary reasoner
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true), null, true))
                .isTrue();
    }

    @Test
    void defaultCloseFalseOrUnsetKeepsReasonerThinkingUnchanged() {
        // ①is_default_close_thinking=false（列默认）或 null（未落列）——reasoner 行为
        // 逐字节现状：照常思考，即便思考可关闭
        // ① is_default_close_thinking=false (the column default) or null
        // (column absent) keeps reasoner behavior byte-identical: thinking
        // stays on even though it is closable
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, true, false), "lingsuan", false))
                .isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, true, false), "lingsuan", true))
                .isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, true, null), "lingsuan", true))
                .isTrue();
    }

    @Test
    void closableReasonerWithDefaultCloseReturnsFalse() {
        // ②三条件齐（reasoner + is_thinking_closable + is_default_close_thinking）→
        // 关思考：与工具/联网无关，DeepSeek 无工具时同样命中
        // ② All three conditions hold (reasoner + is_thinking_closable +
        // is_default_close_thinking) → close thinking: independent of the
        // tools/web-search flag, and DeepSeek without tools hits it too
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, true, true), "lingsuan", false))
                .isFalse();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, true, true), "lingsuan", true))
                .isFalse();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, true, true), ZhiMeshConstant.ModelPlatform.DEEPSEEK, false))
                .isFalse();
    }

    @Test
    void deepSeekToolsForceOffStillAppliesWithDefaultCloseConfig() {
        // ③DeepSeek+工具特例优先于「默认关思考」判定且不被其削弱：defaultClose 配置
        // 与 closable=false 都不影响特例生效（特例只看平台+工具活跃）
        // ③ The DeepSeek+tools special case is evaluated before the
        // default-close rule and is not weakened by it: neither the
        // defaultClose config nor closable=false stops the force-off (the
        // special case looks only at platform + active tools)
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, false, true), ZhiMeshConstant.ModelPlatform.DEEPSEEK, true))
                .isFalse();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, true, true), ZhiMeshConstant.ModelPlatform.DEEPSEEK, true))
                .isFalse();
    }

    @Test
    void nonClosableModelKeepsThinkingEvenWithDefaultClose() {
        // ④is_thinking_closable=false（如 nemotron）→ 即便 is_default_close_thinking=true
        // 也不关思考：默认关思考仅对「思考可关闭」的模型生效
        // ④ is_thinking_closable=false (e.g. nemotron) → thinking stays on even
        // with is_default_close_thinking=true: the default-close switch only
        // applies to models whose thinking can be toggled off
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, false, true), "openrouter", false))
                .isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, false, true), "openrouter", true))
                .isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model(true, null, true), "openrouter", false))
                .isTrue();
    }
}
