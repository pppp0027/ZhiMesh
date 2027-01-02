package com.pppp.zhimesh.common.chat.helper;

import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.model.ModelCapabilities.ThinkingCapability;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Matrix tests for {@link CharacterChatHelper#checkIfReturnThinking(AiModel, String, boolean)}
 * driven strictly by structured {@code aiModel.capabilities.thinking}.
 */
class CharacterChatHelperThinkingTest {

    private static AiModel modelWith(ThinkingCapability thinking) {
        AiModel aiModel = new AiModel();
        ModelCapabilities caps = new ModelCapabilities();
        caps.setThinking(thinking);
        aiModel.setCapabilities(caps);
        return aiModel;
    }

    @Test
    void noneThinkingModeReturnsNull() {
        assertThat(CharacterChatHelper.checkIfReturnThinking(modelWith(ThinkingCapability.none()), "argusgate", true))
                .isNull();
        assertThat(CharacterChatHelper.checkIfReturnThinking(new AiModel(), "argusgate", false))
                .isNull();
    }

    @Test
    void alwaysOnThinkingReturnsTrueWhenCompatibleWithTools() {
        AiModel model = modelWith(ThinkingCapability.alwaysOn(List.of("low", "medium", "high"), "medium", true));
        assertThat(CharacterChatHelper.checkIfReturnThinking(model, "argusgate", false)).isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(model, "argusgate", true)).isTrue();
    }

    @Test
    void incompatibleWithToolsForceDisablesThinkingWhenToolsActive() {
        AiModel alwaysOn = modelWith(ThinkingCapability.alwaysOn(List.of("medium"), "medium", false));
        AiModel optional = modelWith(ThinkingCapability.optional(List.of("low", "medium"), "medium", false));

        assertThat(CharacterChatHelper.checkIfReturnThinking(alwaysOn, "argusgate", false)).isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(alwaysOn, "argusgate", true)).isFalse();
        assertThat(CharacterChatHelper.checkIfReturnThinking(optional, "argusgate", false)).isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(optional, "argusgate", true)).isFalse();
    }

    @Test
    void optionalThinkingRespectsDefaultEffort() {
        AiModel defaultNone = modelWith(ThinkingCapability.optional(List.of("low", "medium", "high"), "none", true));
        AiModel defaultMedium = modelWith(ThinkingCapability.optional(List.of("low", "medium", "high"), "medium", true));

        assertThat(CharacterChatHelper.checkIfReturnThinking(defaultNone, "argusgate", false)).isFalse();
        assertThat(CharacterChatHelper.checkIfReturnThinking(defaultNone, "argusgate", true)).isFalse();
        assertThat(CharacterChatHelper.checkIfReturnThinking(defaultMedium, "argusgate", false)).isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(defaultMedium, "argusgate", true)).isTrue();
    }

    @Test
    void buildChatRequestParamsResolvesRequestedEffortAndWireParameter() {
        AiModel optionalModel = modelWith(ThinkingCapability.optional(
                List.of("low", "medium", "high"), "none", true));
        ModelPlatform platform = new ModelPlatform();
        platform.setName("argusgate");
        AbstractLLMService llmService = mock(AbstractLLMService.class);
        when(llmService.getAiModel()).thenReturn(optionalModel);
        when(llmService.getPlatform()).thenReturn(platform);

        Character character = new Character();
        character.setUuid("char-uuid");
        character.setIsAgentic(false);

        ChatModelRequest highReq = CharacterChatHelper.buildChatRequestParams(
                character, "mem-1", "hello", new User(), llmService,
                false, false, List.of(), false, "high");
        assertThat(highReq.getReturnThinking()).isTrue();
        assertThat(highReq.getReasoningEffort()).isEqualTo("high");
        assertThat(highReq.getWireReasoningEffort()).isEqualTo("high");

        ChatModelRequest defaultNoneReq = CharacterChatHelper.buildChatRequestParams(
                character, "mem-1", "hello", new User(), llmService,
                false, false, List.of(), false, null);
        assertThat(defaultNoneReq.getReturnThinking()).isFalse();
        assertThat(defaultNoneReq.getReasoningEffort()).isEqualTo("none");
        assertThat(defaultNoneReq.getWireReasoningEffort()).isEqualTo("none");
    }
}
