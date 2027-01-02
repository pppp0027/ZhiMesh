package com.pppp.zhimesh.platform.model;

import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.model.ModelCapabilities.ThinkingCapability;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Pure deterministic policy resolver mapping structured {@link ThinkingCapability}
 * + optional user/node effort + tool-active state into a concrete {@link ReasoningDecision}.
 */
public final class ReasoningPolicyResolver {

    private ReasoningPolicyResolver() {
    }

    public static ReasoningDecision resolve(AiModel aiModel, String requestedEffortRaw, boolean toolsActive) {
        ThinkingCapability thinking = aiModel == null
                ? null
                : aiModel.getEffectiveCapabilities().getThinking();
        return resolve(thinking, requestedEffortRaw, toolsActive);
    }

    public static ReasoningDecision resolve(ThinkingCapability thinking,
                                            String requestedEffortRaw,
                                            boolean toolsActive) {
        if (thinking == null || thinking.getMode() == null || thinking.getMode() == ThinkingMode.NONE) {
            return ReasoningDecision.nonReasoning();
        }
        if (toolsActive && !thinking.isCompatibleWithToolsEffective()) {
            return new ReasoningDecision(
                    true,
                    ReasoningEffort.NONE.wireValue(),
                    ReasoningEffort.NONE.code(),
                    false,
                    true);
        }

        List<ReasoningEffort> supported = normalizeSupportedActiveEfforts(thinking.getSupportedEfforts());
        ReasoningEffort defaultEffort = resolveDefaultEffort(thinking, supported);
        ReasoningEffort requestedEffort = parseEffortOrNull(requestedEffortRaw);

        ReasoningEffort target = requestedEffort != null ? requestedEffort : defaultEffort;
        if (thinking.getMode() == ThinkingMode.ALWAYS_ON && target == ReasoningEffort.NONE) {
            target = (defaultEffort != null && defaultEffort != ReasoningEffort.NONE && supported.contains(defaultEffort))
                    ? defaultEffort
                    : supported.get(0);
        }
        if (target != ReasoningEffort.NONE && !supported.contains(target)) {
            target = clampToNearestSupported(target, supported, defaultEffort);
        }

        if (target == ReasoningEffort.NONE) {
            return new ReasoningDecision(
                    true,
                    ReasoningEffort.NONE.wireValue(),
                    ReasoningEffort.NONE.code(),
                    false,
                    false);
        }
        return new ReasoningDecision(
                true,
                target.wireValue(),
                target.code(),
                true,
                false);
    }

    /**
     * Resolves reasoning effort for synchronous background tasks (graph extraction,
     * contextual query rewrite, memory extraction, summarization).
     *
     * <p>{@link ThinkingMode#OPTIONAL} models explicitly send {@code reasoning_effort="none"}
     * so background batches pay zero thinking-token tax; {@link ThinkingMode#ALWAYS_ON} models
     * pick their lowest supported effort without streaming thinking back.</p>
     */
    public static ReasoningDecision resolveForBackgroundSync(ThinkingCapability thinking) {
        if (thinking == null || thinking.getMode() == null || thinking.getMode() == ThinkingMode.NONE) {
            return ReasoningDecision.nonReasoning();
        }
        if (thinking.getMode() == ThinkingMode.OPTIONAL) {
            return new ReasoningDecision(
                    true,
                    ReasoningEffort.NONE.wireValue(),
                    ReasoningEffort.NONE.code(),
                    false,
                    false);
        }
        List<ReasoningEffort> supported = normalizeSupportedActiveEfforts(thinking.getSupportedEfforts());
        ReasoningEffort lowest = supported.get(0);
        return new ReasoningDecision(
                true,
                lowest.wireValue(),
                lowest.code(),
                false,
                false);
    }

    private static ReasoningEffort parseEffortOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return ReasoningEffort.fromCode(raw);
    }

    private static List<ReasoningEffort> normalizeSupportedActiveEfforts(List<String> rawEfforts) {
        List<ReasoningEffort> result = new ArrayList<>();
        if (rawEfforts != null) {
            for (String raw : rawEfforts) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                ReasoningEffort parsed = ReasoningEffort.fromCode(raw);
                if (parsed != null && parsed != ReasoningEffort.NONE && !result.contains(parsed)) {
                    result.add(parsed);
                }
            }
        }
        if (result.isEmpty()) {
            result.add(ReasoningEffort.MEDIUM);
        }
        result.sort(Comparator.comparingInt(ReasoningPolicyResolver::rank));
        return result;
    }

    private static ReasoningEffort resolveDefaultEffort(ThinkingCapability thinking,
                                                        List<ReasoningEffort> supported) {
        ReasoningEffort parsed = parseEffortOrNull(thinking.getDefaultEffort());
        if (thinking.getMode() == ThinkingMode.ALWAYS_ON) {
            if (parsed != null && parsed != ReasoningEffort.NONE && supported.contains(parsed)) {
                return parsed;
            }
            return supported.get(0);
        }
        if (parsed == null) {
            return ReasoningEffort.NONE;
        }
        if (parsed == ReasoningEffort.NONE || supported.contains(parsed)) {
            return parsed;
        }
        return clampToNearestSupported(parsed, supported, null);
    }

    private static ReasoningEffort clampToNearestSupported(ReasoningEffort target,
                                                           List<ReasoningEffort> supported,
                                                           ReasoningEffort preferredOnTie) {
        int targetRank = rank(target);
        ReasoningEffort best = supported.get(0);
        int bestDist = Math.abs(rank(best) - targetRank);
        for (int i = 1; i < supported.size(); i++) {
            ReasoningEffort candidate = supported.get(i);
            int dist = Math.abs(rank(candidate) - targetRank);
            if (dist < bestDist) {
                best = candidate;
                bestDist = dist;
            } else if (dist == bestDist && candidate == preferredOnTie) {
                best = candidate;
            }
        }
        return best;
    }

    private static int rank(ReasoningEffort effort) {
        return switch (effort) {
            case NONE -> 0;
            case LOW -> 1;
            case MEDIUM -> 2;
            case HIGH -> 3;
        };
    }
}
