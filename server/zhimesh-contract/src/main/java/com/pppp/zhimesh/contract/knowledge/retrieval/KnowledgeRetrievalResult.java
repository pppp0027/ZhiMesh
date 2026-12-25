package com.pppp.zhimesh.contract.knowledge.retrieval;

import java.util.List;

/**
 * Pure business result returned by {@link KnowledgeRetrievalPort}.
 * Keeps LangChain4j content objects, retrievers, and DB entities behind the boundary.
 */
public record KnowledgeRetrievalResult(
        KnowledgeRetrievalStatus status,
        List<AuthorizedKnowledgeBase> authorizedKnowledgeBases,
        List<KnowledgeFragment> fragments,
        KnowledgeTypedReferences references,
        boolean retrievalExecuted,
        String failureCode,
        String failureMessage) {

    public KnowledgeRetrievalResult {
        status = status == null ? KnowledgeRetrievalStatus.NO_HIT : status;
        authorizedKnowledgeBases = authorizedKnowledgeBases == null
                ? List.of() : List.copyOf(authorizedKnowledgeBases);
        fragments = fragments == null ? List.of() : List.copyOf(fragments);
        references = references == null ? KnowledgeTypedReferences.empty() : references;
    }

    public static KnowledgeRetrievalResult hit(List<AuthorizedKnowledgeBase> authorizedKnowledgeBases,
                                               List<KnowledgeFragment> fragments,
                                               KnowledgeTypedReferences references) {
        return new KnowledgeRetrievalResult(
                KnowledgeRetrievalStatus.HIT,
                authorizedKnowledgeBases,
                fragments,
                references,
                true,
                null,
                null);
    }

    public static KnowledgeRetrievalResult noHit(List<AuthorizedKnowledgeBase> authorizedKnowledgeBases,
                                                 boolean retrievalExecuted) {
        return new KnowledgeRetrievalResult(
                KnowledgeRetrievalStatus.NO_HIT,
                authorizedKnowledgeBases,
                List.of(),
                KnowledgeTypedReferences.empty(),
                retrievalExecuted,
                null,
                null);
    }

    public static KnowledgeRetrievalResult unauthorized() {
        return new KnowledgeRetrievalResult(
                KnowledgeRetrievalStatus.UNAUTHORIZED,
                List.of(),
                List.of(),
                KnowledgeTypedReferences.empty(),
                false,
                "UNAUTHORIZED",
                "Caller has no read access to the candidate knowledge bases");
    }

    public static KnowledgeRetrievalResult failed(List<AuthorizedKnowledgeBase> authorizedKnowledgeBases,
                                                  String failureCode,
                                                  String failureMessage) {
        return new KnowledgeRetrievalResult(
                KnowledgeRetrievalStatus.FAILED,
                authorizedKnowledgeBases,
                List.of(),
                KnowledgeTypedReferences.empty(),
                true,
                failureCode,
                failureMessage);
    }
}
