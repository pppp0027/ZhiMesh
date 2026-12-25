package com.pppp.zhimesh.common.knowledge.retrieval;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragmentScores;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeSourceRef;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import com.pppp.zhimesh.common.knowledge.rag.BgeReranker;
import com.pppp.zhimesh.common.knowledge.rag.CompositeRag;
import com.pppp.zhimesh.common.knowledge.rag.DeduplicatingContentRetriever;
import com.pppp.zhimesh.common.knowledge.rag.EmbeddingRagContext;
import com.pppp.zhimesh.common.knowledge.rag.GraphRagContext;
import com.pppp.zhimesh.common.knowledge.rag.GraphStoreContentRetriever;
import com.pppp.zhimesh.common.knowledge.rag.RagEvaluationResultMapper;
import com.pppp.zhimesh.common.platform.languagemodel.TokenEstimatorFactory;
import com.pppp.zhimesh.common.knowledge.rag.ZhiMeshEmbeddingStoreContentRetriever;
import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25ContentRetriever;
import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25RagContext;
import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25ReadinessService;
import com.pppp.zhimesh.common.knowledge.rag.intent.IntentRoutingService;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeScopeDecision;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeScopePreflightGate;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeSourceType;
import com.pppp.zhimesh.common.knowledge.rag.intent.RetrievalPlan;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.common.platform.service.AiModelService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseItemService;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseService;
import com.pppp.zhimesh.common.platform.service.ModelPlatformService;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.contract.knowledge.dto.GraphEdge;
import com.pppp.zhimesh.contract.knowledge.dto.GraphVertex;
import com.pppp.zhimesh.common.knowledge.vo.RetrieverCreateParam;
import com.pppp.zhimesh.common.knowledge.vo.RetrieverWrapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsIn;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.CHUNK_UUID;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.KB_ITEM_UUID;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.KB_UUID;

/**
 * In-process knowledge-module implementation of {@link KnowledgeRetrievalPort}.
 *
 * <p>Owns candidate KB authorization intersection (via {@link KnowledgeBaseAccessService}),
 * scope preflight, route selection, LangChain4j retriever assembly, fragment extraction,
 * and typed citation extraction. Never leaks unauthorized KB metadata or fragments in
 * results or logs.</p>
 */
@Slf4j
@Service
public class LocalKnowledgeRetrievalPort implements KnowledgeRetrievalPort {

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

    private final KnowledgeBaseService knowledgeBaseService;
    private final KnowledgeBaseItemService knowledgeBaseItemService;
    private final KnowledgeBaseAccessService knowledgeBaseAccessService;
    private final EmbeddingModel embeddingModel;
    private final KnowledgeScopePreflightGate scopePreflightGate;
    private final IntentRoutingService intentRoutingService;
    private final Bm25ReadinessService bm25ReadinessService;
    private final AiModelService aiModelService;
    private final ModelPlatformService modelPlatformService;
    private final ZhiMeshProperties properties;

    public LocalKnowledgeRetrievalPort(KnowledgeBaseService knowledgeBaseService,
                                       KnowledgeBaseAccessService knowledgeBaseAccessService,
                                       EmbeddingModel embeddingModel,
                                       KnowledgeScopePreflightGate scopePreflightGate,
                                       IntentRoutingService intentRoutingService,
                                       Bm25ReadinessService bm25ReadinessService,
                                       AiModelService aiModelService,
                                       ModelPlatformService modelPlatformService,
                                       ZhiMeshProperties properties) {
        this(knowledgeBaseService, null, knowledgeBaseAccessService, embeddingModel,
                scopePreflightGate, intentRoutingService, bm25ReadinessService,
                aiModelService, modelPlatformService, properties);
    }

    @Autowired
    public LocalKnowledgeRetrievalPort(KnowledgeBaseService knowledgeBaseService,
                                       KnowledgeBaseItemService knowledgeBaseItemService,
                                       KnowledgeBaseAccessService knowledgeBaseAccessService,
                                       EmbeddingModel embeddingModel,
                                       KnowledgeScopePreflightGate scopePreflightGate,
                                       IntentRoutingService intentRoutingService,
                                       Bm25ReadinessService bm25ReadinessService,
                                       AiModelService aiModelService,
                                       ModelPlatformService modelPlatformService,
                                       ZhiMeshProperties properties) {
        this.knowledgeBaseService = knowledgeBaseService;
        this.knowledgeBaseItemService = knowledgeBaseItemService;
        this.knowledgeBaseAccessService = knowledgeBaseAccessService;
        this.embeddingModel = embeddingModel;
        this.scopePreflightGate = scopePreflightGate;
        this.intentRoutingService = intentRoutingService;
        this.bm25ReadinessService = bm25ReadinessService;
        this.aiModelService = aiModelService;
        this.modelPlatformService = modelPlatformService;
        this.properties = properties;
    }

    @Override
    public KnowledgeRetrievalResult retrieve(KnowledgeRetrievalRequest request) {
        if (request == null || !request.hasCandidates()) {
            return KnowledgeRetrievalResult.noHit(List.of(), false);
        }

        List<KbInfoResp> authorizedKbs = resolveAuthorizedKnowledgeBases(request);
        if (authorizedKbs.isEmpty()) {
            log.info("Knowledge retrieval rejected: caller has no access to candidate scope, candidateCount:{}",
                    candidateCount(request));
            return KnowledgeRetrievalResult.unauthorized();
        }
        List<AuthorizedKnowledgeBase> authorizedProjection = authorizedKbs.stream()
                .map(LocalKnowledgeRetrievalPort::toAuthorizedProjection)
                .toList();

        String effectiveQuery = StringUtils.trimToEmpty(request.query());
        if (StringUtils.isBlank(effectiveQuery)) {
            return KnowledgeRetrievalResult.noHit(authorizedProjection, false);
        }

        String rawQuery = StringUtils.defaultIfBlank(StringUtils.trimToEmpty(request.rawQuery()), effectiveQuery);
        KnowledgeRetrievalStrategy strategy = request.strategy();
        try {
            Embedding queryEmbedding = embeddingModel.embed(effectiveQuery).content();
            List<Embedding> scopeEmbeddings = new ArrayList<>();
            scopeEmbeddings.add(queryEmbedding);
            if (strategy.scopePreflightEnabled() && !StringUtils.equals(rawQuery, effectiveQuery)) {
                scopeEmbeddings.add(embeddingModel.embed(rawQuery).content());
            }

            Set<String> activeKbUuids = new LinkedHashSet<>();
            authorizedKbs.stream()
                    .map(KbInfoResp::getUuid)
                    .filter(StringUtils::isNotBlank)
                    .forEach(activeKbUuids::add);

            if (strategy.scopePreflightEnabled() && scopePreflightGate != null) {
                KnowledgeScopeDecision scopeDecision = strategy.dedicatedSingleKbScope()
                        ? scopePreflightGate.evaluateDedicatedKnowledgeBase(
                                rawQuery, effectiveQuery, scopeEmbeddings, authorizedKbs)
                        : scopePreflightGate.evaluate(
                                rawQuery, effectiveQuery, scopeEmbeddings, authorizedKbs);
                if (scopeDecision.skipKnowledgeBaseRouting()) {
                    log.info("Knowledge retrieval skipped by scope preflight, reason:{}", scopeDecision.reason());
                    return KnowledgeRetrievalResult.noHit(authorizedProjection, false);
                }
                if (scopeDecision.hasRetrievalScope()) {
                    activeKbUuids.retainAll(scopeDecision.retrievalKnowledgeBaseUuids());
                }
            }
            if (activeKbUuids.isEmpty()) {
                return KnowledgeRetrievalResult.noHit(authorizedProjection, false);
            }

            Set<RetrievalRoute> effectiveRoutes = resolveEffectiveRoutes(
                    effectiveQuery, queryEmbedding, activeKbUuids, strategy);
            if (effectiveRoutes.isEmpty()) {
                log.info("Knowledge retrieval skipped: no effective retrieval route");
                return KnowledgeRetrievalResult.noHit(authorizedProjection, false);
            }

            List<KbInfoResp> activeKbs = authorizedKbs.stream()
                    .filter(kb -> activeKbUuids.contains(kb.getUuid()))
                    .toList();
            AbstractLLMService llmService = resolveLlmService(strategy);
            TokenCountEstimator tokenEstimator = llmService == null ? null : llmService.resolveTokenCountEstimator();
            ChatModel graphQueryModel = null;
            if (effectiveRoutes.contains(RetrievalRoute.GRAPH)) {
                try {
                    graphQueryModel = buildGraphQueryModel(llmService, activeKbs);
                } catch (RuntimeException exception) {
                    EnumSet<RetrievalRoute> fallback = EnumSet.copyOf(effectiveRoutes);
                    fallback.remove(RetrievalRoute.GRAPH);
                    if (fallback.isEmpty()) {
                        return KnowledgeRetrievalResult.failed(
                                authorizedProjection, "GRAPH_MODEL_INIT_ERROR", exception.getMessage());
                    }
                    effectiveRoutes = Set.copyOf(fallback);
                    log.warn("Unable to initialize graph retrieval model; continuing with remaining routes:{}, reason:{}",
                            effectiveRoutes, exception.getMessage());
                }
                if (graphQueryModel == null && effectiveRoutes.contains(RetrievalRoute.GRAPH)) {
                    EnumSet<RetrievalRoute> fallback = EnumSet.copyOf(effectiveRoutes);
                    fallback.remove(RetrievalRoute.GRAPH);
                    if (fallback.isEmpty()) {
                        return KnowledgeRetrievalResult.failed(
                                authorizedProjection, "GRAPH_MODEL_UNAVAILABLE",
                                "Graph retrieval requested without an available chat model");
                    }
                    effectiveRoutes = Set.copyOf(fallback);
                }
            }

            BgeReranker reranker = strategy.rerankEnabled() ? resolveReranker(authorizedKbs) : null;
            int rerankTopN = strategy.rerankTopN() != null && strategy.rerankTopN() > 0
                    ? strategy.rerankTopN()
                    : activeKbs.stream()
                    .map(KbInfoResp::getRerankTopN)
                    .filter(value -> value != null && value > 0)
                    .max(Integer::compareTo)
                    .orElse(3);
            int graphHopDepth = activeKbs.stream()
                    .map(KbInfoResp::getGraphHopDepth)
                    .filter(value -> value != null && value > 0)
                    .max(Integer::compareTo)
                    .orElse(1);
            int maxInputTokens = strategy.maxInputTokens() != null && strategy.maxInputTokens() > 0
                    ? strategy.maxInputTokens()
                    : (llmService != null && llmService.getAiModel() != null
                    && llmService.getAiModel().getMaxInputTokens() != null
                    ? llmService.getAiModel().getMaxInputTokens() : 0);

            RetrieverCreateParam retrieveParam = RetrieverCreateParam.builder()
                    .retrievalRoutes(effectiveRoutes)
                    .knowledgeBaseUuids(Set.copyOf(activeKbUuids))
                    .chatModel(graphQueryModel)
                    .queryEmbedding(effectiveRoutes.contains(RetrievalRoute.VECTOR) ? queryEmbedding : null)
                    .tokenEstimator(tokenEstimator)
                    .filter(new IsIn(KB_UUID, activeKbUuids))
                    .maxResults(strategy.maxResults())
                    .minScore(strategy.minScore())
                    .breakIfSearchMissed(strategy.strict())
                    .graphHopDepth(graphHopDepth)
                    .reranker(reranker)
                    .rerankTopN(rerankTopN)
                    .rerankSingleCandidate(strategy.rerankSingleCandidate())
                    .maxInputTokens(maxInputTokens)
                    .systemMessage(strategy.systemMessage())
                    .relevanceGateEnabled(strategy.relevanceGateEnabled())
                    .build();

            List<RetrieverWrapper> wrappers = executeRetrieval(retrieveParam, effectiveQuery);
            Map<String, String> authorizedTitleByUuid = new HashMap<>();
            for (AuthorizedKnowledgeBase kb : authorizedProjection) {
                if (StringUtils.isNotBlank(kb.uuid())) {
                    authorizedTitleByUuid.put(kb.uuid(), kb.title());
                }
            }

            List<KnowledgeFragment> fragments = extractFragments(wrappers, authorizedTitleByUuid);
            KnowledgeTypedReferences references = extractReferences(wrappers, fragments);
            if (fragments.isEmpty()) {
                return KnowledgeRetrievalResult.noHit(authorizedProjection, true);
            }
            return KnowledgeRetrievalResult.hit(authorizedProjection, fragments, references);
        } catch (BaseException baseException) {
            if (ErrorEnum.B_BREAK_SEARCH.getCode().equals(baseException.getCode())) {
                return KnowledgeRetrievalResult.noHit(authorizedProjection, true);
            }
            log.warn("Knowledge retrieval failed with business error, code:{}, message:{}",
                    baseException.getCode(), baseException.getMessage());
            return KnowledgeRetrievalResult.failed(
                    authorizedProjection, baseException.getCode(), baseException.getMessage());
        } catch (RuntimeException exception) {
            log.error("Knowledge retrieval execution failed, authorizedKbCount:{}, reason:{}",
                    authorizedProjection.size(), exception.getMessage(), exception);
            return KnowledgeRetrievalResult.failed(
                    authorizedProjection, "RETRIEVAL_ERROR", exception.getMessage());
        }
    }

    @Override
    public KnowledgeEvaluationResult evaluate(KnowledgeEvaluationRequest request) {
        if (request == null || request.principal() == null || !request.principal().admin()) {
            log.warn("Admin retrieval evaluation denied: caller lacks admin privilege");
            return KnowledgeEvaluationResult.unauthorized();
        }
        if (StringUtils.isBlank(request.kbUuid())) {
            return KnowledgeEvaluationResult.failed("INVALID_KB", "Knowledge base uuid is required");
        }
        List<KbInfoResp> loaded = knowledgeBaseService.listByUuids(Set.of(request.kbUuid()));
        KbInfoResp kb = loaded == null || loaded.isEmpty() ? null : loaded.get(0);
        if (kb == null) {
            return KnowledgeEvaluationResult.failed(ErrorEnum.A_DATA_NOT_FOUND.getCode(), "Knowledge base not found");
        }

        Set<String> kbScope = Set.of(request.kbUuid());
        boolean intentRouting = request.intentRouting();
        Set<RetrievalRoute> retrievalRoutes = intentRouting ? Set.of() : Set.copyOf(toInternalRoutes(request.routes()));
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
                    ? Set.of() : discoverAvailableRoutes(kbScope);
            RetrievalPlan routingPlan = availableRoutes.isEmpty() ? null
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
        BgeReranker effectiveReranker = useReranker ? requireEvaluationReranker(kb) : null;
        ChatModel graphQueryModel = retrievalRoutes.contains(RetrievalRoute.GRAPH)
                ? LLMContext.getServiceById(kb.getIngestModelId(), true)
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
            List<RetrieverWrapper> wrappers = createEvaluationRetriever(createParam);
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
        Map<String, String> documentNames = getKnowledgeItemNames(allDocumentIds);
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
        List<KnowledgeFragment> selectedFragments = extractFragments(
                List.of(selectedWrapper),
                Map.of(request.kbUuid(), StringUtils.defaultString(kb.getTitle())));
        Set<KnowledgeRetrievalRoute> effectivePublicRoutes = toPublicRoutes(retrievalRoutes);
        List<Float> queryEmbeddingList = request.includeQueryEmbedding() && queryEmbedding != null
                ? floats(queryEmbedding.vector()) : null;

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

    protected List<RetrieverWrapper> createEvaluationRetriever(RetrieverCreateParam param) {
        return new CompositeRag(ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE).createRetriever(param);
    }

    private BgeReranker requireEvaluationReranker(KbInfoResp kb) {
        if (kb.getRerankModelId() == null || kb.getRerankModelId() <= 0) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        AiModel rerankModel = aiModelService.getByIdOrThrow(kb.getRerankModelId());
        if (!ZhiMeshConstant.ModelType.RERANK.equals(rerankModel.getType())) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        ModelPlatform platform = modelPlatformService.getByName(rerankModel.getPlatform());
        return new BgeReranker(rerankModel, platform);
    }

    private Map<String, String> getKnowledgeItemNames(List<String> itemUuids) {
        if (knowledgeBaseItemService == null || itemUuids == null || itemUuids.isEmpty()) {
            return Map.of();
        }
        return knowledgeBaseItemService.list(new LambdaQueryWrapper<KnowledgeBaseItem>()
                        .in(KnowledgeBaseItem::getUuid, itemUuids))
                .stream()
                .collect(java.util.stream.Collectors.toMap(
                        KnowledgeBaseItem::getUuid,
                        KnowledgeBaseItem::getTitle,
                        (left, right) -> left,
                        LinkedHashMap::new));
    }

    private static Set<KnowledgeRetrievalRoute> toPublicRoutes(Set<RetrievalRoute> routes) {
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

    private static List<Float> floats(float[] values) {
        List<Float> result = new ArrayList<>(values.length);
        for (float value : values) {
            result.add(value);
        }
        return result;
    }

    /**
     * Overridable seam for unit tests to exercise fragment & reference extraction
     * and failure handling without global static RAG context registration.
     */
    protected List<RetrieverWrapper> executeRetrieval(RetrieverCreateParam param, String queryText) {
        List<RetrieverWrapper> wrappers = new CompositeRag(
                ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE).createRetriever(param);
        Query query = Query.from(queryText);
        for (RetrieverWrapper wrapper : wrappers) {
            wrapper.setResponse(wrapper.getRetriever().retrieve(query));
        }
        return wrappers;
    }

    /**
     * Intersects candidate KBs with caller permissions via {@link KnowledgeBaseAccessService},
     * preserving system-KB whitelist handling, system-first ordering, and MAX_KNOWLEDGE_BASES cap.
     */
    List<KbInfoResp> resolveAuthorizedKnowledgeBases(KnowledgeRetrievalRequest request) {
        LinkedHashMap<Long, KbInfoResp> candidatesById = new LinkedHashMap<>();
        LinkedHashSet<Long> requestedIds = new LinkedHashSet<>(request.candidateKbIds());
        requestedIds.addAll(request.allowedSystemKbIds());
        if (!requestedIds.isEmpty()) {
            List<KbInfoResp> byIds = knowledgeBaseService.listByIds(new ArrayList<>(requestedIds));
            if (byIds != null) {
                for (KbInfoResp kb : byIds) {
                    if (kb != null && kb.getId() != null) {
                        candidatesById.putIfAbsent(kb.getId(), kb);
                    }
                }
            }
        }
        if (!request.candidateKbUuids().isEmpty()) {
            List<KbInfoResp> byUuids = knowledgeBaseService.listByUuids(request.candidateKbUuids());
            if (byUuids != null) {
                for (KbInfoResp kb : byUuids) {
                    if (kb != null && kb.getId() != null) {
                        candidatesById.putIfAbsent(kb.getId(), kb);
                    }
                }
            }
        }
        if (candidatesById.isEmpty()) {
            return List.of();
        }

        User principalUser = toAccessUser(request.principal());
        Set<Long> allowedSystemIds = request.allowedSystemKbIds();
        return candidatesById.values().stream()
                .filter(LocalKnowledgeRetrievalPort::isEnabled)
                .filter(kb -> isAuthorized(principalUser, kb, allowedSystemIds))
                .sorted(Comparator.comparing((KbInfoResp kb) -> !allowedSystemIds.contains(kb.getId())))
                .limit(ZhiMeshConstant.CharacterConstant.MAX_KNOWLEDGE_BASES)
                .toList();
    }

    private boolean isAuthorized(User principalUser, KbInfoResp kb, Set<Long> allowedSystemIds) {
        if (Boolean.TRUE.equals(kb.getIsSystem())) {
            return allowedSystemIds.contains(kb.getId());
        }
        return knowledgeBaseAccessService.canRead(principalUser, kb);
    }

    protected boolean isRouteConfigured(RetrievalRoute route) {
        String name = ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE;
        return switch (route) {
            case VECTOR -> EmbeddingRagContext.get(name) != null;
            case GRAPH -> GraphRagContext.get(name) != null;
            case BM25 -> Bm25RagContext.get(name) != null;
        };
    }

    private Set<RetrievalRoute> resolveEffectiveRoutes(String query,
                                                       Embedding queryEmbedding,
                                                       Set<String> activeKbUuids,
                                                       KnowledgeRetrievalStrategy strategy) {
        EnumSet<RetrievalRoute> requested = toInternalRoutes(strategy.routes());
        if (!strategy.intentRoutingEnabled()) {
            if (strategy.useAllAvailableRoutes()) {
                return Set.copyOf(discoverAvailableRoutes(activeKbUuids));
            }
            if (requested.isEmpty()) {
                return Set.of(RetrievalRoute.VECTOR);
            }
            return Set.copyOf(requested);
        }

        EnumSet<RetrievalRoute> availableRoutes = EnumSet.noneOf(RetrievalRoute.class);
        if (requested.isEmpty()) {
            availableRoutes.addAll(discoverAvailableRoutes(activeKbUuids));
        } else {
            availableRoutes.addAll(requested);
            if (availableRoutes.contains(RetrievalRoute.BM25)) {
                try {
                    if (!isRouteConfigured(RetrievalRoute.BM25)
                            || bm25ReadinessService == null
                            || !bm25ReadinessService.readyKnowledgeBases(activeKbUuids).containsAll(activeKbUuids)) {
                        availableRoutes.remove(RetrievalRoute.BM25);
                    }
                } catch (RuntimeException exception) {
                    availableRoutes.remove(RetrievalRoute.BM25);
                    log.warn("Unable to check BM25 readiness; continuing without BM25: {}", exception.getMessage());
                }
            }
            if (availableRoutes.contains(RetrievalRoute.GRAPH) && !isRouteConfigured(RetrievalRoute.GRAPH)) {
                availableRoutes.remove(RetrievalRoute.GRAPH);
            }
        }
        if (availableRoutes.isEmpty()) {
            availableRoutes.add(RetrievalRoute.VECTOR);
        }
        if (intentRoutingService == null) {
            return Set.copyOf(availableRoutes);
        }
        RetrievalPlan plan = intentRoutingService.route(
                query, queryEmbedding, null,
                Set.of(KnowledgeSourceType.DOCUMENT_KB), availableRoutes);
        return intentRoutingService.effectiveRoutes(plan);
    }

    private BgeReranker resolveReranker(List<KbInfoResp> authorizedKbs) {
        if (aiModelService == null || modelPlatformService == null) {
            return null;
        }
        try {
            Long configuredId = authorizedKbs.stream()
                    .map(KbInfoResp::getRerankModelId)
                    .filter(id -> id != null && id > 0)
                    .findFirst()
                    .orElse(null);
            AiModel model = configuredId == null
                    ? aiModelService.listEnabledByType(ZhiMeshConstant.ModelType.RERANK).stream()
                    .findFirst().orElse(null)
                    : aiModelService.getById(configuredId);
            if (model == null || !Boolean.TRUE.equals(model.getIsEnable())
                    || !ZhiMeshConstant.ModelType.RERANK.equals(model.getType())) {
                return null;
            }
            ModelPlatform platform = modelPlatformService.getByName(model.getPlatform());
            return platform == null ? null : new BgeReranker(model, platform);
        } catch (RuntimeException exception) {
            log.warn("Unable to configure request reranker; relevance gate will use conservative fallback: {}",
                    exception.getMessage());
            return null;
        }
    }

    private EnumSet<RetrievalRoute> discoverAvailableRoutes(Set<String> activeKbUuids) {
        EnumSet<RetrievalRoute> availableRoutes = EnumSet.noneOf(RetrievalRoute.class);
        if (isRouteConfigured(RetrievalRoute.VECTOR)) {
            availableRoutes.add(RetrievalRoute.VECTOR);
        }
        if (isRouteConfigured(RetrievalRoute.GRAPH)) {
            availableRoutes.add(RetrievalRoute.GRAPH);
        }
        if (isRouteConfigured(RetrievalRoute.BM25)) {
            try {
                if (bm25ReadinessService != null
                        && bm25ReadinessService.readyKnowledgeBases(activeKbUuids).containsAll(activeKbUuids)) {
                    availableRoutes.add(RetrievalRoute.BM25);
                }
            } catch (RuntimeException exception) {
                log.warn("Unable to check BM25 readiness; continuing without BM25: {}", exception.getMessage());
            }
        }
        if (availableRoutes.isEmpty()) {
            availableRoutes.add(RetrievalRoute.VECTOR);
        }
        return availableRoutes;
    }

    private ChatModel buildGraphQueryModel(AbstractLLMService llmService, List<KbInfoResp> activeKbs) {
        if (llmService != null) {
            return llmService.buildChatLLM(ChatModelBuilderProperties.builder()
                    .temperature(ZhiMeshConstant.LLM_TEMPERATURE_DEFAULT)
                    .build());
        }
        KbInfoResp primaryKb = activeKbs.isEmpty() ? null : activeKbs.get(0);
        if (primaryKb != null && primaryKb.getIngestModelId() != null && primaryKb.getIngestModelId() > 0) {
            return LLMContext.getServiceById(primaryKb.getIngestModelId(), true)
                    .buildChatLLM(ChatModelBuilderProperties.builder()
                            .temperature(primaryKb.getQueryLlmTemperature() == null
                                    ? ZhiMeshConstant.LLM_TEMPERATURE_DEFAULT
                                    : primaryKb.getQueryLlmTemperature())
                            .build());
        }
        return null;
    }

    private AbstractLLMService resolveLlmService(KnowledgeRetrievalStrategy strategy) {
        if (StringUtils.isBlank(strategy.modelPlatform()) && StringUtils.isBlank(strategy.modelName())) {
            return null;
        }
        try {
            return LLMContext.getServiceOrDefault(strategy.modelPlatform(), strategy.modelName());
        } catch (RuntimeException ignored) {
            return null;
        }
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

    public static KnowledgeTypedReferences extractReferencesFromKnowledgeWrappers(List<RetrieverWrapper> wrappers) {
        if (wrappers == null || wrappers.isEmpty()) {
            return KnowledgeTypedReferences.empty();
        }
        List<RetrieverWrapper> kbOnly = wrappers.stream()
                .filter(w -> w != null && ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE.equals(w.getContentFrom()))
                .toList();
        if (kbOnly.isEmpty()) {
            return KnowledgeTypedReferences.empty();
        }
        List<KnowledgeFragment> fragments = extractFragments(kbOnly, Map.of());
        return extractReferences(kbOnly, fragments);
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
                        for (Bm25ContentRetriever.Bm25RetrievedHit hit : bm25Retriever.getRetrievedHits()) {
                            bm25Hits.add(new KnowledgeTypedReferences.Bm25HitReference(
                                    hit.chunkUuid(), hit.kbUuid(), hit.kbItemUuid(),
                                    hit.content(), hit.score(), hit.rank()));
                        }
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

    private static AuthorizedKnowledgeBase toAuthorizedProjection(KbInfoResp kb) {
        return new AuthorizedKnowledgeBase(
                kb.getId(),
                kb.getUuid(),
                kb.getTitle(),
                kb.getRemark(),
                Boolean.TRUE.equals(kb.getIsSystem()),
                kb.getRerankTopN(),
                Boolean.TRUE.equals(kb.getIsStrict()),
                kb.getItemCount());
    }

    private static User toAccessUser(KnowledgePrincipal principal) {
        if (principal == null || !principal.isAuthenticated()) {
            return null;
        }
        User user = new User();
        user.setId(principal.userId());
        user.setUuid(principal.userUuid());
        user.setIsAdmin(principal.admin());
        return user;
    }

    private static boolean isEnabled(KbInfoResp kb) {
        return kb != null && !Boolean.FALSE.equals(kb.getIsEnabled());
    }

    private static int candidateCount(KnowledgeRetrievalRequest request) {
        return request.candidateKbIds().size()
                + request.allowedSystemKbIds().size()
                + request.candidateKbUuids().size();
    }

    private static EnumSet<RetrievalRoute> toInternalRoutes(Set<KnowledgeRetrievalRoute> routes) {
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

    @Autowired
    private LocalKnowledgeCatalog catalog;

    @Override
    public KnowledgeCatalog catalog() {
        return catalog;
    }
}
