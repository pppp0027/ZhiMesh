package com.pppp.zhimesh.common.knowledge.indexing;

import java.util.Set;

/**
 * Outcome of submitting indexing tasks via {@link IndexingTaskPort}.
 */
public record IndexingSubmissionResult(
        boolean submitted,
        int itemCount,
        Set<String> affectedKbUuids) {

    public IndexingSubmissionResult {
        affectedKbUuids = affectedKbUuids == null ? Set.of() : Set.copyOf(affectedKbUuids);
    }
}
