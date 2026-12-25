package com.pppp.zhimesh.common.platform.rag;

import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import dev.langchain4j.rag.content.retriever.ContentRetriever;

import java.util.List;
import java.util.Set;

/**
 * Shared abstraction for BM25 full-text retrievers that record query terms and hit provenance.
 */
public interface Bm25EvidenceRetriever extends ContentRetriever {

    List<String> getRetrievedTerms();

    List<KnowledgeTypedReferences.Bm25HitReference> getRetrievedHits();

    void retainRetrievedHits(Set<String> acceptedChunkUuids);
}
