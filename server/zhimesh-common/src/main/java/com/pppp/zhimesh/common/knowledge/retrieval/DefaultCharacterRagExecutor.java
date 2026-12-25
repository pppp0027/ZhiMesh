package com.pppp.zhimesh.common.knowledge.retrieval;

import com.pppp.zhimesh.common.knowledge.rag.BgeReranker;
import com.pppp.zhimesh.common.knowledge.rag.CompositeRag;
import com.pppp.zhimesh.common.knowledge.rag.EmbeddingRagContext;
import com.pppp.zhimesh.common.knowledge.rag.intent.IntentRoutingService;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeScopeDecision;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeScopePreflightGate;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeSourceType;
import com.pppp.zhimesh.common.knowledge.rag.intent.RetrievalPlan;
import com.pppp.zhimesh.common.knowledge.vo.RetrievalQueryContext;
import com.pppp.zhimesh.common.knowledge.vo.RetrieverCreateParam;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import com.pppp.zhimesh.common.platform.rag.CharacterRagExecutor;
import com.pppp.zhimesh.common.platform.service.AiModelService;
import com.pppp.zhimesh.common.platform.service.ModelPlatformService;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.filter.Filter;
import dev.langchain4j.store.embedding.filter.comparison.IsEqualTo;
import dev.langchain4j.store.embedding.filter.comparison.IsIn;
import dev.langchain4j.store.embedding.filter.comparison.IsNotEqualTo;
import dev.langchain4j.store.embedding.filter.logical.And;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.CHARACTER_ID;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.KB_UUID;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.MetadataKey.MEMORY_TYPE;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RAG_RETRIEVE_MIN_SCORE_DEFAULT;

/**
 * Knowledge-domain implementation of {@link CharacterRagExecutor}.
 * Keeps all RAG retriever assembly inside {@code common.knowledge} while
 * allowing {@code common.chat} to depend solely on the {@code platform.rag} interface.
 */
@Slf4j
@Component
public class DefaultCharacterRagExecutor implements CharacterRagExecutor {

    private static final String MEMORY_TYPE_EPISODIC_DESC = "episodic";

    @Override
    public List<RetrieverWrapper> retrieveMemory(Long characterId,
                                                 AbstractLLMService llmService,
                                                 EmbeddingModel embeddingModel,
                                                 String retrievalQuery,
                                                 MemoryChannelRequest memoryRequest) {
        if (memoryRequest == null || memoryRequest.isEmpty()) {
            return List.of();
        }
        boolean hasSemantic = memoryRequest.includeSemantic()
                && EmbeddingRagContext.get(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY) != null;
        boolean hasEpisodic = memoryRequest.includeEpisodic()
                && EmbeddingRagContext.get(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC) != null;
        if (!hasSemantic && !hasEpisodic) {
            return List.of();
        }

        RetrievalQueryContext queryContext = RetrievalQueryContext.create(retrievalQuery, embeddingModel);
        TokenCountEstimator tokenEstimator = llmService.resolveTokenCountEstimator();
        ZhiMeshProperties properties = SpringUtil.getBean(ZhiMeshProperties.class);
        BgeReranker reranker = resolveReranker(List.of());
        int memoryCandidateResults = memoryRequest.autoProbe()
                ? Math.max(1, properties.getMemory().getAutoProbeCandidateResults())
                : Math.max(1, properties.getMemory().getExplicitCandidateResults());
        int memoryMaxResults = memoryRequest.autoProbe()
                ? Math.max(1, properties.getMemory().getAutoProbeMaxResults())
                : Math.max(1, properties.getMemory().getExplicitMaxResults());
        memoryMaxResults = Math.min(memoryMaxResults, memoryCandidateResults);
        double memoryMinScore = memoryRequest.autoProbe()
                ? clampScore(properties.getMemory().getAutoProbeMinScore())
                : clampScore(properties.getMemory().getRetrieveMinScore());

        List<RetrieverWrapper> memoryWrappers = new ArrayList<>();
        if (hasSemantic) {
            Filter semanticFilter = new And(
                    new IsEqualTo(CHARACTER_ID, characterId),
                    new IsNotEqualTo(MEMORY_TYPE, MEMORY_TYPE_EPISODIC_DESC));
            RetrieverCreateParam memoryRetrieveParam = RetrieverCreateParam.builder()
                    .retrievalRoutes(Set.of(RetrievalRoute.VECTOR))
                    .queryEmbedding(queryContext.embedding())
                    .tokenEstimator(tokenEstimator)
                    .filter(semanticFilter)
                    .maxResults(memoryCandidateResults)
                    .minScore(memoryMinScore)
                    .breakIfSearchMissed(false)
                    .reranker(reranker)
                    .rerankTopN(memoryMaxResults)
                    .relevanceGateEnabled(true)
                    .build();
            memoryWrappers.addAll(new CompositeRag(
                    ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY).createRetriever(memoryRetrieveParam));
        }
        if (hasEpisodic) {
            RetrieverCreateParam episodicRetrieveParam = RetrieverCreateParam.builder()
                    .retrievalRoutes(Set.of(RetrievalRoute.VECTOR))
                    .queryEmbedding(queryContext.embedding())
                    .tokenEstimator(tokenEstimator)
                    .filter(new IsEqualTo(CHARACTER_ID, characterId))
                    .maxResults(memoryCandidateResults)
                    .minScore(memoryMinScore)
                    .breakIfSearchMissed(false)
                    .reranker(reranker)
                    .rerankTopN(memoryMaxResults)
                    .relevanceGateEnabled(true)
                    .build();
            memoryWrappers.addAll(new CompositeRag(
                    ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC)
                    .createRetriever(episodicRetrieveParam));
        }

        executeRetrieverWrappers(memoryWrappers, retrievalQuery, properties);
        return memoryWrappers;
    }

    @Override
    public List<RetrieverWrapper> retrieveCombinedLegacy(Long characterId,
                                                         List<KbInfoResp> filteredKb,
                                                         AbstractLLMService llmService,
                                                         EmbeddingModel embeddingModel,
                                                         String rawQuery,
                                                         String retrievalQuery,
                                                         boolean queryRewritten,
                                                         MemoryChannelRequest memoryRequest,
                                                         Runnable onKnowledgeSearching) {
        RetrievalQueryContext queryContext = RetrievalQueryContext.create(retrievalQuery, embeddingModel);
        List<Embedding> scopeEmbeddings = new ArrayList<>();
        scopeEmbeddings.add(queryContext.embedding());
        if (queryRewritten) {
            scopeEmbeddings.add(embeddingModel.embed(rawQuery).content());
        }
        TokenCountEstimator tokenEstimator = llmService.resolveTokenCountEstimator();

        List<RetrieverWrapper> retrieverWrappers = new ArrayList<>();
        Set<String> attachedKbUuids = new LinkedHashSet<>(
                filteredKb.stream().map(KbInfoResp::getUuid)
                        .filter(StringUtils::isNotBlank).toList());
        KnowledgeScopeDecision scopeDecision = SpringUtil.getBean(KnowledgeScopePreflightGate.class)
                .evaluate(rawQuery, retrievalQuery, scopeEmbeddings, filteredKb);
        boolean knowledgeScopeAllowed = !scopeDecision.skipKnowledgeBaseRouting();
        Set<String> kbUuids = resolveKnowledgeBaseRetrievalScope(filteredKb, scopeDecision);
        if (scopeDecision.hasRetrievalScope()) {
            log.info("Knowledge-base scope filtered before retrieval, originalKbCount:{}, retainedKbCount:{}, "
                            + "excludedKbCount:{}, reason:{}",
                    attachedKbUuids.size(), kbUuids.size(), attachedKbUuids.size() - kbUuids.size(),
                    scopeDecision.reason());
        }
        EnumSet<RetrievalRoute> availableRoutes = EnumSet.noneOf(RetrievalRoute.class);
        if (!kbUuids.isEmpty() && knowledgeScopeAllowed) {
            availableRoutes.add(RetrievalRoute.VECTOR);
            availableRoutes.add(RetrievalRoute.GRAPH);
            log.info("Preparing to search related knowledge bases, kbCount:{},questionChars:{}",
                    kbUuids.size(), StringUtils.length(rawQuery));
            try {
                KnowledgeRetrievalPort retrievalPort = SpringUtil.getBean(KnowledgeRetrievalPort.class);
                if (retrievalPort.catalog().readyKnowledgeBases(kbUuids).containsAll(kbUuids)) {
                    availableRoutes.add(RetrievalRoute.BM25);
                }
            } catch (RuntimeException exception) {
                log.warn("Unable to check BM25 readiness for character knowledge bases; using vector/graph: {}",
                        exception.getMessage());
            }
        } else if (!kbUuids.isEmpty()) {
            log.info("Knowledge-base intent recognition and retrieval skipped by scope preflight, reason:{}",
                    scopeDecision.reason());
        }

        IntentRoutingService routingService = SpringUtil.getBean(IntentRoutingService.class);
        RetrievalPlan routingPlan = kbUuids.isEmpty() || !knowledgeScopeAllowed
                ? null : routingService.route(retrievalQuery, queryContext.embedding(), null,
                Set.of(KnowledgeSourceType.DOCUMENT_KB), availableRoutes);
        Set<RetrievalRoute> effectiveRoutes = routingPlan == null
                ? Set.of() : routingService.effectiveRoutes(routingPlan);
        boolean noMemory = memoryRequest == null || memoryRequest.isEmpty();
        if (noMemory && effectiveRoutes.isEmpty()) {
            return List.of();
        }
        ZhiMeshProperties properties = SpringUtil.getBean(ZhiMeshProperties.class);
        BgeReranker reranker = resolveReranker(filteredKb);
        List<KbInfoResp> retrievalKnowledgeBases = filteredKb.stream()
                .filter(kb -> kbUuids.contains(kb.getUuid())).toList();
        int rerankTopN = retrievalKnowledgeBases.stream().map(KbInfoResp::getRerankTopN)
                .filter(value -> value != null && value > 0).max(Integer::compareTo).orElse(3);
        int memoryCandidateResults = memoryRequest != null && memoryRequest.autoProbe()
                ? Math.max(1, properties.getMemory().getAutoProbeCandidateResults())
                : Math.max(1, properties.getMemory().getExplicitCandidateResults());
        int memoryMaxResults = memoryRequest != null && memoryRequest.autoProbe()
                ? Math.max(1, properties.getMemory().getAutoProbeMaxResults())
                : Math.max(1, properties.getMemory().getExplicitMaxResults());
        memoryMaxResults = Math.min(memoryMaxResults, memoryCandidateResults);
        double memoryMinScore = memoryRequest != null && memoryRequest.autoProbe()
                ? clampScore(properties.getMemory().getAutoProbeMinScore())
                : clampScore(properties.getMemory().getRetrieveMinScore());

        if (memoryRequest != null && memoryRequest.includeSemantic()) {
            Filter semanticFilter = new And(
                    new IsEqualTo(CHARACTER_ID, characterId),
                    new IsNotEqualTo(MEMORY_TYPE, MEMORY_TYPE_EPISODIC_DESC));
            RetrieverCreateParam memoryRetrieveParam = RetrieverCreateParam.builder()
                    .retrievalRoutes(Set.of(RetrievalRoute.VECTOR))
                    .queryEmbedding(queryContext.embedding())
                    .tokenEstimator(tokenEstimator)
                    .filter(semanticFilter)
                    .maxResults(memoryCandidateResults)
                    .minScore(memoryMinScore)
                    .breakIfSearchMissed(false)
                    .reranker(reranker)
                    .rerankTopN(memoryMaxResults)
                    .relevanceGateEnabled(true)
                    .build();
            retrieverWrappers.addAll(new CompositeRag(
                    ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY).createRetriever(memoryRetrieveParam));
        }

        if (memoryRequest != null && memoryRequest.includeEpisodic()
                && EmbeddingRagContext.get(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC) != null) {
            RetrieverCreateParam episodicRetrieveParam = RetrieverCreateParam.builder()
                    .retrievalRoutes(Set.of(RetrievalRoute.VECTOR))
                    .queryEmbedding(queryContext.embedding())
                    .tokenEstimator(tokenEstimator)
                    .filter(new IsEqualTo(CHARACTER_ID, characterId))
                    .maxResults(memoryCandidateResults)
                    .minScore(memoryMinScore)
                    .breakIfSearchMissed(false)
                    .reranker(reranker)
                    .rerankTopN(memoryMaxResults)
                    .relevanceGateEnabled(true)
                    .build();
            retrieverWrappers.addAll(new CompositeRag(
                    ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC)
                    .createRetriever(episodicRetrieveParam));
        }

        if (!kbUuids.isEmpty()) {
            if (!effectiveRoutes.isEmpty()) {
                ChatModel graphQueryModel = null;
                if (effectiveRoutes.contains(RetrievalRoute.GRAPH)) {
                    try {
                        graphQueryModel = llmService.buildChatLLM(
                                ChatModelBuilderProperties.builder()
                                        .temperature(ZhiMeshConstant.LLM_TEMPERATURE_DEFAULT)
                                        .build());
                    } catch (RuntimeException exception) {
                        EnumSet<RetrievalRoute> fallback = EnumSet.copyOf(effectiveRoutes);
                        fallback.remove(RetrievalRoute.GRAPH);
                        if (fallback.isEmpty()) {
                            throw exception;
                        }
                        effectiveRoutes = Set.copyOf(fallback);
                        log.warn("Unable to initialize graph retrieval for character knowledge bases; "
                                        + "continuing with remaining routes, kbUuids:{}, routes:{}, reason:{}",
                                kbUuids, effectiveRoutes, exception.getMessage());
                    }
                }
                RetrieverCreateParam kbRetrieveParam = RetrieverCreateParam.builder()
                        .retrievalRoutes(effectiveRoutes)
                        .knowledgeBaseUuids(Set.copyOf(kbUuids))
                        .chatModel(graphQueryModel)
                        .queryEmbedding(effectiveRoutes.contains(RetrievalRoute.VECTOR)
                                ? queryContext.embedding() : null)
                        .tokenEstimator(tokenEstimator)
                        .filter(new IsIn(KB_UUID, kbUuids))
                        .maxResults(3)
                        .minScore(RAG_RETRIEVE_MIN_SCORE_DEFAULT)
                        .breakIfSearchMissed(false)
                        .reranker(reranker)
                        .rerankTopN(rerankTopN)
                        .rerankSingleCandidate(true)
                        .maxInputTokens(llmService.getAiModel().getMaxInputTokens())
                        .relevanceGateEnabled(true)
                        .build();
                List<RetrieverWrapper> kbRetrievers = new CompositeRag(
                        ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE).createRetriever(kbRetrieveParam);
                retrieverWrappers.addAll(kbRetrievers);
                if (onKnowledgeSearching != null) {
                    onKnowledgeSearching.run();
                }
            } else {
                log.info("Knowledge-base retrieval skipped by enforced NO_RAG intent");
            }
        }

        executeRetrieverWrappers(retrieverWrappers, retrievalQuery, properties);
        return retrieverWrappers;
    }

    public static Set<String> resolveKnowledgeBaseRetrievalScope(List<KbInfoResp> filteredKb,
                                                                 KnowledgeScopeDecision decision) {
        Set<String> attached = new LinkedHashSet<>();
        if (filteredKb != null) {
            filteredKb.stream().map(KbInfoResp::getUuid)
                    .filter(StringUtils::isNotBlank).forEach(attached::add);
        }
        if (decision == null || !decision.hasRetrievalScope()) {
            return attached;
        }
        attached.retainAll(decision.retrievalKnowledgeBaseUuids());
        return attached;
    }

    private static void executeRetrieverWrappers(List<RetrieverWrapper> retrieverWrappers,
                                                 String retrievalQuery,
                                                 ZhiMeshProperties properties) {
        if (retrieverWrappers.isEmpty()) {
            return;
        }
        AsyncTaskExecutor channelExecutor = null;
        try {
            channelExecutor = SpringUtil.getBean("ragChannelExecutor", AsyncTaskExecutor.class);
        } catch (Exception ignored) {
            // No Spring context (unit tests): fall back to sequential execution.
        }
        if (null == channelExecutor) {
            for (RetrieverWrapper retriever : retrieverWrappers) {
                try {
                    List<Content> contents = retriever.getRetriever().retrieve(Query.from(retrievalQuery));
                    retriever.setResponse(contents);
                } catch (Exception e) {
                    log.error("Retrieve content error", e);
                }
            }
            return;
        }
        long outerBudgetMs = Math.max(properties.getRetrieval().getGraphTimeoutMs(),
                properties.getRetrieval().getVectorTimeoutMs()) * 2
                + properties.getRetrieval().getRerankTimeoutMs() + 5000L;
        List<Future<?>> channelFutures = new ArrayList<>(retrieverWrappers.size());
        for (RetrieverWrapper retriever : retrieverWrappers) {
            channelFutures.add(channelExecutor.submit(() -> {
                try {
                    retriever.setResponse(retriever.getRetriever().retrieve(Query.from(retrievalQuery)));
                } catch (Exception e) {
                    log.error("Retrieve content error", e);
                }
            }));
        }
        for (int i = 0; i < channelFutures.size(); i++) {
            try {
                channelFutures.get(i).get(outerBudgetMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException timeout) {
                channelFutures.get(i).cancel(true);
                log.error("Retrieve channel exceeded outer budget {}ms, contentFrom:{}",
                        outerBudgetMs, retrieverWrappers.get(i).getContentFrom());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                channelFutures.forEach(future -> future.cancel(true));
                log.error("Retrieve channels interrupted", interrupted);
                break;
            } catch (ExecutionException executed) {
                log.error("Retrieve content error", executed.getCause());
            }
        }
    }

    private static BgeReranker resolveReranker(List<KbInfoResp> knowledgeBases) {
        try {
            AiModelService aiModelService = SpringUtil.getBean(AiModelService.class);
            Long configuredId = knowledgeBases.stream()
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
            ModelPlatform platform = SpringUtil.getBean(ModelPlatformService.class)
                    .getByName(model.getPlatform());
            return platform == null ? null : new BgeReranker(model, platform);
        } catch (RuntimeException exception) {
            log.warn("Unable to configure request reranker; relevance gate will use conservative fallback: {}",
                    exception.getMessage());
            return null;
        }
    }

    private static double clampScore(double score) {
        return Math.max(0D, Math.min(1D, score));
    }
}
