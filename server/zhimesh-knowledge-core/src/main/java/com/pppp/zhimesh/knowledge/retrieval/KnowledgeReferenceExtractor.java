package com.pppp.zhimesh.knowledge.retrieval;

import com.pppp.zhimesh.contract.knowledge.dto.GraphEdge;
import com.pppp.zhimesh.contract.knowledge.dto.GraphVertex;
import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragmentScores;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeSourceRef;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.knowledge.graph.GraphStoreContentRetriever;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25ContentRetriever;
import com.pppp.zhimesh.platform.rag.KnowledgeWrapperReferenceExtractor;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.CHUNK_UUID;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.KB_ITEM_UUID;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.KB_UUID;

/**
 * Stateless mapper translating LangChain4j {@link RetrieverWrapper} results
 * into contract {@link KnowledgeFragment}s, {@link KnowledgeTypedReferences},
 * and route enum projections.
 */
final class KnowledgeReferenceExtractor {

    private static final String META_CONTENT_TYPE = "content_type";
    private static final String META_GRAPH_PROVENANCE_AMBIGUOUS = "graph_provenance_ambiguous";
    private static final String META_EMBEDDING_ID = "embedding_id";
    private static final String META_ROUTES = "retrieval_routes";
    private static final String META_ROUTE = "retrieval_route";
    private static final String META_ROUTE_TYPE = "route_type";
    private static final String META_GRAPH_ELEMENT_ID = "graph_element_id";
    private static final String META_GRAPH_ELEMENT_IDS = "graph_element_ids";
    private static final String META_SOURCE_DOCUMENT_IDS = "source_document_ids";
    private static final String META_SOURCE_SEGMENT_IDS = "source_segment_ids";
    private static final String META_VECTOR_SCORE = "vector_score";
    private static final String META_BM25_SCORE = "bm25_score";
    private static final String META_RRF_SCORE = "rrf_score";
    private static final String META_RERANK_SCORE = "rerank_score";
    private static final String META_VECTOR_RANK = "vector_rank";
    private static final String META_GRAPH_RANK = "graph_rank";
    private static final String META_BM25_RANK = "bm25_rank";

    private KnowledgeReferenceExtractor() {
    }

    static List<KnowledgeFragment> extractFragments(List<RetrieverWrapper> wrappers,
                                                    Map<String, String> authorizedTitleByUuid) {
        if (wrappers == null || wrappers.isEmpty()) {
            return List.of();
        }
        List<KnowledgeFragment> fragments = new ArrayList<>();
        int rank = 0;
        for (RetrieverWrapper wrapper : wrappers) {
            if (wrapper == null || wrapper.getResponse() == null) {
                continue;
            }
            for (Content content : wrapper.getResponse()) {
                if (content == null || content.textSegment() == null) {
                    continue;
                }
                rank++;
                Map<String, Object> metadata = content.textSegment().metadata() == null
                        ? Map.of()
                        : content.textSegment().metadata().toMap();
                String kbUuid = stringValue(metadata.get(KB_UUID));
                String kbTitle = kbUuid == null ? null : authorizedTitleByUuid.get(kbUuid);
                String kbItemUuid = stringValue(metadata.get(KB_ITEM_UUID));
                String chunkUuid = stringValue(metadata.get(CHUNK_UUID));
                String embeddingId = stringValue(metadata.get(META_EMBEDDING_ID));

                List<String> sourceDocIds = csvValues(metadata.get(META_SOURCE_DOCUMENT_IDS));
                if (sourceDocIds.isEmpty() && StringUtils.isNotBlank(kbItemUuid)) {
                    sourceDocIds = List.of(kbItemUuid);
                }
                List<String> sourceSegmentIds = csvValues(metadata.get(META_SOURCE_SEGMENT_IDS));
                if (sourceSegmentIds.isEmpty() && StringUtils.isNotBlank(chunkUuid)) {
                    sourceSegmentIds = List.of(chunkUuid);
                }

                LinkedHashSet<String> routes = new LinkedHashSet<>();
                routes.addAll(csvValues(metadata.get(META_ROUTES)));
                routes.addAll(csvValues(metadata.get(META_ROUTE)));
                routes.addAll(csvValues(metadata.get(META_ROUTE_TYPE)));

                LinkedHashSet<String> graphElementIds = new LinkedHashSet<>();
                graphElementIds.addAll(csvValues(metadata.get(META_GRAPH_ELEMENT_IDS)));
                graphElementIds.addAll(csvValues(metadata.get(META_GRAPH_ELEMENT_ID)));

                Map<String, Integer> routeRanks = new LinkedHashMap<>();
                Integer vectorRank = integerValue(metadata.get(META_VECTOR_RANK));
                Integer graphRank = integerValue(metadata.get(META_GRAPH_RANK));
                Integer bm25Rank = integerValue(metadata.get(META_BM25_RANK));
                if (vectorRank != null) routeRanks.put("vector", vectorRank);
                if (graphRank != null) routeRanks.put("graph", graphRank);
                if (bm25Rank != null) routeRanks.put("bm25", bm25Rank);

                String contentType = StringUtils.defaultIfBlank(
                        stringValue(metadata.get(META_CONTENT_TYPE)),
                        KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT);
                boolean graphAmbiguous = "true".equals(
                        stringValue(metadata.get(META_GRAPH_PROVENANCE_AMBIGUOUS)));

                fragments.add(new KnowledgeFragment(
                        content.textSegment().text(),
                        rank,
                        contentType,
                        graphAmbiguous,
                        new KnowledgeSourceRef(
                                kbUuid, kbTitle, kbItemUuid, chunkUuid, embeddingId,
                                sourceDocIds, sourceSegmentIds),
                        new KnowledgeFragmentScores(
                                doubleValue(metadata.get(META_VECTOR_SCORE)),
                                doubleValue(metadata.get(META_BM25_SCORE)),
                                doubleValue(metadata.get(META_RRF_SCORE)),
                                doubleValue(metadata.get(META_RERANK_SCORE)),
                                routeRanks),
                        new ArrayList<>(routes),
                        new ArrayList<>(graphElementIds)));
            }
        }
        return List.copyOf(fragments);
    }

    static KnowledgeTypedReferences extractReferencesFromKnowledgeWrappers(List<RetrieverWrapper> wrappers) {
        return KnowledgeWrapperReferenceExtractor.extractFromKnowledgeWrappers(wrappers);
    }

    static KnowledgeTypedReferences extractReferences(List<RetrieverWrapper> wrappers,
                                                      List<KnowledgeFragment> fragments) {
        if (wrappers == null || wrappers.isEmpty()) {
            return KnowledgeTypedReferences.empty();
        }
        Map<String, Double> embeddingScores = new LinkedHashMap<>();
        LinkedHashSet<String> graphEntities = new LinkedHashSet<>();
        List<GraphVertex> graphVertices = new ArrayList<>();
        List<GraphEdge> graphEdges = new ArrayList<>();
        LinkedHashSet<String> bm25Terms = new LinkedHashSet<>();
        List<KnowledgeTypedReferences.Bm25HitReference> bm25Hits = new ArrayList<>();

        for (RetrieverWrapper wrapper : wrappers) {
            if (wrapper == null || wrapper.getRetriever() == null) {
                continue;
            }
            for (ContentRetriever sourceRetriever
                    : DeduplicatingContentRetriever.unwrapSourceRetrievers(wrapper.getRetriever())) {
                if (sourceRetriever instanceof ZhiMeshEmbeddingStoreContentRetriever vectorRetriever) {
                    Map<String, Double> hits = vectorRetriever.getRetrievedEmbeddingToScore();
                    if (hits != null) {
                        hits.forEach((id, score) -> {
                            if (StringUtils.isNotBlank(id) && score != null) {
                                embeddingScores.merge(id, score, Math::max);
                            }
                        });
                    }
                } else if (sourceRetriever instanceof GraphStoreContentRetriever graphRetriever) {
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
                } else if (sourceRetriever instanceof Bm25ContentRetriever bm25Retriever) {
                    if (bm25Retriever.getRetrievedTerms() != null) {
                        bm25Terms.addAll(bm25Retriever.getRetrievedTerms());
                    }
                    if (bm25Retriever.getRetrievedHits() != null) {
                        bm25Hits.addAll(bm25Retriever.getRetrievedHits());
                    }
                }
            }
        }

        // Preserve final fragment ranking order for vector references.
        List<KnowledgeTypedReferences.VectorReference> vectorRefs = new ArrayList<>();
        LinkedHashSet<String> emittedEmbeddingIds = new LinkedHashSet<>();
        if (fragments != null) {
            for (KnowledgeFragment fragment : fragments) {
                KnowledgeSourceRef source = fragment.source();
                if (source == null || StringUtils.isBlank(source.embeddingId())) {
                    continue;
                }
                String embeddingId = source.embeddingId();
                if (embeddingScores.containsKey(embeddingId) && emittedEmbeddingIds.add(embeddingId)) {
                    vectorRefs.add(new KnowledgeTypedReferences.VectorReference(
                            embeddingId,
                            embeddingScores.get(embeddingId),
                            source.kbUuid(),
                            source.kbItemUuid(),
                            source.chunkUuid()));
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

    static EnumSet<RetrievalRoute> toInternalRoutes(Set<KnowledgeRetrievalRoute> routes) {
        EnumSet<RetrievalRoute> result = EnumSet.noneOf(RetrievalRoute.class);
        if (routes == null) {
            return result;
        }
        for (KnowledgeRetrievalRoute route : routes) {
            switch (route) {
                case VECTOR -> result.add(RetrievalRoute.VECTOR);
                case GRAPH -> result.add(RetrievalRoute.GRAPH);
                case BM25 -> result.add(RetrievalRoute.BM25);
            }
        }
        return result;
    }

    static Set<KnowledgeRetrievalRoute> toPublicRoutes(Set<RetrievalRoute> routes) {
        if (routes == null || routes.isEmpty()) {
            return Set.of();
        }
        EnumSet<KnowledgeRetrievalRoute> mapped = EnumSet.noneOf(KnowledgeRetrievalRoute.class);
        for (RetrievalRoute route : routes) {
            switch (route) {
                case VECTOR -> mapped.add(KnowledgeRetrievalRoute.VECTOR);
                case GRAPH -> mapped.add(KnowledgeRetrievalRoute.GRAPH);
                case BM25 -> mapped.add(KnowledgeRetrievalRoute.BM25);
            }
        }
        return Set.copyOf(mapped);
    }

    static List<Float> floats(float[] values) {
        List<Float> result = new ArrayList<>(values.length);
        for (float value : values) {
            result.add(value);
        }
        return result;
    }

    private static List<String> csvValues(Object value) {
        if (value == null) {
            return List.of();
        }
        List<String> values = new ArrayList<>();
        for (String part : String.valueOf(value).split(",")) {
            if (StringUtils.isNotBlank(part)) {
                values.add(part.trim());
            }
        }
        return values;
    }

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }

    private static Double doubleValue(Object value) {
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static Integer integerValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
