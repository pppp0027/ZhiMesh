package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import java.time.LocalDateTime;

/**
 * Immutable snapshot of one row in {@code adi_knowledge_base_index_task}.
 */
public record PersistentIndexTask(
        long id,
        String uuid,
        String batchUuid,
        long kbId,
        String kbUuid,
        long ownerId,
        long kbItemId,
        String kbItemUuid,
        String targetVersion,
        long rebuildGeneration,
        IndexTaskType indexType,
        String configVersion,
        String idempotencyKey,
        long requestedByUserId,
        String requestedByUserUuid,
        boolean requestedByAdmin,
        String traceId,
        IndexTaskStatus status,
        int attempt,
        int maxAttempts,
        LocalDateTime availableAt,
        String workerId,
        LocalDateTime leaseExpiresAt,
        long claimEpoch,
        String artifactBuildUuid,
        String errorType,
        String errorMessage,
        LocalDateTime startedAt,
        LocalDateTime completedAt,
        LocalDateTime createTime,
        LocalDateTime updateTime) {
}
