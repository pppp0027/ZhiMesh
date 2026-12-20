package com.pppp.zhimesh.common.knowledge.indexing.persistent;

import com.pppp.zhimesh.common.cosntant.ZhiMeshConstant;

/**
 * Index build kinds tracked by the persistent indexing task queue.
 */
public enum IndexTaskType {
    EMBEDDING,
    GRAPH,
    FULLTEXT;

    public static IndexTaskType fromLegacyType(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase();
        return switch (normalized) {
            case ZhiMeshConstant.DOC_INDEX_TYPE_EMBEDDING -> EMBEDDING;
            case ZhiMeshConstant.DOC_INDEX_TYPE_GRAPHICAL, "graph" -> GRAPH;
            case ZhiMeshConstant.DOC_INDEX_TYPE_FULLTEXT, "bm25" -> FULLTEXT;
            default -> null;
        };
    }
}
