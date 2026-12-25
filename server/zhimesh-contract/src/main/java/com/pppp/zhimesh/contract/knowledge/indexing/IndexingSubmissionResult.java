package com.pppp.zhimesh.contract.knowledge.indexing;

import java.util.Set;

/**
 * Outcome of submitting indexing tasks via {@link IndexingTaskPort}.
 */
public record IndexingSubmissionResult(
        boolean submitted,
        int itemCount,
        Set<String> affectedKbUuids,
        String batchUuid,
        String taskUuid,
        boolean deduplicated) {

    public IndexingSubmissionResult(boolean submitted, int itemCount, Set<String> affectedKbUuids) {
        this(submitted, itemCount, affectedKbUuids, null, null, false);
    }

    public IndexingSubmissionResult {
        affectedKbUuids = affectedKbUuids == null ? Set.of() : Set.copyOf(affectedKbUuids);
    }
}
