package com.pppp.zhimesh.common.knowledge.indexing;

/**
 * Current indexing completion snapshot returned by {@link IndexingTaskPort}.
 */
public record IndexingProgressResult(
        boolean finished,
        String kbUuid,
        Long ownerId) {
}
