package com.pppp.zhimesh.contract.knowledge.retrieval;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Per-route and fused ranking scores associated with a retrieved fragment. */
public record KnowledgeFragmentScores(
        Double vectorScore,
        Double bm25Score,
        Double rrfScore,
        Double rerankScore,
        Map<String, Integer> routeRanks) {

    public KnowledgeFragmentScores {
        routeRanks = routeRanks == null || routeRanks.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(routeRanks));
    }
}
