package com.pppp.zhimesh.common.knowledge.indexing.persistent;

/**
 * Lifecycle states of a persistent indexing batch in {@code adi_knowledge_base_index_batch}.
 */
public enum IndexBatchStatus {
    OPEN,
    COMPLETED,
    PARTIAL_FAILED,
    FAILED,
    CANCELLED
}
