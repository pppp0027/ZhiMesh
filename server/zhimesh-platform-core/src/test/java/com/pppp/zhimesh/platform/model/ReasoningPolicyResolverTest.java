package com.pppp.zhimesh.platform.model;

import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.model.ModelCapabilities.ThinkingCapability;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ReasoningPolicyResolverTest {

    @Test
    void nonReasoningModelNeverSendsWireEffortOrCapturesThinking() {
        ThinkingCapability none = ThinkingCapability.none();

        for (String requested : new String[]{null, "", "none", "low", "medium", "high"}) {
            for (boolean toolsActive : new boolean[]{false, true}) {
                ReasoningDecision decision = ReasoningPolicyResolver.resolve(none, requested, toolsActive);
                assertThat(decision.sendWireEffort()).isFalse();
                assertThat(decision.wireEffort()).isNull();
                assertThat(decision.effectiveEffort()).isEmpty();
                assertThat(decision.captureThinking()).isFalse();
                assertThat(decision.downgraded()).isFalse();
            }
        }
        assertThat(ReasoningPolicyResolver.resolve((AiModel) null, "high", false))
                .isEqualTo(ReasoningDecision.nonReasoning());
    }

    @Test
    void optionalModeFollowsDefaultAndUserOverride() {
        ThinkingCapability optional = ThinkingCapability.optional(
                List.of("low", "medium", "high"), "none", true);

        ReasoningDecision defaultDecision = ReasoningPolicyResolver.resolve(optional, null, false);
        assertThat(defaultDecision).isEqualTo(new ReasoningDecision(true, "none", "none", false, false));

        assertThat(ReasoningPolicyResolver.resolve(optional, "low", false))
                .isEqualTo(new ReasoningDecision(true, "low", "low", true, false));
        assertThat(ReasoningPolicyResolver.resolve(optional, "medium", true))
                .isEqualTo(new ReasoningDecision(true, "medium", "medium", true, false));
        assertThat(ReasoningPolicyResolver.resolve(optional, "high", false))
                .isEqualTo(new ReasoningDecision(true, "high", "high", true, false));

        ThinkingCapability defaultMedium = ThinkingCapability.optional(
                List.of("low", "medium", "high"), "medium", true);
        assertThat(ReasoningPolicyResolver.resolve(defaultMedium, null, false))
                .isEqualTo(new ReasoningDecision(true, "medium", "medium", true, false));
        assertThat(ReasoningPolicyResolver.resolve(defaultMedium, "none", false))
                .isEqualTo(new ReasoningDecision(true, "none", "none", false, false));
    }

    @Test
    void alwaysOnClampsNoneToDefaultEffort() {
        ThinkingCapability alwaysOn = ThinkingCapability.alwaysOn(
                List.of("low", "medium", "high"), "medium", true);

        assertThat(ReasoningPolicyResolver.resolve(alwaysOn, "none", false))
                .isEqualTo(new ReasoningDecision(true, "medium", "medium", true, false));
        assertThat(ReasoningPolicyResolver.resolve(alwaysOn, null, false))
                .isEqualTo(new ReasoningDecision(true, "medium", "medium", true, false));
        assertThat(ReasoningPolicyResolver.resolve(alwaysOn, "high", true))
                .isEqualTo(new ReasoningDecision(true, "high", "high", true, false));
    }

    @Test
    void incompatibleWithToolsForceDowngradesWhenToolsActive() {
        ThinkingCapability optionalNoTools = ThinkingCapability.optional(
                List.of("low", "medium", "high"), "medium", false);
        ThinkingCapability alwaysOnNoTools = ThinkingCapability.alwaysOn(
                List.of("medium", "high"), "medium", false);

        assertThat(ReasoningPolicyResolver.resolve(optionalNoTools, "high", true))
                .isEqualTo(new ReasoningDecision(true, "none", "none", false, true));
        assertThat(ReasoningPolicyResolver.resolve(alwaysOnNoTools, "high", true))
                .isEqualTo(new ReasoningDecision(true, "none", "none", false, true));
        assertThat(ReasoningPolicyResolver.resolve(optionalNoTools, "high", false))
                .isEqualTo(new ReasoningDecision(true, "high", "high", true, false));
    }

    @Test
    void clampsUnsupportedRequestedEffortToNearestSupportedLevel() {
        ThinkingCapability mediumHigh = ThinkingCapability.optional(
                List.of("medium", "high"), "medium", true);
        assertThat(ReasoningPolicyResolver.resolve(mediumHigh, "low", false))
                .isEqualTo(new ReasoningDecision(true, "medium", "medium", true, false));

        ThinkingCapability lowOnly = ThinkingCapability.alwaysOn(
                List.of("low"), "low", true);
        assertThat(ReasoningPolicyResolver.resolve(lowOnly, "high", false))
                .isEqualTo(new ReasoningDecision(true, "low", "low", true, false));

        ThinkingCapability lowAndHighPreferHigh = ThinkingCapability.optional(
                List.of("low", "high"), "high", true);
        assertThat(ReasoningPolicyResolver.resolve(lowAndHighPreferHigh, "medium", false))
                .isEqualTo(new ReasoningDecision(true, "high", "high", true, false));

        ThinkingCapability lowAndHighDefaultNone = ThinkingCapability.optional(
                List.of("low", "high"), "none", true);
        assertThat(ReasoningPolicyResolver.resolve(lowAndHighDefaultNone, "medium", false))
                .isEqualTo(new ReasoningDecision(true, "low", "low", true, false));
    }

    @Test
    void backgroundSyncUsesNoneForOptionalAndLowestForAlwaysOn() {
        assertThat(ReasoningPolicyResolver.resolveForBackgroundSync(ThinkingCapability.none()))
                .isEqualTo(ReasoningDecision.nonReasoning());

        ThinkingCapability optionalDefaultHigh = ThinkingCapability.optional(
                List.of("low", "medium", "high"), "high", true);
        assertThat(ReasoningPolicyResolver.resolveForBackgroundSync(optionalDefaultHigh))
                .isEqualTo(new ReasoningDecision(true, "none", "none", false, false));

        ThinkingCapability alwaysOnMedHigh = ThinkingCapability.alwaysOn(
                List.of("medium", "high"), "high", true);
        assertThat(ReasoningPolicyResolver.resolveForBackgroundSync(alwaysOnMedHigh))
                .isEqualTo(new ReasoningDecision(true, "medium", "medium", false, false));
    }
}
