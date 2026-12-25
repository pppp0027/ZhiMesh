package com.pppp.zhimesh.contract.knowledge.retrieval;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;

import java.util.EnumSet;
import java.util.Set;

/**
 * Pure strategy parameters for {@link KnowledgeRetrievalPort}.
 * Keeps LangChain4j retrievers, rerankers, and token estimators behind the port.
 */
public record KnowledgeRetrievalStrategy(
        Set<KnowledgeRetrievalRoute> routes,
        int maxResults,
        double minScore,
        Integer rerankTopN,
        boolean rerankEnabled,
        boolean rerankSingleCandidate,
        boolean relevanceGateEnabled,
        boolean strict,
        boolean scopePreflightEnabled,
        boolean dedicatedSingleKbScope,
        boolean intentRoutingEnabled,
        boolean useAllAvailableRoutes,
        Integer maxInputTokens,
        String modelPlatform,
        String modelName,
        String systemMessage) {

    public KnowledgeRetrievalStrategy {
        routes = routes == null || routes.isEmpty()
                ? Set.of()
                : Set.copyOf(EnumSet.copyOf(routes));
        maxResults = maxResults <= 0 ? 3 : maxResults;
        if (minScore < 0D || minScore > 1D) {
            minScore = ZhiMeshConstant.RAG_RETRIEVE_MIN_SCORE_DEFAULT;
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Set<KnowledgeRetrievalRoute> routes = Set.of(KnowledgeRetrievalRoute.VECTOR);
        private int maxResults = 3;
        private double minScore = ZhiMeshConstant.RAG_RETRIEVE_MIN_SCORE_DEFAULT;
        private Integer rerankTopN;
        private boolean rerankEnabled = true;
        private boolean rerankSingleCandidate = true;
        private boolean relevanceGateEnabled = true;
        private boolean strict;
        private boolean scopePreflightEnabled = true;
        private boolean dedicatedSingleKbScope;
        private boolean intentRoutingEnabled;
        private boolean useAllAvailableRoutes;
        private Integer maxInputTokens;
        private String modelPlatform;
        private String modelName;
        private String systemMessage;

        public Builder routes(Set<KnowledgeRetrievalRoute> routes) {
            this.routes = routes;
            return this;
        }

        public Builder maxResults(int maxResults) {
            this.maxResults = maxResults;
            return this;
        }

        public Builder minScore(double minScore) {
            this.minScore = minScore;
            return this;
        }

        public Builder rerankTopN(Integer rerankTopN) {
            this.rerankTopN = rerankTopN;
            return this;
        }

        public Builder rerankEnabled(boolean rerankEnabled) {
            this.rerankEnabled = rerankEnabled;
            return this;
        }

        public Builder rerankSingleCandidate(boolean rerankSingleCandidate) {
            this.rerankSingleCandidate = rerankSingleCandidate;
            return this;
        }

        public Builder relevanceGateEnabled(boolean relevanceGateEnabled) {
            this.relevanceGateEnabled = relevanceGateEnabled;
            return this;
        }

        public Builder strict(boolean strict) {
            this.strict = strict;
            return this;
        }

        public Builder scopePreflightEnabled(boolean scopePreflightEnabled) {
            this.scopePreflightEnabled = scopePreflightEnabled;
            return this;
        }

        public Builder dedicatedSingleKbScope(boolean dedicatedSingleKbScope) {
            this.dedicatedSingleKbScope = dedicatedSingleKbScope;
            return this;
        }

        public Builder intentRoutingEnabled(boolean intentRoutingEnabled) {
            this.intentRoutingEnabled = intentRoutingEnabled;
            return this;
        }

        public Builder useAllAvailableRoutes(boolean useAllAvailableRoutes) {
            this.useAllAvailableRoutes = useAllAvailableRoutes;
            return this;
        }

        public Builder maxInputTokens(Integer maxInputTokens) {
            this.maxInputTokens = maxInputTokens;
            return this;
        }

        public Builder modelPlatform(String modelPlatform) {
            this.modelPlatform = modelPlatform;
            return this;
        }

        public Builder modelName(String modelName) {
            this.modelName = modelName;
            return this;
        }

        public Builder systemMessage(String systemMessage) {
            this.systemMessage = systemMessage;
            return this;
        }

        public KnowledgeRetrievalStrategy build() {
            return new KnowledgeRetrievalStrategy(
                    routes, maxResults, minScore, rerankTopN, rerankEnabled,
                    rerankSingleCandidate, relevanceGateEnabled, strict,
                    scopePreflightEnabled, dedicatedSingleKbScope,
                    intentRoutingEnabled, useAllAvailableRoutes,
                    maxInputTokens, modelPlatform, modelName, systemMessage);
        }
    }
}
