package com.pppp.zhimesh.platform.model;

/**
 * Deterministic result of resolving a model's {@link ModelCapabilities.ThinkingCapability}
 * against a requested effort and tool-active state.
 *
 * @param sendWireEffort  whether the wire parameter {@code reasoning_effort} should be sent to the gateway
 * @param wireEffort      the wire value ({@code "none"}, {@code "low"}, {@code "medium"}, {@code "high"}),
 *                        or {@code null} when {@code sendWireEffort} is {@code false}
 * @param effectiveEffort the persisted reasoning effort protocol value ({@code ""}, {@code "none"},
 *                        {@code "low"}, {@code "medium"}, {@code "high"})
 * @param captureThinking whether LangChain4j should enable {@code returnThinking} / {@code sendThinking}
 * @param downgraded      {@code true} when thinking was forced to {@code "none"} because active tools are incompatible
 */
public record ReasoningDecision(
        boolean sendWireEffort,
        String wireEffort,
        String effectiveEffort,
        boolean captureThinking,
        boolean downgraded
) {
    public static ReasoningDecision nonReasoning() {
        return new ReasoningDecision(false, null, "", false, false);
    }
}
