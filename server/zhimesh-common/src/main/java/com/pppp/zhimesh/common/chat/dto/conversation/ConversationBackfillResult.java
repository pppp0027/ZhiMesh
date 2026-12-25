package com.pppp.zhimesh.common.chat.dto.conversation;

public record ConversationBackfillResult(
        long scannedCount,
        long updatedCount,
        long skippedCount,
        long failedCount) {
}
