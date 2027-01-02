package com.pppp.zhimesh.common.chat.validation;

import com.pppp.zhimesh.common.chat.dto.AskReq;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class AskReqValidatorTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void acceptsCharacterOnlyRequest() {
        AskReq req = request();
        req.setCharacterUuid("12345678123442348123123456789012");

        assertThat(validator.validate(req)).isEmpty();
    }

    @Test
    void acceptsConversationOnlyRequest() {
        AskReq req = request();
        req.setConversationUuid("12345678123442348123123456789012");

        assertThat(validator.validate(req)).isEmpty();
    }

    @Test
    void rejectsMissingOrMalformedContextUuid() {
        AskReq missing = request();
        AskReq malformed = request();
        malformed.setConversationUuid("not-a-uuid");

        assertThat(validator.validate(missing)).hasSize(1);
        assertThat(validator.validate(malformed)).isNotEmpty();
    }

    @Test
    void acceptsValidReasoningEffortValuesAndRejectsInvalidOnes() {
        for (String valid : new String[]{null, "", "off", "low", "medium", "high", " HIGH "}) {
            AskReq req = request();
            req.setConversationUuid("12345678123442348123123456789012");
            req.setReasoningEffort(valid);
            assertThat(validator.validate(req))
                    .as("reasoningEffort=%s should be valid", valid)
                    .isEmpty();
        }

        for (String invalid : new String[]{"none", "ultra", "enabled"}) {
            AskReq req = request();
            req.setConversationUuid("12345678123442348123123456789012");
            req.setReasoningEffort(invalid);
            assertThat(validator.validate(req))
                    .as("reasoningEffort=%s should be rejected", invalid)
                    .isNotEmpty()
                    .anyMatch(v -> v.getMessage().contains("reasoningEffort"));
        }
    }

    private AskReq request() {
        AskReq req = new AskReq();
        req.setPrompt("hello");
        return req;
    }
}
