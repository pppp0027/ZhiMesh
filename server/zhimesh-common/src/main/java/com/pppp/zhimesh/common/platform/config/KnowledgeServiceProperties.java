package com.pppp.zhimesh.common.platform.config;

import com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * S5-01 configuration controlling local vs remote {@code zhimesh-knowledge}
 * retrieval/write/indexing routing, internal authentication, timeouts, and per-caller overrides.
 */
@Data
@Configuration
@ConfigurationProperties("zhimesh.knowledge")
public class KnowledgeServiceProperties {

    /** Global default routing mode for retrieval: {@code local} (default) or {@code remote}. */
    private String mode = "local";

    /** S5-02 routing mode for indexing submission/progress: {@code local} (default) or {@code remote}. */
    private String indexingMode = "local";

    /** S5-02 routing mode for KB/item write mutations: {@code local} (default) or {@code remote}. */
    private String writeMode = "local";

    /** Private base URL of the standalone knowledge service, e.g. {@code http://knowledge:9997}. */
    private String baseUrl = "";

    /** Shared service-to-service token verified with constant-time comparison (never hardcoded). */
    private String internalToken = "";

    /** HTTP connect timeout in milliseconds for core -> knowledge calls. */
    private long connectTimeoutMs = 2_000L;

    /** HTTP read/request timeout in milliseconds for core -> knowledge calls. */
    private long readTimeoutMs = 10_000L;

    /** Total remaining-time budget propagated via {@code X-Remaining-Budget-Ms}. */
    private long callBudgetMs = 10_000L;

    /** Optional per-caller overrides ({@code local} or {@code remote}; blank inherits {@link #mode}). */
    private RetrievalCallers retrievalCallers = new RetrievalCallers();

    @Data
    public static class RetrievalCallers {
        private String characterChat = "";
        private String tool = "";
        private String workflow = "";
        private String qa = "";
        private String evaluation = "";
    }

    public boolean isRemote() {
        return "remote".equalsIgnoreCase(mode == null ? "" : mode.trim());
    }

    public boolean isRemoteFor(KnowledgeRetrievalCaller caller) {
        String effective = mode;
        if (caller != null && retrievalCallers != null) {
            String override = switch (caller) {
                case CHARACTER_CHAT -> retrievalCallers.getCharacterChat();
                case TOOL -> retrievalCallers.getTool();
                case WORKFLOW -> retrievalCallers.getWorkflow();
                case QA -> retrievalCallers.getQa();
                case EVALUATION -> retrievalCallers.getEvaluation();
            };
            if (override != null && !override.isBlank()) {
                effective = override;
            }
        }
        return "remote".equalsIgnoreCase(effective == null ? "" : effective.trim());
    }

    public boolean isRemoteIndexing() {
        return "remote".equalsIgnoreCase(indexingMode == null ? "" : indexingMode.trim());
    }

    public boolean isRemoteWrite() {
        return "remote".equalsIgnoreCase(writeMode == null ? "" : writeMode.trim());
    }
}
