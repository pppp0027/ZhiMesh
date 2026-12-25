package com.pppp.zhimesh.contract.knowledge.retrieval;

import java.util.EnumSet;
import java.util.Set;

/**
 * Admin evaluation retrieval request passed across {@link KnowledgeRetrievalPort}.
 * Keeps evaluation diagnostics (candidates, per-route traces, rerank & intent echo)
 * behind the knowledge boundary while requiring an authenticated admin principal.
 */
public record KnowledgeEvaluationRequest(
        KnowledgePrincipal principal,
        String kbUuid,
        String question,
        Set<KnowledgeRetrievalRoute> routes,
        boolean intentRouting,
        Boolean useReranker,
        int maxResults,
        int maxInputTokens,
        boolean includeQueryEmbedding,
        String traceId) {

    public KnowledgeEvaluationRequest {
        principal = principal == null ? KnowledgePrincipal.anonymous() : principal;
        routes = routes == null || routes.isEmpty()
                ? Set.of()
                : Set.copyOf(EnumSet.copyOf(routes));
        maxResults = Math.max(1, maxResults);
        maxInputTokens = Math.max(1, maxInputTokens);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private KnowledgePrincipal principal;
        private String kbUuid;
        private String question;
        private Set<KnowledgeRetrievalRoute> routes = Set.of();
        private boolean intentRouting;
        private Boolean useReranker;
        private int maxResults = 3;
        private int maxInputTokens = 8192;
        private boolean includeQueryEmbedding;
        private String traceId;

        public Builder principal(KnowledgePrincipal principal) {
            this.principal = principal;
            return this;
        }

        public Builder kbUuid(String kbUuid) {
            this.kbUuid = kbUuid;
            return this;
        }

        public Builder question(String question) {
            this.question = question;
            return this;
        }

        public Builder routes(Set<KnowledgeRetrievalRoute> routes) {
            this.routes = routes;
            return this;
        }

        public Builder intentRouting(boolean intentRouting) {
            this.intentRouting = intentRouting;
            return this;
        }

        public Builder useReranker(Boolean useReranker) {
            this.useReranker = useReranker;
            return this;
        }

        public Builder maxResults(int maxResults) {
            this.maxResults = maxResults;
            return this;
        }

        public Builder maxInputTokens(int maxInputTokens) {
            this.maxInputTokens = maxInputTokens;
            return this;
        }

        public Builder includeQueryEmbedding(boolean includeQueryEmbedding) {
            this.includeQueryEmbedding = includeQueryEmbedding;
            return this;
        }

        public Builder traceId(String traceId) {
            this.traceId = traceId;
            return this;
        }

        public KnowledgeEvaluationRequest build() {
            return new KnowledgeEvaluationRequest(
                    principal, kbUuid, question, routes, intentRouting,
                    useReranker, maxResults, maxInputTokens, includeQueryEmbedding, traceId);
        }
    }
}
