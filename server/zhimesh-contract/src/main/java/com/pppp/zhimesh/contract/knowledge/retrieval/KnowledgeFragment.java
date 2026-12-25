package com.pppp.zhimesh.contract.knowledge.retrieval;

import java.util.List;

/**
 * One selected knowledge fragment returned by {@link KnowledgeRetrievalPort}
 * in final ranking order, carrying provenance, scores, routes, and graph element IDs.
 */
public record KnowledgeFragment(
        String text,
        int rank,
        String contentType,
        boolean graphProvenanceAmbiguous,
        KnowledgeSourceRef source,
        KnowledgeFragmentScores scores,
        List<String> matchedRoutes,
        List<String> graphElementIds) {

    public static final String CONTENT_TYPE_ORIGINAL_SEGMENT = "original_segment";
    public static final String CONTENT_TYPE_GRAPH_RELATION = "graph_relation";

    public KnowledgeFragment {
        contentType = contentType == null || contentType.isBlank()
                ? CONTENT_TYPE_ORIGINAL_SEGMENT
                : contentType;
        matchedRoutes = matchedRoutes == null ? List.of() : List.copyOf(matchedRoutes);
        graphElementIds = graphElementIds == null ? List.of() : List.copyOf(graphElementIds);
    }
}
