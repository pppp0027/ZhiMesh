package com.pppp.zhimesh.common.platform.rag;

import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import dev.langchain4j.rag.content.retriever.ContentRetriever;

/**
 * Shared abstraction for graph retrievers that record retrieved graph reference snapshots.
 */
public interface GraphEvidenceRetriever extends ContentRetriever {

    RefGraphDto getGraphRef();
}
