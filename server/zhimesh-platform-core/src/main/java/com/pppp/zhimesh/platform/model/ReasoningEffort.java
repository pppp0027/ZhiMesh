package com.pppp.zhimesh.platform.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/**
 * GPT-style reasoning effort levels exposed to users and translated to the
 * unified ArgusGate {@code reasoning_effort} wire parameter.
 */
public enum ReasoningEffort {
    OFF("off", "none"),
    LOW("low", "low"),
    MEDIUM("medium", "medium"),
    HIGH("high", "high");

    private final String code;
    private final String wireValue;

    ReasoningEffort(String code, String wireValue) {
        this.code = code;
        this.wireValue = wireValue;
    }

    @JsonValue
    public String code() {
        return code;
    }

    public String wireValue() {
        return wireValue;
    }

    @JsonCreator
    public static ReasoningEffort fromCode(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "off", "none" -> OFF;
            case "low" -> LOW;
            case "medium" -> MEDIUM;
            case "high" -> HIGH;
            default -> throw new IllegalArgumentException("Unsupported reasoning effort: " + raw);
        };
    }

    public static boolean isActiveEffortCode(String raw) {
        if (raw == null) {
            return false;
        }
        String normalized = raw.strip().toLowerCase(Locale.ROOT);
        return "low".equals(normalized) || "medium".equals(normalized) || "high".equals(normalized);
    }
}
