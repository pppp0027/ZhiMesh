package com.pppp.zhimesh.common.knowledge.retrieval;

import com.pppp.zhimesh.common.dto.RefGraphDto;
import com.pppp.zhimesh.common.rag.bm25.Bm25ContentRetriever;
import com.pppp.zhimesh.common.vo.GraphEdge;
import com.pppp.zhimesh.common.vo.GraphVertex;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Typed citation payload aligned with selected knowledge fragments, retaining
 * vector matches, graph elements, and BM25 query terms and hits.
 */
public record KnowledgeTypedReferences(
        List<VectorReference> vectorRefs,
        GraphReference graphRef,
        Bm25Reference bm25Ref) {

    public KnowledgeTypedReferences {
        vectorRefs = vectorRefs == null ? List.of() : List.copyOf(vectorRefs);
        graphRef = graphRef == null ? GraphReference.empty() : graphRef;
        bm25Ref = bm25Ref == null ? Bm25Reference.empty() : bm25Ref;
    }

    public static KnowledgeTypedReferences empty() {
        return new KnowledgeTypedReferences(List.of(), GraphReference.empty(), Bm25Reference.empty());
    }

    public boolean hasVectorRefs() {
        return !vectorRefs.isEmpty();
    }

    public boolean hasGraphRefs() {
        return !graphRef.isEmpty();
    }

    public boolean hasBm25Refs() {
        return !bm25Ref.isEmpty();
    }

    public Map<String, Double> toEmbeddingScoreMap() {
        if (vectorRefs.isEmpty()) {
            return Map.of();
        }
        Map<String, Double> scores = new LinkedHashMap<>();
        for (VectorReference ref : vectorRefs) {
            if (ref.embeddingId() != null && !ref.embeddingId().isBlank()) {
                scores.putIfAbsent(ref.embeddingId(), ref.score());
            }
        }
        return Collections.unmodifiableMap(scores);
    }

    public record VectorReference(
            String embeddingId,
            double score,
            String kbUuid,
            String kbItemUuid,
            String chunkUuid) {
    }

    public record GraphReference(
            List<String> entitiesFromQuestion,
            List<GraphVertex> vertices,
            List<GraphEdge> edges) {

        public GraphReference {
            entitiesFromQuestion = entitiesFromQuestion == null ? List.of() : List.copyOf(entitiesFromQuestion);
            vertices = vertices == null ? List.of() : List.copyOf(vertices);
            edges = edges == null ? List.of() : List.copyOf(edges);
        }

        public static GraphReference empty() {
            return new GraphReference(List.of(), List.of(), List.of());
        }

        public boolean isEmpty() {
            return vertices.isEmpty() && edges.isEmpty();
        }

        public RefGraphDto toRefGraphDto() {
            return RefGraphDto.builder()
                    .entitiesFromQuestion(entitiesFromQuestion)
                    .vertices(vertices)
                    .edges(edges)
                    .build();
        }
    }

    public record Bm25HitReference(
            String chunkUuid,
            String kbUuid,
            String kbItemUuid,
            String content,
            double score,
            int rank) {
    }

    public record Bm25Reference(
            List<String> queryTerms,
            List<Bm25HitReference> hits) {

        public Bm25Reference {
            queryTerms = queryTerms == null ? List.of() : List.copyOf(queryTerms);
            hits = hits == null ? List.of() : List.copyOf(hits);
        }

        public static Bm25Reference empty() {
            return new Bm25Reference(List.of(), List.of());
        }

        public boolean isEmpty() {
            return hits.isEmpty();
        }

        public List<Bm25ContentRetriever.Bm25RetrievedHit> toBm25RetrievedHits() {
            return hits.stream()
                    .map(hit -> new Bm25ContentRetriever.Bm25RetrievedHit(
                            hit.chunkUuid(), hit.kbUuid(), hit.kbItemUuid(),
                            hit.content(), hit.score(), hit.rank()))
                    .toList();
        }
    }
}
