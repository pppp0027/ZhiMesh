package com.pppp.zhimesh.platform.model;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Structured capability contract persisted in {@code adi_ai_model.capabilities} (snake_case JSONB)
 * and exposed to REST clients in standard camelCase JSON.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ModelCapabilities {

    @JsonAlias("input_modalities")
    private List<String> inputModalities = new ArrayList<>(List.of("text"));

    @JsonAlias("output_modalities")
    private List<String> outputModalities = new ArrayList<>(List.of("text"));

    @JsonAlias("context_window")
    private Integer contextWindow = 0;

    @JsonAlias("max_output_tokens")
    private Integer maxOutputTokens = 0;

    @JsonAlias("tool_calling")
    private Boolean toolCalling = false;

    @JsonAlias("structured_output")
    private List<String> structuredOutput = new ArrayList<>();

    @JsonAlias("web_search")
    private Boolean webSearch = false;

    private ThinkingCapability thinking = ThinkingCapability.none();

    public static ModelCapabilities defaultsForType(String modelType) {
        ModelCapabilities caps = new ModelCapabilities();
        if (ZhiMeshConstant.ModelType.IMAGE_GEN.equalsIgnoreCase(modelType)) {
            caps.setInputModalities(new ArrayList<>(List.of("text")));
            caps.setOutputModalities(new ArrayList<>(List.of("image")));
            caps.setToolCalling(false);
        } else if (ZhiMeshConstant.ModelType.CHAT.equalsIgnoreCase(modelType)) {
            caps.setInputModalities(new ArrayList<>(List.of("text")));
            caps.setOutputModalities(new ArrayList<>(List.of("text")));
            caps.setToolCalling(true);
        } else {
            caps.setInputModalities(new ArrayList<>(List.of("text")));
            caps.setOutputModalities(new ArrayList<>(List.of("text")));
            caps.setToolCalling(false);
        }
        caps.setThinking(ThinkingCapability.none());
        return caps;
    }

    public ModelCapabilities normalizedAndValidated() {
        List<String> normIn = normalizeStrings(inputModalities, List.of("text"));
        List<String> normOut = normalizeStrings(outputModalities, List.of("text"));
        List<String> normStructured = normalizeStrings(structuredOutput, List.of());

        this.inputModalities = normIn;
        this.outputModalities = normOut;
        this.structuredOutput = normStructured;
        if (this.contextWindow == null || this.contextWindow < 0) {
            this.contextWindow = 0;
        }
        if (this.maxOutputTokens == null || this.maxOutputTokens < 0) {
            this.maxOutputTokens = 0;
        }
        if (this.toolCalling == null) {
            this.toolCalling = false;
        }
        if (this.webSearch == null) {
            this.webSearch = false;
        }
        if (this.thinking == null) {
            this.thinking = ThinkingCapability.none();
        }
        this.thinking.normalizeAndValidate();
        return this;
    }

    @JsonIgnore
    public boolean supportsImageInput() {
        return inputModalities != null && inputModalities.stream()
                .anyMatch(item -> "image".equalsIgnoreCase(item));
    }

    @JsonIgnore
    public boolean supportsStructuredOutput(String format) {
        if (format == null || format.isBlank() || structuredOutput == null) {
            return false;
        }
        return structuredOutput.stream().anyMatch(item -> format.equalsIgnoreCase(item));
    }

    @JsonIgnore
    public boolean isWebSearchEnabled() {
        return Boolean.TRUE.equals(webSearch);
    }

    @JsonIgnore
    public boolean isToolCallingEnabled() {
        return Boolean.TRUE.equals(toolCalling);
    }

    @JsonIgnore
    public int effectiveContextWindow(int fallback) {
        return contextWindow != null && contextWindow > 0 ? contextWindow : fallback;
    }

    private static List<String> normalizeStrings(List<String> source, List<String> fallback) {
        if (source == null || source.isEmpty()) {
            return new ArrayList<>(fallback);
        }
        Set<String> dedup = new LinkedHashSet<>();
        for (String item : source) {
            if (item != null && !item.isBlank()) {
                dedup.add(item.strip().toLowerCase(Locale.ROOT));
            }
        }
        return dedup.isEmpty() ? new ArrayList<>(fallback) : new ArrayList<>(dedup);
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class ThinkingCapability {

        private ThinkingMode mode = ThinkingMode.NONE;

        @JsonAlias("supported_efforts")
        private List<String> supportedEfforts = new ArrayList<>();

        @JsonAlias("default_effort")
        private String defaultEffort = ReasoningEffort.NONE.code();

        @JsonAlias("compatible_with_tools")
        private Boolean compatibleWithTools = true;

        public static ThinkingCapability none() {
            ThinkingCapability tc = new ThinkingCapability();
            tc.setMode(ThinkingMode.NONE);
            tc.setSupportedEfforts(new ArrayList<>());
            tc.setDefaultEffort(ReasoningEffort.NONE.code());
            tc.setCompatibleWithTools(true);
            return tc;
        }

        public static ThinkingCapability optional(List<String> efforts, String defaultEffort, boolean compatibleWithTools) {
            ThinkingCapability tc = new ThinkingCapability();
            tc.setMode(ThinkingMode.OPTIONAL);
            tc.setSupportedEfforts(new ArrayList<>(efforts));
            tc.setDefaultEffort(defaultEffort);
            tc.setCompatibleWithTools(compatibleWithTools);
            return tc.normalizeAndValidate();
        }

        public static ThinkingCapability alwaysOn(List<String> efforts, String defaultEffort, boolean compatibleWithTools) {
            ThinkingCapability tc = new ThinkingCapability();
            tc.setMode(ThinkingMode.ALWAYS_ON);
            tc.setSupportedEfforts(new ArrayList<>(efforts));
            tc.setDefaultEffort(defaultEffort);
            tc.setCompatibleWithTools(compatibleWithTools);
            return tc.normalizeAndValidate();
        }

        public ThinkingCapability normalizeAndValidate() {
            if (this.mode == null) {
                this.mode = ThinkingMode.NONE;
            }
            if (this.compatibleWithTools == null) {
                this.compatibleWithTools = true;
            }
            List<String> cleanedEfforts = new ArrayList<>();
            if (this.supportedEfforts != null) {
                Set<String> seen = new LinkedHashSet<>();
                for (String raw : this.supportedEfforts) {
                    if (raw == null || raw.isBlank()) {
                        continue;
                    }
                    String normalized = raw.strip().toLowerCase(Locale.ROOT);
                    if (!ReasoningEffort.isActiveEffortCode(normalized)) {
                        throw new IllegalArgumentException(
                                "supportedEfforts may only contain low, medium, or high; got: " + raw);
                    }
                    seen.add(normalized);
                }
                cleanedEfforts.addAll(seen);
            }
            this.supportedEfforts = cleanedEfforts;

            String normalizedDefault = this.defaultEffort == null || this.defaultEffort.isBlank()
                    ? ReasoningEffort.NONE.code()
                    : ReasoningEffort.fromCode(this.defaultEffort).code();
            this.defaultEffort = normalizedDefault;

            switch (this.mode) {
                case NONE -> {
                    if (!this.supportedEfforts.isEmpty()) {
                        throw new IllegalArgumentException("Thinking mode NONE requires empty supportedEfforts");
                    }
                    if (!ReasoningEffort.NONE.code().equals(this.defaultEffort)) {
                        throw new IllegalArgumentException("Thinking mode NONE requires defaultEffort='none'");
                    }
                }
                case ALWAYS_ON -> {
                    if (this.supportedEfforts.isEmpty()) {
                        throw new IllegalArgumentException("Thinking mode ALWAYS_ON requires non-empty supportedEfforts");
                    }
                    if (!this.supportedEfforts.contains(this.defaultEffort)) {
                        throw new IllegalArgumentException(
                                "Thinking mode ALWAYS_ON requires defaultEffort in supportedEfforts "
                                        + this.supportedEfforts + ", got: " + this.defaultEffort);
                    }
                }
                case OPTIONAL -> {
                    if (this.supportedEfforts.isEmpty()) {
                        throw new IllegalArgumentException("Thinking mode OPTIONAL requires non-empty supportedEfforts");
                    }
                    boolean allowed = ReasoningEffort.NONE.code().equals(this.defaultEffort)
                            || this.supportedEfforts.contains(this.defaultEffort);
                    if (!allowed) {
                        throw new IllegalArgumentException(
                                "Thinking mode OPTIONAL requires defaultEffort to be 'none' or in supportedEfforts "
                                        + this.supportedEfforts + ", got: " + this.defaultEffort);
                    }
                }
            }
            return this;
        }

        @JsonIgnore
        public boolean isCompatibleWithToolsEffective() {
            return !Boolean.FALSE.equals(compatibleWithTools);
        }
    }
}
