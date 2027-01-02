package com.pppp.zhimesh.platform.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.platform.model.ModelCapabilities.ThinkingCapability;
import com.pppp.zhimesh.platform.typehandler.ModelCapabilitiesTypeHandler;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ModelCapabilitiesTest {

    @Test
    void enforcesThinkingModeInvariants() {
        assertThat(ThinkingCapability.none().normalizeAndValidate().getDefaultEffort()).isEqualTo("none");
        assertThat(ThinkingCapability.optional(List.of("low", "medium", "high"), "none", true).getMode())
                .isEqualTo(ThinkingMode.OPTIONAL);
        assertThat(ThinkingCapability.alwaysOn(List.of("low", "high"), "high", false).isCompatibleWithToolsEffective())
                .isFalse();

        // NONE rejects non-empty efforts, non-none default, or legacy 'off'
        ThinkingCapability badNone = new ThinkingCapability();
        badNone.setMode(ThinkingMode.NONE);
        badNone.setSupportedEfforts(List.of("low"));
        assertThatThrownBy(badNone::normalizeAndValidate).isInstanceOf(IllegalArgumentException.class);

        ThinkingCapability legacyOffNone = new ThinkingCapability();
        legacyOffNone.setMode(ThinkingMode.NONE);
        legacyOffNone.setDefaultEffort("off");
        assertThatThrownBy(legacyOffNone::normalizeAndValidate).isInstanceOf(IllegalArgumentException.class);

        // ALWAYS_ON rejects defaultEffort='none'
        ThinkingCapability badAlwaysOn = new ThinkingCapability();
        badAlwaysOn.setMode(ThinkingMode.ALWAYS_ON);
        badAlwaysOn.setSupportedEfforts(List.of("low", "medium"));
        badAlwaysOn.setDefaultEffort("none");
        assertThatThrownBy(badAlwaysOn::normalizeAndValidate).isInstanceOf(IllegalArgumentException.class);

        // OPTIONAL rejects legacy 'off' and defaultEffort outside supportedEfforts (other than none)
        ThinkingCapability legacyOffOptional = new ThinkingCapability();
        legacyOffOptional.setMode(ThinkingMode.OPTIONAL);
        legacyOffOptional.setSupportedEfforts(List.of("low", "medium"));
        legacyOffOptional.setDefaultEffort("off");
        assertThatThrownBy(legacyOffOptional::normalizeAndValidate).isInstanceOf(IllegalArgumentException.class);

        ThinkingCapability badOptional = new ThinkingCapability();
        badOptional.setMode(ThinkingMode.OPTIONAL);
        badOptional.setSupportedEfforts(List.of("low", "medium"));
        badOptional.setDefaultEffort("high");
        assertThatThrownBy(badOptional::normalizeAndValidate).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void serializesSnakeCaseInDbAndAcceptsBothCasesInRest() throws Exception {
        ModelCapabilities caps = ModelCapabilities.defaultsForType("chat");
        caps.setInputModalities(List.of("text", "image"));
        caps.setContextWindow(272000);
        caps.setMaxOutputTokens(16384);
        caps.setStructuredOutput(List.of("json_object", "json_schema"));
        caps.setWebSearch(true);
        caps.setThinking(ThinkingCapability.optional(List.of("low", "medium", "high"), "medium", true));
        caps.normalizedAndValidated();

        String dbJson = ModelCapabilitiesTypeHandler.SNAKE_CASE_MAPPER.writeValueAsString(caps);
        assertThat(dbJson).contains("\"input_modalities\"", "\"context_window\":272000",
                "\"supported_efforts\":[\"low\",\"medium\",\"high\"]", "\"default_effort\":\"medium\"");

        ModelCapabilities fromDb = ModelCapabilitiesTypeHandler.SNAKE_CASE_MAPPER
                .readValue(dbJson, ModelCapabilities.class);
        assertThat(fromDb).isEqualTo(caps);
        assertThat(fromDb.supportsImageInput()).isTrue();
        assertThat(fromDb.supportsStructuredOutput("json_object")).isTrue();

        // Standard Spring camelCase ObjectMapper can also deserialize snake_case via @JsonAlias
        ObjectMapper camelMapper = new ObjectMapper();
        ModelCapabilities fromSnakeViaCamel = camelMapper.readValue(dbJson, ModelCapabilities.class);
        assertThat(fromSnakeViaCamel).isEqualTo(caps);
    }
}
