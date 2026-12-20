package com.pppp.zhimesh.common.knowledge.retrieval;

/**
 * Local boundary port between core callers (chat, tools, workflow, QA) and the
 * knowledge module.
 *
 * <p>Implementations own knowledge-base authorization intersection, retriever
 * assembly, fragment selection/ranking, and typed provenance extraction.
 * Callers receive pure business projections and remain responsible for prompt
 * composition, memory, streaming generation, and message/citation persistence.</p>
 */
public interface KnowledgeRetrievalPort {

    KnowledgeRetrievalResult retrieve(KnowledgeRetrievalRequest request);

    default KnowledgeEvaluationResult evaluate(KnowledgeEvaluationRequest request) {
        throw new UnsupportedOperationException("Retrieval evaluation is not implemented by this port");
    }
}
