package com.pppp.zhimesh.common.platform.rag;

import dev.langchain4j.rag.content.retriever.ContentRetriever;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared abstraction for composite/deduplicating retrievers that wrap one or
 * more underlying source {@link ContentRetriever} instances.
 */
public interface CompositeContentRetriever extends ContentRetriever {

    List<ContentRetriever> getSourceRetrievers();

    static List<ContentRetriever> unwrap(ContentRetriever retriever) {
        if (retriever == null) {
            return List.of();
        }
        if (retriever instanceof CompositeContentRetriever composite) {
            List<ContentRetriever> unwrapped = new ArrayList<>();
            for (ContentRetriever source : composite.getSourceRetrievers()) {
                unwrapped.addAll(unwrap(source));
            }
            return unwrapped;
        }
        return List.of(retriever);
    }
}
