package com.pppp.zhimesh.contract.knowledge.retrieval;

/**
 * Marker sub-interface for {@link KnowledgeRetrievalPort} implementations (such as
 * {@code RoutingKnowledgeRetrievalPort}) that explicitly support caller-aware dispatch
 * via {@link #retrieveFor(com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller, KnowledgeRetrievalRequest)}.
 */
public interface CallerAwareKnowledgeRetrievalPort extends KnowledgeRetrievalPort {
}
