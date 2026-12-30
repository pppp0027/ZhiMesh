package com.pppp.zhimesh.knowledge.retrieval;

import com.pppp.zhimesh.knowledge.indexing.vo.EmbeddingIngestParam;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.rag.content.retriever.ContentRetriever;

public interface IRAGService {
    void ingest(Document document, EmbeddingIngestParam params);

    ContentRetriever createRetriever(RetrieverCreateParam param);
}
