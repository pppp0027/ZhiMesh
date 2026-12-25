package com.pppp.zhimesh.contract.knowledge.retrieval;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Request contract for {@link KnowledgeRetrievalPort}.
 * Carries verified caller identity, candidate knowledge base identifiers,
 * query wording, retrieval strategy, and optional trace correlation.
 */
public record KnowledgeRetrievalRequest(
        KnowledgePrincipal principal,
        List<Long> candidateKbIds,
        Set<Long> allowedSystemKbIds,
        Set<String> candidateKbUuids,
        String rawQuery,
        String query,
        KnowledgeRetrievalStrategy strategy,
        String traceId) {

    public KnowledgeRetrievalRequest {
        principal = principal == null ? KnowledgePrincipal.anonymous() : principal;
        candidateKbIds = copyLongList(candidateKbIds);
        allowedSystemKbIds = copyLongSet(allowedSystemKbIds);
        candidateKbUuids = copyStringSet(candidateKbUuids);
        strategy = strategy == null ? KnowledgeRetrievalStrategy.builder().build() : strategy;
    }

    public boolean hasCandidates() {
        return !candidateKbIds.isEmpty()
                || !allowedSystemKbIds.isEmpty()
                || !candidateKbUuids.isEmpty();
    }

    public static Builder builder() {
        return new Builder();
    }

    private static List<Long> copyLongList(Collection<Long> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return List.copyOf(values.stream().filter(Objects::nonNull).distinct().toList());
    }

    private static Set<Long> copyLongSet(Collection<Long> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        LinkedHashSet<Long> set = new LinkedHashSet<>();
        values.stream().filter(Objects::nonNull).forEach(set::add);
        return Set.copyOf(set);
    }

    private static Set<String> copyStringSet(Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return Set.of();
        }
        LinkedHashSet<String> set = new LinkedHashSet<>();
        values.stream().filter(Objects::nonNull)
                .map(String::trim)
                .filter(item -> !item.isEmpty())
                .forEach(set::add);
        return Set.copyOf(set);
    }

    public static final class Builder {
        private KnowledgePrincipal principal;
        private List<Long> candidateKbIds = List.of();
        private Set<Long> allowedSystemKbIds = Set.of();
        private Set<String> candidateKbUuids = Set.of();
        private String rawQuery;
        private String query;
        private KnowledgeRetrievalStrategy strategy;
        private String traceId;

        public Builder principal(KnowledgePrincipal principal) {
            this.principal = principal;
            return this;
        }

        public Builder candidateKbIds(List<Long> candidateKbIds) {
            this.candidateKbIds = candidateKbIds;
            return this;
        }

        public Builder allowedSystemKbIds(Set<Long> allowedSystemKbIds) {
            this.allowedSystemKbIds = allowedSystemKbIds;
            return this;
        }

        public Builder candidateKbUuids(Set<String> candidateKbUuids) {
            this.candidateKbUuids = candidateKbUuids;
            return this;
        }

        public Builder rawQuery(String rawQuery) {
            this.rawQuery = rawQuery;
            return this;
        }

        public Builder query(String query) {
            this.query = query;
            return this;
        }

        public Builder strategy(KnowledgeRetrievalStrategy strategy) {
            this.strategy = strategy;
            return this;
        }

        public Builder traceId(String traceId) {
            this.traceId = traceId;
            return this;
        }

        public KnowledgeRetrievalRequest build() {
            return new KnowledgeRetrievalRequest(
                    principal, candidateKbIds, allowedSystemKbIds, candidateKbUuids,
                    rawQuery, query, strategy, traceId);
        }
    }
}
