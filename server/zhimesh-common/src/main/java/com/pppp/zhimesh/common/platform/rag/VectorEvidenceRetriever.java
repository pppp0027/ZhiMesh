package com.pppp.zhimesh.common.platform.rag;

import dev.langchain4j.rag.content.retriever.ContentRetriever;

import java.util.Map;
import java.util.Set;

/**
 * Shared abstraction for vector retrievers that record hit embedding IDs and
 * support post-selection filtering/deduplication.
 */
public interface VectorEvidenceRetriever extends ContentRetriever {

    Map<String, Double> getRetrievedEmbeddingToScore();

    void retainRetrievedEmbeddings(Set<String> acceptedEmbeddingIds);
}
