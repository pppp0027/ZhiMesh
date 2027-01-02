package com.pppp.zhimesh.platform.model;

import com.fasterxml.jackson.annotation.JsonCreator;

import java.util.Locale;

/**
 * Declares whether and how a chat model supports reasoning/thinking output.
 */
public enum ThinkingMode {
    NONE,
    OPTIONAL,
    ALWAYS_ON;

    @JsonCreator
    public static ThinkingMode fromValue(String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        return ThinkingMode.valueOf(raw.strip().toUpperCase(Locale.ROOT));
    }
}
