package com.pppp.zhimesh.knowledge.retrieval;

import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseQueryService;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25ReadinessService;
import com.pppp.zhimesh.knowledge.retrieval.intent.IntentRoutingService;
import com.pppp.zhimesh.knowledge.retrieval.intent.KnowledgeScopeDecision;
import com.pppp.zhimesh.knowledge.retrieval.intent.KnowledgeScopePreflightGate;
import com.pppp.zhimesh.knowledge.retrieval.intent.KnowledgeSourceType;
import com.pppp.zhimesh.knowledge.retrieval.intent.RetrievalPlan;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.languagemodel.SyncChatModelRegistry;
import com.pppp.zhimesh.platform.languagemodel.TokenEstimatorFactory;
import com.pppp.zhimesh.platform.rag.BgeReranker;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.KB_UUID;

/**
 * Executes admin RAG evaluation queries and maps full route, rerank, candidate,
 * graph-trace, and intent diagnostics into {@link KnowledgeEvaluationResult}.
 */
@Slf4j
final class KnowledgeEvaluationExecutor {

    private final KnowledgeBaseQueryService knowledgeBaseQueryService;
    private final KnowledgeRetrievalSupport support;
    private final EmbeddingModel embeddingModel;
    private final KnowledgeScopePreflightGate scopePreflightGate;
    private final IntentRoutingService intentRoutingService;
    private final Bm25ReadinessService bm25ReadinessService;
    private final ZhiMeshProperties properties;

    KnowledgeEvaluationExecutor(KnowledgeBaseQueryService knowledgeBaseQueryService,
                                KnowledgeRetrievalSupport support,
                                EmbeddingModel embeddingModel,
                                KnowledgeScopePreflightGate scopePreflightGate,
                                IntentRoutingService intentRoutingService,
                                Bm25ReadinessService bm25ReadinessService,
                                ZhiMeshProperties properties) {
        this.knowledgeBaseQueryService = knowledgeBaseQueryService;
        this.support = support;
        this.embeddingModel = embeddingModel;
        this.scopePreflightGate = scopePreflightGate;
        this.intentRoutingService = intentRoutingService;
        this.bm25ReadinessService = bm25ReadinessService;
        this.properties = properties;
    }

    KnowledgeEvaluationResult evaluate(KnowledgeEvaluationRequest request,
                                       Predicate<RetrievalRoute> isRouteConfigured,
                                       Function<RetrieverCreateParam, List<RetrieverWrapper>> retrieverFactory) {
        if (request == null || request.principal() == null || !request.principal().admin()) {
            log.warn("Admin retrieval evaluation denied: caller lacks admin privilege");
            return KnowledgeEvaluationResult.unauthorized();
        }
        if (StringUtils.isBlank(request.kbUuid())) {
            return KnowledgeEvaluationResult.failed("INVALID_KB", "Knowledge base uuid is required");
        }
        List<KbInfoResp> loaded = knowledgeBaseQueryService.listByUuids(Set.of(request.kbUuid()));
        KbInfoResp kb = loaded == null || loaded.isEmpty() ? null : loaded.get(0);
        if (kb == null) {
            return KnowledgeEvaluationResult.failed(ErrorEnum.A_DATA_NOT_FOUND.getCode(), "Knowledge base not found");
        }

        Set<String> kbScope = Set.of(request.kbUuid());
        boolean intentRouting = request.intentRouting();
        Set<RetrievalRoute> retrievalRoutes = intentRouting
                ? Set.of()
                : Set.copyOf(KnowledgeReferenceExtractor.toInternalRoutes(request.routes()));
        if (!intentRouting && retrievalRoutes.isEmpty()) {
            throw new IllegalArgumentException("At least one retrieval route is required");
        }
        if (!intentRouting && retrievalRoutes.contains(RetrievalRoute.BM25) && bm25ReadinessService != null) {
            bm25ReadinessService.requireReady(kbScope);
        }

        boolean queryEmbeddingRequired = intentRouting
                || retrievalRoutes.contains(RetrievalRoute.VECTOR)
                || request.includeQueryEmbedding();
        Embedding queryEmbedding = queryEmbeddingRequired
                ? embeddingModel.embed(request.question()).content()
                : null;

        Map<String, Object> intentEcho = null;
        if (intentRouting) {
            KnowledgeScopeDecision scopeDecision = scopePreflightGate
                    .evaluateDedicatedKnowledgeBase(request.question(), queryEmbedding, List.of(kb));
            Set<RetrievalRoute> availableRoutes = scopeDecision.skipKnowledgeBaseRouting()
                    ? Set.of()
                    : support.discoverAvailableRoutes(kbScope, isRouteConfigured);
            RetrievalPlan routingPlan = availableRoutes.isEmpty()
                    ? null
                    : intentRoutingService.route(request.question(), queryEmbedding,
                            null, Set.of(KnowledgeSourceType.DOCUMENT_KB), availableRoutes);
            retrievalRoutes = routingPlan == null ? Set.of()
                    : intentRoutingService.effectiveRoutes(routingPlan);
            intentEcho = RagEvaluationResultMapper.intent(routingPlan, scopeDecision,
                    availableRoutes, properties.getIntentRouting().isEnabled());
        }

        boolean useReranker = request.useReranker() == null
                ? kb.getRerankModelId() != null && kb.getRerankModelId() > 0
                : request.useReranker();
        BgeReranker effectiveReranker = useReranker ? support.requireEvaluationReranker(kb) : null;
        ChatModel graphQueryModel = retrievalRoutes.contains(RetrievalRoute.GRAPH)
                ? SyncChatModelRegistry.getHandleById(kb.getIngestModelId(), true)
                        .buildChatLLM(ChatModelBuilderProperties.builder()
                                .temperature(kb.getQueryLlmTemperature())
                                .build())
                : null;

        long retrievalMs = 0L;
        boolean noEvidence = false;
        List<Content> selected = List.of();
        DeduplicatingContentRetriever retriever = null;
        if (!retrievalRoutes.isEmpty()) {
            RetrieverCreateParam createParam = RetrieverCreateParam.builder()
                    .retrievalRoutes(retrievalRoutes)
                    .knowledgeBaseUuids(kbScope)
                    .queryEmbedding(queryEmbedding)
                    .tokenEstimator(TokenEstimatorFactory.create(kb.getIngestTokenEstimator()))
                    .chatModel(graphQueryModel)
                    .filter(new IsEqualTo(KB_UUID, request.kbUuid()))
                    .maxResults(request.maxResults())
                    .minScore(kb.getRetrieveMinScore() == null
                            ? ZhiMeshConstant.RAG_RETRIEVE_MIN_SCORE_DEFAULT
                            : kb.getRetrieveMinScore())
                    .breakIfSearchMissed(Boolean.TRUE.equals(kb.getIsStrict()))
                    .graphHopDepth(kb.getGraphHopDepth() == null ? 1 : kb.getGraphHopDepth())
                    .reranker(effectiveReranker)
                    .rerankTopN(kb.getRerankTopN() == null ? 5 : kb.getRerankTopN())
                    .maxInputTokens(request.maxInputTokens())
                    .systemMessage(kb.getQuerySystemMessage())
                    .build();
            List<RetrieverWrapper> wrappers = retrieverFactory.apply(createParam);
            if (wrappers.size() != 1 || !(wrappers.get(0).getRetriever() instanceof DeduplicatingContentRetriever)) {
                throw new IllegalStateException("Evaluation requires the merged RAG retriever");
            }
            retriever = (DeduplicatingContentRetriever) wrappers.get(0).getRetriever();
            long retrievalStartedAt = System.currentTimeMillis();
            try {
                selected = retriever.retrieve(Query.from(request.question()));
            } catch (BaseException exception) {
                if (ErrorEnum.B_BREAK_SEARCH.getCode().equals(exception.getCode())) {
                    noEvidence = true;
                } else {
                    throw exception;
                }
            }
            retrievalMs = System.currentTimeMillis() - retrievalStartedAt;
        }

        List<Content> candidates = retriever == null ? List.of() : retriever.getCandidateContents();
        List<String> allDocumentIds = RagEvaluationResultMapper.documentIds(candidates);
        Map<String, String> documentNames = support.getKnowledgeItemNames(allDocumentIds);
        List<String> retrievedDocumentIds = RagEvaluationResultMapper.documentIds(selected);
        List<String> retrievedDocumentNames = retrievedDocumentIds.stream()
                .map(documentNames::get)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        TokenCountEstimator estimator = TokenEstimatorFactory.create(kb.getIngestTokenEstimator());

        RetrieverWrapper selectedWrapper = RetrieverWrapper.builder()
                .contentFrom(ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE)
                .response(selected)
                .build();
        List<KnowledgeFragment> selectedFragments = KnowledgeReferenceExtractor.extractFragments(
                List.of(selectedWrapper),
                Map.of(request.kbUuid(), StringUtils.defaultString(kb.getTitle())));
        Set<KnowledgeRetrievalRoute> effectivePublicRoutes =
                KnowledgeReferenceExtractor.toPublicRoutes(retrievalRoutes);
        List<Float> queryEmbeddingList = request.includeQueryEmbedding() && queryEmbedding != null
                ? KnowledgeReferenceExtractor.floats(queryEmbedding.vector()) : null;

        KnowledgeRetrievalStatus status = selectedFragments.isEmpty()
                ? KnowledgeRetrievalStatus.NO_HIT
                : KnowledgeRetrievalStatus.HIT;
        return new KnowledgeEvaluationResult(
                status,
                selectedFragments,
                effectivePublicRoutes,
                retrievedDocumentIds,
                retrievedDocumentNames,
                RagEvaluationResultMapper.segmentIds(selected),
                RagEvaluationResultMapper.candidates(candidates, selected, documentNames, estimator),
                RagEvaluationResultMapper.routes(retriever == null ? List.of() : retriever.getRouteResults()),
                RagEvaluationResultMapper.rerank(retriever == null ? null : retriever.getLastRerankResult()),
                retriever == null ? null : retriever.getGraphTrace(),
                intentEcho,
                queryEmbeddingList,
                retrievalMs,
                noEvidence,
                useReranker,
                null,
                null);
    }
}
