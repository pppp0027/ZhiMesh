package com.pppp.zhimesh.common.platform.service;

import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;

/**
 * Extension hook bridging graph extraction quota checks and token cost recording
 * to core-owned billing services without coupling {@code knowledge}/{@code worker}
 * modules to core's write-only cost tables.
 */
public interface GraphExtractionQuotaCostHook {

    /**
     * Checks whether the caller has remaining text quota before invoking an LLM
     * for graph extraction. Returns {@code null} if allowed, or an {@link ErrorEnum}
     * describing the quota rejection.
     */
    ErrorEnum checkTextQuota(User user);

    /**
     * Records token usage from one graph extraction / repair round.
     */
    void recordExtractionCost(User user, int tokenCount, boolean freeToken);
}
