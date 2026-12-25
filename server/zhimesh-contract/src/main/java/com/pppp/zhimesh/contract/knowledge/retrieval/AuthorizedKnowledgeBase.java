package com.pppp.zhimesh.contract.knowledge.retrieval;

/**
 * Metadata of a knowledge base that passed caller authorization intersection.
 * Unauthorized knowledge bases never appear in this projection.
 */
public record AuthorizedKnowledgeBase(
        Long id,
        String uuid,
        String title,
        String remark,
        boolean system,
        Integer rerankTopN,
        boolean strict,
        Integer itemCount) {
}
