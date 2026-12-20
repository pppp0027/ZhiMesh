package com.pppp.zhimesh.common.knowledge.retrieval;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.pppp.zhimesh.common.dto.RefGraphDto;
import com.pppp.zhimesh.common.rag.bm25.Bm25ContentRetriever;
import com.pppp.zhimesh.common.vo.GraphEdge;
import com.pppp.zhimesh.common.vo.GraphVertex;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    /**
     * Merges pre-retrieval references with multi-turn tool-collected references
     * using channel-specific stable identifiers:
     * vector by embeddingId, BM25 by chunkUuid, graph by entity/vertex/edge keys.
     * Earlier entries win on duplicates while preserving original order.
     */
    public static KnowledgeTypedReferences merge(KnowledgeTypedReferences base,
                                                 List<KnowledgeTypedReferences> additions) {
        List<KnowledgeTypedReferences> all = new ArrayList<>();
        if (base != null) {
            all.add(base);
        }
        if (additions != null) {
            for (KnowledgeTypedReferences addition : additions) {
                if (addition != null) {
                    all.add(addition);
                }
            }
        }
        if (all.isEmpty()) {
            return empty();
        }
        if (all.size() == 1) {
            return all.get(0);
        }

        List<VectorReference> mergedVectors = new ArrayList<>();
        Set<String> seenEmbeddingIds = new LinkedHashSet<>();

        LinkedHashSet<String> mergedGraphEntities = new LinkedHashSet<>();
        List<GraphVertex> mergedVertices = new ArrayList<>();
        Set<String> seenVertexIds = new LinkedHashSet<>();
        List<GraphEdge> mergedEdges = new ArrayList<>();
        Set<String> seenEdgeKeys = new LinkedHashSet<>();

        LinkedHashSet<String> mergedBm25Terms = new LinkedHashSet<>();
        List<Bm25HitReference> mergedBm25Hits = new ArrayList<>();
        Set<String> seenChunkUuids = new LinkedHashSet<>();

        for (KnowledgeTypedReferences current : all) {
            for (VectorReference ref : current.vectorRefs()) {
                if (ref != null && StringUtils.isNotBlank(ref.embeddingId())
                        && seenEmbeddingIds.add(ref.embeddingId())) {
                    mergedVectors.add(ref);
                }
            }
            GraphReference graph = current.graphRef();
            if (graph != null) {
                for (String entity : graph.entitiesFromQuestion()) {
                    if (StringUtils.isNotBlank(entity)) {
                        mergedGraphEntities.add(entity);
                    }
                }
                for (GraphVertex vertex : graph.vertices()) {
                    if (vertex == null) {
                        continue;
                    }
                    String key = StringUtils.trimToNull(vertex.getId());
                    if (key == null || seenVertexIds.add(key)) {
                        mergedVertices.add(vertex);
                    }
                }
                for (GraphEdge edge : graph.edges()) {
                    if (edge == null) {
                        continue;
                    }
                    String key = edgeDedupKey(edge);
                    if (key == null || seenEdgeKeys.add(key)) {
                        mergedEdges.add(edge);
                    }
                }
            }
            Bm25Reference bm25 = current.bm25Ref();
            if (bm25 != null) {
                for (String term : bm25.queryTerms()) {
                    if (StringUtils.isNotBlank(term)) {
                        mergedBm25Terms.add(term);
                    }
                }
                for (Bm25HitReference hit : bm25.hits()) {
                    if (hit != null && StringUtils.isNotBlank(hit.chunkUuid())
                            && seenChunkUuids.add(hit.chunkUuid())) {
                        mergedBm25Hits.add(hit);
                    }
                }
            }
        }

        return new KnowledgeTypedReferences(
                mergedVectors,
                new GraphReference(new ArrayList<>(mergedGraphEntities), mergedVertices, mergedEdges),
                new Bm25Reference(new ArrayList<>(mergedBm25Terms), mergedBm25Hits));
    }

    private static String edgeDedupKey(GraphEdge edge) {
        if (StringUtils.isNotBlank(edge.getId())) {
            return "id:" + edge.getId().trim();
        }
        String src = StringUtils.defaultString(edge.getStartId());
        String dst = StringUtils.defaultString(edge.getEndId());
        String desc = StringUtils.defaultString(edge.getDescription());
        if (src.isEmpty() && dst.isEmpty() && desc.isEmpty()) {
            return null;
        }
        return src + "|" + dst + "|" + desc;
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

    @JsonIgnoreProperties(ignoreUnknown = true)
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

        @JsonIgnore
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

    @JsonIgnoreProperties(ignoreUnknown = true)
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

        @JsonIgnore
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
