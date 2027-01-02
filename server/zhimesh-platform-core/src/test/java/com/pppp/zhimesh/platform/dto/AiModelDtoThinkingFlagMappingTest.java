package com.pppp.zhimesh.platform.dto;

import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.model.ModelCapabilities.ThinkingCapability;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies bidirectional BeanUtils mapping for structured {@link ModelCapabilities}
 * (including thinking mode, efforts, defaultEffort) and gateway {@code platformId}.
 */
class AiModelDtoThinkingFlagMappingTest {

    @Test
    void structuredCapabilitiesFlowFromDtoToEntityAndBack() {
        ModelCapabilities caps = ModelCapabilities.defaultsForType("chat");
        caps.setContextWindow(128000);
        caps.setThinking(ThinkingCapability.optional(List.of("low", "medium", "high"), "none", true));

        AiModelDto dto = new AiModelDto();
        dto.setPlatformId(7L);
        dto.setSortOrder(10);
        dto.setCapabilities(caps);

        AiModel entity = new AiModel();
        BeanUtils.copyProperties(dto, entity);
        assertThat(entity.getPlatformId()).isEqualTo(7L);
        assertThat(entity.getSortOrder()).isEqualTo(10);
        assertThat(entity.getCapabilities()).isEqualTo(caps);

        AiModelDto roundTrip = new AiModelDto();
        BeanUtils.copyProperties(entity, roundTrip);
        assertThat(roundTrip.getCapabilities().getThinking().getDefaultEffort()).isEqualTo("none");
        assertThat(roundTrip.getCapabilities().getThinking().getSupportedEfforts())
                .containsExactly("low", "medium", "high");
    }
}
