package com.pppp.zhimesh.knowledge.retrieval;

import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseItemService;
import com.pppp.zhimesh.knowledge.graph.GraphRagContext;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseQueryService;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25RagContext;
import com.pppp.zhimesh.knowledge.retrieval.bm25.Bm25ReadinessService;
import com.pppp.zhimesh.knowledge.retrieval.intent.IntentRoutingService;
import com.pppp.zhimesh.knowledge.retrieval.intent.KnowledgeScopeDecision;
import com.pppp.zhimesh.knowledge.retrieval.intent.KnowledgeScopePreflightGate;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.languagemodel.SyncChatModelHandle;
import com.pppp.zhimesh.platform.rag.BgeReranker;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.filter.comparison.IsIn;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.KB_UUID;

/**
 * In-process knowledge-module implementation of {@link KnowledgeRetrievalPort}.
 *
 * <p>Coordinates candidate KB authorization intersection, scope preflight,
 * route selection, LangChain4j retriever assembly, fragment extraction, and
 * typed citation extraction via {@link KnowledgeRetrievalSupport},
 * {@link KnowledgeReferenceExtractor}, and {@link KnowledgeEvaluationExecutor}.</p>
 */
@Slf4j
@Service
public class LocalKnowledgeRetrievalPort implements KnowledgeRetrievalPort {

    private final KnowledgeRetrievalSupport support;
    private final KnowledgeEvaluationExecutor evaluationExecutor;
    private final EmbeddingModel embeddingModel;
    private final KnowledgeScopePreflightGate scopePreflightGate;

    @Autowired
    private LocalKnowledgeCatalog catalog;

    public LocalKnowledgeRetrievalPort(KnowledgeBaseQueryService knowledgeBaseQueryService,
                                       KnowledgeBaseAccessService knowledgeBaseAccessService,
                                       EmbeddingModel embeddingModel,
                                       KnowledgeScopePreflightGate scopePreflightGate,
                                       IntentRoutingService intentRoutingService,
                                       Bm25ReadinessService bm25ReadinessService,
                                       AiModelService aiModelService,
                                       ModelPlatformService modelPlatformService,
                                       ZhiMeshProperties properties) {
        this(knowledgeBaseQueryService, null, knowledgeBaseAccessService, embeddingModel,
                scopePreflightGate, intentRoutingService, bm25ReadinessService,
                aiModelService, modelPlatformService, properties);
    }

    @Autowired
    public LocalKnowledgeRetrievalPort(KnowledgeBaseQueryService knowledgeBaseQueryService,
                                       KnowledgeBaseItemService knowledgeBaseItemService,
                                       KnowledgeBaseAccessService knowledgeBaseAccessService,
                                       EmbeddingModel embeddingModel,
                                       KnowledgeScopePreflightGate scopePreflightGate,
                                       IntentRoutingService intentRoutingService,
                                       Bm25ReadinessService bm25ReadinessService,
                                       AiModelService aiModelService,
                                       ModelPlatformService modelPlatformService,
                                       ZhiMeshProperties properties) {
        this.support = new KnowledgeRetrievalSupport(
                knowledgeBaseQueryService, knowledgeBaseItemService, knowledgeBaseAccessService,
                intentRoutingService, bm25ReadinessService, aiModelService, modelPlatformService);
        this.evaluationExecutor = new KnowledgeEvaluationExecutor(
                knowledgeBaseQueryService, support, embeddingModel,
                scopePreflightGate, intentRoutingService, bm25ReadinessService, properties);
        this.embeddingModel = embeddingModel;
        this.scopePreflightGate = scopePreflightGate;
    }

    @Override
    public KnowledgeRetrievalResult retrieve(KnowledgeRetrievalRequest request) {
        if (request == null || !request.hasCandidates()) {
            return KnowledgeRetrievalResult.noHit(List.of(), false);
        }

        List<KbInfoResp> authorizedKbs = resolveAuthorizedKnowledgeBases(request);
        if (authorizedKbs.isEmpty()) {
            log.info("Knowledge retrieval rejected: caller has no access to candidate scope, candidateCount:{}",
                    KnowledgeRetrievalSupport.candidateCount(request));
            return KnowledgeRetrievalResult.unauthorized();
        }
        List<AuthorizedKnowledgeBase> authorizedProjection = authorizedKbs.stream()
                .map(KnowledgeRetrievalSupport::toAuthorizedProjection)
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

            Set<RetrievalRoute> effectiveRoutes = support.resolveEffectiveRoutes(
                    effectiveQuery, queryEmbedding, activeKbUuids, strategy, this::isRouteConfigured);
            if (effectiveRoutes.isEmpty()) {
                log.info("Knowledge retrieval skipped: no effective retrieval route");
                return KnowledgeRetrievalResult.noHit(authorizedProjection, false);
            }

            List<KbInfoResp> activeKbs = authorizedKbs.stream()
                    .filter(kb -> activeKbUuids.contains(kb.getUuid()))
                    .toList();
            SyncChatModelHandle modelHandle = support.resolveModelHandle(strategy);
            TokenCountEstimator tokenEstimator = modelHandle == null ? null : modelHandle.resolveTokenCountEstimator();
            ChatModel graphQueryModel = null;
            if (effectiveRoutes.contains(RetrievalRoute.GRAPH)) {
                try {
                    graphQueryModel = support.buildGraphQueryModel(modelHandle, activeKbs);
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

            BgeReranker reranker = strategy.rerankEnabled() ? support.resolveReranker(authorizedKbs) : null;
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
                    : (modelHandle != null && modelHandle.getAiModel() != null
                    && modelHandle.getAiModel().getMaxInputTokens() != null
                    ? modelHandle.getAiModel().getMaxInputTokens() : 0);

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

            List<KnowledgeFragment> fragments = KnowledgeReferenceExtractor.extractFragments(
                    wrappers, authorizedTitleByUuid);
            KnowledgeTypedReferences references = KnowledgeReferenceExtractor.extractReferences(wrappers, fragments);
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
        return evaluationExecutor.evaluate(request, this::isRouteConfigured, this::createEvaluationRetriever);
    }

    @Override
    public KnowledgeCatalog catalog() {
        return catalog;
    }

    List<KbInfoResp> resolveAuthorizedKnowledgeBases(KnowledgeRetrievalRequest request) {
        return support.resolveAuthorizedKnowledgeBases(request);
    }

    protected List<RetrieverWrapper> createEvaluationRetriever(RetrieverCreateParam param) {
        return new CompositeRag(ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE).createRetriever(param);
    }

    protected List<RetrieverWrapper> executeRetrieval(RetrieverCreateParam param, String queryText) {
        List<RetrieverWrapper> wrappers = new CompositeRag(
                ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE).createRetriever(param);
        Query query = Query.from(queryText);
        for (RetrieverWrapper wrapper : wrappers) {
            wrapper.setResponse(wrapper.getRetriever().retrieve(query));
        }
        return wrappers;
    }

    protected boolean isRouteConfigured(RetrievalRoute route) {
        String name = ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE;
        return switch (route) {
            case VECTOR -> EmbeddingRagContext.get(name) != null;
            case GRAPH -> GraphRagContext.get(name) != null;
            case BM25 -> Bm25RagContext.get(name) != null;
        };
    }

    public static KnowledgeTypedReferences extractReferencesFromKnowledgeWrappers(List<RetrieverWrapper> wrappers) {
        return KnowledgeReferenceExtractor.extractReferencesFromKnowledgeWrappers(wrappers);
    }

    static List<KnowledgeFragment> extractFragments(List<RetrieverWrapper> wrappers,
                                                    Map<String, String> authorizedTitleByUuid) {
        return KnowledgeReferenceExtractor.extractFragments(wrappers, authorizedTitleByUuid);
    }

    static KnowledgeTypedReferences extractReferences(List<RetrieverWrapper> wrappers,
                                                      List<KnowledgeFragment> fragments) {
        return KnowledgeReferenceExtractor.extractReferences(wrappers, fragments);
    }
}
