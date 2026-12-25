package com.pppp.zhimesh.common.platform.rag;

import com.pppp.zhimesh.common.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.contract.knowledge.dto.GraphEdge;
import com.pppp.zhimesh.contract.knowledge.dto.GraphVertex;
import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Extracts typed business references ({@link KnowledgeTypedReferences}) from
 * {@link RetrieverWrapper} instances using only shared {@code platform.rag}
 * evidence-retriever interfaces.
 */
public final class KnowledgeWrapperReferenceExtractor {

    private static final String EMBEDDING_ID_KEY = "embedding_id";

    private KnowledgeWrapperReferenceExtractor() {
    }

    public static KnowledgeTypedReferences extractFromKnowledgeWrappers(List<RetrieverWrapper> wrappers) {
        if (wrappers == null || wrappers.isEmpty()) {
            return KnowledgeTypedReferences.empty();
        }
        List<RetrieverWrapper> kbOnly = wrappers.stream()
                .filter(w -> w != null && ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE.equals(w.getContentFrom()))
                .toList();
        if (kbOnly.isEmpty()) {
            return KnowledgeTypedReferences.empty();
        }

        Map<String, Double> embeddingScores = new LinkedHashMap<>();
        LinkedHashSet<String> graphEntities = new LinkedHashSet<>();
        List<GraphVertex> graphVertices = new ArrayList<>();
        List<GraphEdge> graphEdges = new ArrayList<>();
        LinkedHashSet<String> bm25Terms = new LinkedHashSet<>();
        List<KnowledgeTypedReferences.Bm25HitReference> bm25Hits = new ArrayList<>();

        for (RetrieverWrapper wrapper : kbOnly) {
            if (wrapper.getRetriever() == null) {
                continue;
            }
            for (ContentRetriever sourceRetriever : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                if (sourceRetriever instanceof VectorEvidenceRetriever vectorRetriever) {
                    Map<String, Double> hits = vectorRetriever.getRetrievedEmbeddingToScore();
                    if (hits != null) {
                        hits.forEach((id, score) -> {
                            if (StringUtils.isNotBlank(id) && score != null) {
                                embeddingScores.merge(id, score, Math::max);
                            }
                        });
                    }
                } else if (sourceRetriever instanceof GraphEvidenceRetriever graphRetriever) {
                    RefGraphDto graphRef = graphRetriever.getGraphRef();
                    if (graphRef != null) {
                        if (graphRef.getEntitiesFromQuestion() != null) {
                            graphEntities.addAll(graphRef.getEntitiesFromQuestion());
                        }
                        if (graphRef.getVertices() != null) {
                            graphVertices.addAll(graphRef.getVertices());
                        }
                        if (graphRef.getEdges() != null) {
                            graphEdges.addAll(graphRef.getEdges());
                        }
                    }
                } else if (sourceRetriever instanceof Bm25EvidenceRetriever bm25Retriever) {
                    if (bm25Retriever.getRetrievedTerms() != null) {
                        bm25Terms.addAll(bm25Retriever.getRetrievedTerms());
                    }
                    if (bm25Retriever.getRetrievedHits() != null) {
                        bm25Hits.addAll(bm25Retriever.getRetrievedHits());
                    }
                }
            }
        }

        List<KnowledgeTypedReferences.VectorReference> vectorRefs = new ArrayList<>();
        LinkedHashSet<String> emittedEmbeddingIds = new LinkedHashSet<>();
        for (RetrieverWrapper wrapper : kbOnly) {
            List<Content> contents = wrapper.getResponse();
            if (contents == null) {
                continue;
            }
            for (Content content : contents) {
                if (content == null || content.textSegment() == null || content.textSegment().metadata() == null) {
                    continue;
                }
                Metadata metadata = content.textSegment().metadata();
                String embeddingId = metadata.getString(EMBEDDING_ID_KEY);
                if (StringUtils.isNotBlank(embeddingId)
                        && embeddingScores.containsKey(embeddingId)
                        && emittedEmbeddingIds.add(embeddingId)) {
                    vectorRefs.add(new KnowledgeTypedReferences.VectorReference(
                            embeddingId,
                            embeddingScores.get(embeddingId),
                            metadata.getString(ZhiMeshConstant.MetadataKey.KB_UUID),
                            metadata.getString(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID),
                            metadata.getString(ZhiMeshConstant.MetadataKey.CHUNK_UUID)));
                }
            }
        }
        embeddingScores.forEach((embeddingId, score) -> {
            if (emittedEmbeddingIds.add(embeddingId)) {
                vectorRefs.add(new KnowledgeTypedReferences.VectorReference(
                        embeddingId, score, null, null, null));
            }
        });

        return new KnowledgeTypedReferences(
                vectorRefs,
                new KnowledgeTypedReferences.GraphReference(
                        new ArrayList<>(graphEntities), graphVertices, graphEdges),
                new KnowledgeTypedReferences.Bm25Reference(
                        new ArrayList<>(bm25Terms), bm25Hits));
    }
}
