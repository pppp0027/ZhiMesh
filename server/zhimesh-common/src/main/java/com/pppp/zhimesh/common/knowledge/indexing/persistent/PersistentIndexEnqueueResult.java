package com.pppp.zhimesh.common.knowledge.indexing.persistent;

/**
 * Result of enqueuing one persistent indexing task: indicates whether a new
 * task row was created or an existing idempotent/active task was returned.
 */
public record PersistentIndexEnqueueResult(
        PersistentIndexTask task,
        boolean created,
        String batchUuid) {
}
