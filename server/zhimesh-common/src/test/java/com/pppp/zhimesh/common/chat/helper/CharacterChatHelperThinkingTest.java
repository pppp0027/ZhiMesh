package com.pppp.zhimesh.common.chat.helper;

import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.model.ModelCapabilities.ThinkingCapability;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
        AiModel defaultOff = modelWith(ThinkingCapability.optional(List.of("low", "medium", "high"), "off", true));
        AiModel defaultMedium = modelWith(ThinkingCapability.optional(List.of("low", "medium", "high"), "medium", true));

        assertThat(CharacterChatHelper.checkIfReturnThinking(defaultOff, "argusgate", false)).isFalse();
        assertThat(CharacterChatHelper.checkIfReturnThinking(defaultOff, "argusgate", true)).isFalse();
        assertThat(CharacterChatHelper.checkIfReturnThinking(defaultMedium, "argusgate", false)).isTrue();
        assertThat(CharacterChatHelper.checkIfReturnThinking(defaultMedium, "argusgate", true)).isTrue();
    }
}
