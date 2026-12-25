package com.pppp.zhimesh.common.knowledge.retrieval;

import com.pppp.zhimesh.common.knowledge.remote.KnowledgeRetrievalCaller;
import com.pppp.zhimesh.common.knowledge.remote.RoutingKnowledgeRetrievalPort;

/**
 * Boundary port between core callers (chat, tools, workflow, QA) and the
 * knowledge module (local in-process or remote HTTP adapter in S5).
 *
 * <p>Implementations own knowledge-base authorization intersection, retriever
 * assembly, fragment selection/ranking, and typed provenance extraction.
 * Callers receive pure business projections and remain responsible for prompt
 * composition, memory, streaming generation, and message/citation persistence.</p>
 */
public interface KnowledgeRetrievalPort {

    /** Metadata and source reads follow the global retrieval mode. */
    KnowledgeCatalog catalog();

    KnowledgeRetrievalResult retrieve(KnowledgeRetrievalRequest request);

    /**
     * S5-01 caller-aware dispatch so individual call sites (chat, tool, workflow,
     * QA) can be switched progressively between local and remote knowledge service.
     */
    default KnowledgeRetrievalResult retrieveFor(KnowledgeRetrievalCaller caller,
                                                 KnowledgeRetrievalRequest request) {
        return retrieve(request);
    }

    /**
     * Invokes caller-aware routing when backed by {@link RoutingKnowledgeRetrievalPort},
     * while calling {@link #retrieve(KnowledgeRetrievalRequest)} directly on plain
     * implementations and Mockito test doubles.
     */
    static KnowledgeRetrievalResult call(KnowledgeRetrievalPort port,
                                         KnowledgeRetrievalCaller caller,
                                         KnowledgeRetrievalRequest request) {
        if (port instanceof RoutingKnowledgeRetrievalPort routing) {
            return routing.retrieveFor(caller, request);
        }
        return port.retrieve(request);
    }

    default KnowledgeEvaluationResult evaluate(KnowledgeEvaluationRequest request) {
        throw new UnsupportedOperationException("Retrieval evaluation is not implemented by this port");
    }
}
