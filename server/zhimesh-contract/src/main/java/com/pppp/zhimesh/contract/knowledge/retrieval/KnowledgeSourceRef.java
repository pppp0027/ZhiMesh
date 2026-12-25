package com.pppp.zhimesh.contract.knowledge.retrieval;

import java.util.List;

/** Stable provenance identifiers for a retrieved knowledge fragment. */
public record KnowledgeSourceRef(
        String kbUuid,
        String kbTitle,
        String kbItemUuid,
        String chunkUuid,
        String embeddingId,
        List<String> sourceDocumentIds,
        List<String> sourceSegmentIds) {

    public KnowledgeSourceRef {
        sourceDocumentIds = sourceDocumentIds == null ? List.of() : List.copyOf(sourceDocumentIds);
        sourceSegmentIds = sourceSegmentIds == null ? List.of() : List.copyOf(sourceSegmentIds);
    }
}
