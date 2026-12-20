package com.pppp.zhimesh.common.knowledge.remote;

/**
 * Call sites routed through {@link com.pppp.zhimesh.common.knowledge.retrieval.KnowledgeRetrievalPort}.
 * Used in S5-01 so each caller can be switched independently between local and remote modes.
 */
public enum KnowledgeRetrievalCaller {
    CHARACTER_CHAT,
    TOOL,
    WORKFLOW,
    QA,
    EVALUATION
}
