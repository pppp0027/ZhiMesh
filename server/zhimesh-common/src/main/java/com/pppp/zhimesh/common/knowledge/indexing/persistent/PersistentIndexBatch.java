package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import java.time.LocalDateTime;

/**
 * Immutable snapshot of one row in {@code adi_knowledge_base_index_batch}.
 */
public record PersistentIndexBatch(
        long id,
        String uuid,
        long kbId,
        String kbUuid,
        long ownerId,
        long requestedByUserId,
        String requestedByUserUuid,
        boolean requestedByAdmin,
        String traceId,
        String indexTypes,
        boolean fullKbRebuild,
        long routeProfileGeneration,
        boolean routeProfileSignaled,
        boolean submissionFinished,
        IndexBatchStatus status,
        int expectedTaskCount,
        int completedTaskCount,
        int failedTaskCount,
        int cancelledTaskCount,
        LocalDateTime createTime,
        LocalDateTime updateTime) {
}
