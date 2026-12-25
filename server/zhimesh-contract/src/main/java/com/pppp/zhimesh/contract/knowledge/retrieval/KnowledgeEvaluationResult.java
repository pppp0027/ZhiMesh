package com.pppp.zhimesh.contract.knowledge.retrieval;

import com.pppp.zhimesh.contract.knowledge.dto.RagEvaluationCandidateResp;
import com.pppp.zhimesh.contract.knowledge.dto.RagEvaluationRouteResp;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure business evaluation retrieval projection returned by {@link KnowledgeRetrievalPort#evaluate}.
 */
public record KnowledgeEvaluationResult(
        KnowledgeRetrievalStatus status,
        List<KnowledgeFragment> selectedFragments,
        Set<KnowledgeRetrievalRoute> effectiveRoutes,
        List<String> retrievedDocumentIds,
        List<String> retrievedDocumentNames,
        List<String> retrievedSegmentIds,
        List<RagEvaluationCandidateResp> candidates,
        List<RagEvaluationRouteResp> routes,
        Map<String, Object> rerank,
        Map<String, Object> graphTrace,
        Map<String, Object> intent,
        List<Float> queryEmbedding,
        long retrievalMs,
        boolean noEvidence,
        boolean rerankerUsed,
        String failureCode,
        String failureMessage) {

    public KnowledgeEvaluationResult {
        status = status == null ? KnowledgeRetrievalStatus.NO_HIT : status;
        selectedFragments = selectedFragments == null ? List.of() : List.copyOf(selectedFragments);
        effectiveRoutes = effectiveRoutes == null ? Set.of() : Set.copyOf(effectiveRoutes);
        retrievedDocumentIds = retrievedDocumentIds == null ? List.of() : List.copyOf(retrievedDocumentIds);
        retrievedDocumentNames = retrievedDocumentNames == null ? List.of() : List.copyOf(retrievedDocumentNames);
        retrievedSegmentIds = retrievedSegmentIds == null ? List.of() : List.copyOf(retrievedSegmentIds);
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
        routes = routes == null ? List.of() : List.copyOf(routes);
    }

    public static KnowledgeEvaluationResult unauthorized() {
        return new KnowledgeEvaluationResult(
                KnowledgeRetrievalStatus.UNAUTHORIZED,
                List.of(), Set.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), null, null, null, null,
                0L, false, false, "UNAUTHORIZED", "Admin privileges required for retrieval evaluation");
    }

    public static KnowledgeEvaluationResult failed(String failureCode, String failureMessage) {
        return new KnowledgeEvaluationResult(
                KnowledgeRetrievalStatus.FAILED,
                List.of(), Set.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), null, null, null, null,
                0L, false, false, failureCode, failureMessage);
    }
}
