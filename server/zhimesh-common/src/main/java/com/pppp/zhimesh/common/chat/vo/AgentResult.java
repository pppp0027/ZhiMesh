package com.pppp.zhimesh.common.chat.vo;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Result of executing a Character in agent mode.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class AgentResult {

    @JsonIgnore
    private String callId;

    /** The agent's text response. */
    private String answer;

    /** Thinking content from reasoning models, may be null. */
    private String thinking;

    /** Input token count. */
    private Integer inputTokens;

    /** Output token count. */
    private Integer outputTokens;

    /** Knowledge retrieval result count. */
    private Integer retrievalCount;

    /** Token limit used by the short-term memory window for this invocation. */
    private Integer memoryWindowMaxTokens;
}
