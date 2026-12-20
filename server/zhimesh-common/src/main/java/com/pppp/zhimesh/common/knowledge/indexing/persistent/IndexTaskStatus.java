package com.pppp.zhimesh.common.knowledge.indexing.persistent;

/**
 * Lifecycle states of a durable indexing task in {@code adi_knowledge_base_index_task}.
 */
public enum IndexTaskStatus {
    PENDING,
    RUNNING,
    RETRY_WAIT,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    public boolean isActive() {
        return this == PENDING || this == RUNNING || this == RETRY_WAIT;
    }

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED;
    }
}
