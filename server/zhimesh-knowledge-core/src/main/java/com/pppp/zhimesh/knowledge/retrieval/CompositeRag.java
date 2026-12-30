package com.pppp.zhimesh.knowledge.retrieval;
import com.pppp.zhimesh.knowledge.graph.GraphRag;
import com.pppp.zhimesh.knowledge.graph.GraphRagContext;

import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25Rag;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25RagContext;
import com.pppp.zhimesh.knowledge.retrieval.intent.KnowledgeSourceType;
import com.pppp.zhimesh.knowledge.retrieval.intent.RoutedRetriever;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.contract.knowledge.dto.evaluation.RetrievalMode;
import com.pppp.zhimesh.contract.knowledge.retrieval.LegacyRetrievalModeAdapter;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.knowledge.retrieval.intent.RetrievalRouteKey;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.task.AsyncTaskExecutor;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * 组合向量及图谱数据进行RAG
 */
@Slf4j
public class CompositeRag {

    private final EmbeddingRag embeddingRag;
    private final GraphRag graphRag;
    private final Bm25Rag bm25Rag;
    private final String retrieverName;

    public CompositeRag(String retrieverName) {
        this.retrieverName = retrieverName;
        this.embeddingRag = EmbeddingRagContext.get(retrieverName);
        this.graphRag = GraphRagContext.get(retrieverName);
        this.bm25Rag = Bm25RagContext.get(retrieverName);
    }

    /**
     * 创建Retriever列表
     *
     * @param param 参数
     * @return ContentRetriever列表
     */
    public List<RetrieverWrapper> createRetriever(RetrieverCreateParam param) {
        List<RoutedRetriever> sourceRetrievers = new ArrayList<>();
        Set<RetrievalRoute> requestedRoutes = effectiveRoutes(param);
        // Individual routes must fail softly. Strictness is enforced only after
        // all routes have completed and their results have been merged.
        RetrieverCreateParam routeParam = copyForSoftRoute(param);
        if (requestedRoutes.contains(RetrievalRoute.VECTOR) && null != embeddingRag) {
            sourceRetrievers.add(new RoutedRetriever(
                    new RetrievalRouteKey(sourceType(retrieverName), RetrievalRoute.VECTOR, retrieverName),
                    embeddingRag.createRetriever(routeParam)));
        }
        if (requestedRoutes.contains(RetrievalRoute.GRAPH) && null != graphRag) {
            sourceRetrievers.add(new RoutedRetriever(
                    new RetrievalRouteKey(sourceType(retrieverName), RetrievalRoute.GRAPH, retrieverName),
                    graphRag.createRetriever(routeParam)));
        }
        if (requestedRoutes.contains(RetrievalRoute.BM25) && null != bm25Rag) {
            sourceRetrievers.add(new RoutedRetriever(
                    new RetrievalRouteKey(sourceType(retrieverName), RetrievalRoute.BM25, retrieverName),
                    bm25Rag.createRetriever(routeParam)));
        }
        Set<RetrievalRoute> configuredRoutes = sourceRetrievers.stream()
                .map(routed -> routed.key().route())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        EnumSet<RetrievalRoute> missingRoutes = EnumSet.copyOf(requestedRoutes);
        missingRoutes.removeAll(configuredRoutes);
        if (!missingRoutes.isEmpty()) {
            throw new IllegalStateException("No RAG retriever is configured for routes " + missingRoutes);
        }
        ZhiMeshProperties adiProperties = SpringUtil.getBean(ZhiMeshProperties.class);
        AsyncTaskExecutor retrievalExecutor = SpringUtil.getBean("ragRetrievalExecutor", AsyncTaskExecutor.class);
        ContentRetriever retriever = new DeduplicatingContentRetriever(
                sourceRetrievers, param.getReranker(), param.getRerankTopN(),
                param.isBreakIfSearchMissed(), retrievalExecutor, adiProperties.getRetrieval(),
                param.getMaxInputTokens(), param.getSystemMessage(), true,
                param.getTokenEstimator(), param.isRelevanceGateEnabled(),
                param.isRerankSingleCandidate());
        return List.of(RetrieverWrapper.builder()
                .contentFrom(retrieverName)
                .retriever(retriever)
                .response(new ArrayList<>())
                .build());
    }

    static boolean usesVector(RetrievalMode mode) {
        return LegacyRetrievalModeAdapter.toRoutes(mode).contains(RetrievalRoute.VECTOR);
    }

    static boolean usesGraph(RetrievalMode mode) {
        return LegacyRetrievalModeAdapter.toRoutes(mode).contains(RetrievalRoute.GRAPH);
    }

    static boolean usesBm25(Set<RetrievalRoute> routes) {
        return routes != null && routes.contains(RetrievalRoute.BM25);
    }

    static Set<RetrievalRoute> effectiveRoutes(RetrieverCreateParam param) {
        if (param.getRetrievalRoutes() != null && !param.getRetrievalRoutes().isEmpty()) {
            return Set.copyOf(param.getRetrievalRoutes());
        }
        return Set.copyOf(LegacyRetrievalModeAdapter.toRoutes(param.getRetrievalMode()));
    }

    private static KnowledgeSourceType sourceType(String retrieverName) {
        if (ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY.equals(retrieverName)) {
            return KnowledgeSourceType.CHARACTER_MEMORY;
        }
        if (ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC.equals(retrieverName)) {
            return KnowledgeSourceType.EPISODIC_MEMORY;
        }
        return KnowledgeSourceType.DOCUMENT_KB;
    }

    static RetrieverCreateParam copyForSoftRoute(RetrieverCreateParam source) {
        return RetrieverCreateParam.builder()
                .chatModel(source.getChatModel())
                .queryEmbedding(source.getQueryEmbedding())
                .tokenEstimator(source.getTokenEstimator())
                .retrievalMode(source.getRetrievalMode())
                .retrievalRoutes(source.getRetrievalRoutes())
                .knowledgeBaseUuids(source.getKnowledgeBaseUuids())
                .filter(source.getFilter())
                .maxResults(source.getMaxResults())
                .minScore(source.getMinScore())
                .breakIfSearchMissed(false)
                .graphHopDepth(source.getGraphHopDepth())
                .reranker(source.getReranker())
                .rerankTopN(source.getRerankTopN())
                .maxInputTokens(source.getMaxInputTokens())
                .systemMessage(source.getSystemMessage())
                .relevanceGateEnabled(source.isRelevanceGateEnabled())
                .rerankSingleCandidate(source.isRerankSingleCandidate())
                .prefetchedVectorContents(source.getPrefetchedVectorContents())
                .build();
    }
}
