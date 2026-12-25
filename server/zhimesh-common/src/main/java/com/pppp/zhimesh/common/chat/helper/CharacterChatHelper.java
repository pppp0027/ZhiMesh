package com.pppp.zhimesh.common.chat.helper;
import com.pppp.zhimesh.common.platform.util.SpringUtil;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.chat.enums.MemoryType;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import com.pppp.zhimesh.common.knowledge.rag.BgeReranker;
import com.pppp.zhimesh.common.knowledge.rag.CompositeRag;
import com.pppp.zhimesh.common.knowledge.rag.EmbeddingRagContext;
import com.pppp.zhimesh.common.knowledge.rag.LabeledEvidenceFormatter;
import com.pppp.zhimesh.common.knowledge.rag.intent.ContextualQueryRewriter;
import com.pppp.zhimesh.common.knowledge.rag.intent.IntentRoutingService;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeScopeDecision;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeScopePreflightGate;
import com.pppp.zhimesh.common.knowledge.rag.intent.KnowledgeSourceType;
import com.pppp.zhimesh.common.knowledge.rag.intent.MemoryRetrievalMode;
import com.pppp.zhimesh.common.knowledge.rag.intent.MemoryRetrievalPolicy;
import com.pppp.zhimesh.common.knowledge.rag.intent.RetrievalPlan;
import com.pppp.zhimesh.common.knowledge.rag.intent.RetrievalRoute;
import com.pppp.zhimesh.common.platform.service.AiModelService;
import com.pppp.zhimesh.common.chat.service.CharacterService;
import com.pppp.zhimesh.common.platform.service.ModelPlatformService;
import com.pppp.zhimesh.common.chat.service.UserMcpService;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.common.knowledge.vo.RetrieverCreateParam;
import com.pppp.zhimesh.common.knowledge.vo.RetrievalQueryContext;
import com.pppp.zhimesh.common.knowledge.vo.RetrieverWrapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.mcp.client.McpClient;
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
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.core.task.AsyncTaskExecutor;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collections;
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
 * Character 聊天辅助类
 * <p>
 * 从 {@link com.pppp.zhimesh.common.chat.service.CharacterMessageService} 提取的核心逻辑，
 * 供 Agent 节点和 Character 聊天服务共用。
 * </p>
 * <p>
 * Character chat helper — core logic extracted from CharacterMessageService,
 * shared between Agent node and Character chat service.
 * </p>
 */
@Slf4j
public class CharacterChatHelper {

    private CharacterChatHelper() {
    }

    /**
     * 多知识库搜索、记忆搜索
     * <p>
     * Concurrent RAG retrieval from knowledge bases and character memory.
     * </p>
     *
     * @param characterId 角色ID / Character ID
     * @param filteredKb  有效的已关联的知识库 / Filtered enabled knowledge bases
     * @param llmService  大模型服务 / LLM service
     * @param embeddingModel 向量化模型 / Embedding model
     * @param queryText   查询文本 / Query text
     * @param memoryId short-term memory used only when the query needs context
     * @return 检索结果列表 / Retrieval result list
     */
    public static List<RetrieverWrapper> retrieve(Long characterId, List<KbInfoResp> filteredKb,
                                                  AbstractLLMService llmService, EmbeddingModel embeddingModel,
                                                  String queryText, String memoryId) {
        return retrieve(characterId, filteredKb, llmService, embeddingModel, queryText, memoryId, false);
    }

    /**
     * 多知识库搜索、记忆搜索
     * <p>
     * Concurrent RAG retrieval from knowledge bases and character memory.
     * </p>
     *
     * @param characterId 角色ID / Character ID
     * @param filteredKb  有效的已关联的知识库 / Filtered enabled knowledge bases
     * @param llmService  大模型服务 / LLM service
     * @param embeddingModel 向量化模型 / Embedding model
     * @param queryText   查询文本 / Query text
     * @param memoryId short-term memory used only when the query needs context
     * @param modelAuthoredQuery query 是否由 Agentic 工具循环中的模型自拟：
     *                           此时跳过 ContextualQueryRewriter 改写（模型已带全上下文，
     *                           改写属于重复 LLM 调用）/ whether the query was authored by
     *                           the agentic tool loop's model: skips the contextual
     *                           rewrite, which would be a redundant LLM call
     * @return 检索结果列表 / Retrieval result list
     */
    public static List<RetrieverWrapper> retrieve(Long characterId, List<KbInfoResp> filteredKb,
                                                  AbstractLLMService llmService, EmbeddingModel embeddingModel,
                                                  String queryText, String memoryId, boolean modelAuthoredQuery) {
        return retrieve(characterId, filteredKb, llmService, embeddingModel, queryText, memoryId,
                modelAuthoredQuery, null);
    }

    /**
     * 7 参重载的完整入口：SSE 聊天路径传入 knowledgeSearchingSseUuid，使"正在检索
     * 知识库"前端状态只在 RAG 门控（NO_RAG 短路/范围门控/意图路由）真正放行知识库
     * 检索时、且检索即将执行前发送；Agentic 工具路径传 null（工具调用已有独立的
     * 前端状态，避免状态互相覆盖）。
     * <p>
     * Full entry point of the 7-arg overload: SSE chat callers pass
     * knowledgeSearchingSseUuid so the "searching knowledge" frontend state is
     * emitted only when the RAG gates (NO_RAG short-circuit / scope preflight /
     * intent routing) actually admit knowledge-base retrieval, right before it
     * executes; the agentic tool path passes null (tool calls already have
     * their own frontend state, which must not be overwritten).
     */
    public static List<RetrieverWrapper> retrieve(Long characterId, List<KbInfoResp> filteredKb,
                                                  AbstractLLMService llmService, EmbeddingModel embeddingModel,
                                                  String queryText, String memoryId, boolean modelAuthoredQuery,
                                                  String knowledgeSearchingSseUuid) {
        MemoryRetrievalPolicy memoryPolicy = SpringUtil.getBean(MemoryRetrievalPolicy.class);
        if (shouldSkipAllExternalSources(queryText, memoryPolicy)) {
            log.debug("Retrieval preflight skipped all external sources, questionChars:{}",
                    StringUtils.length(queryText));
            return List.of();
        }
        ContextualQueryRewriter.Result resolvedQuery = resolveRetrievalQuery(
                queryText, filteredKb, memoryId, llmService, modelAuthoredQuery);
        String retrievalQuery = resolvedQuery.retrievalQuery();
        RetrievalQueryContext queryContext = RetrievalQueryContext.create(retrievalQuery, embeddingModel);
        List<Embedding> scopeEmbeddings = new ArrayList<>();
        scopeEmbeddings.add(queryContext.embedding());
        if (resolvedQuery.rewritten()) {
            scopeEmbeddings.add(embeddingModel.embed(queryText).content());
        }
        TokenCountEstimator tokenEstimator = llmService.resolveTokenCountEstimator();

        List<RetrieverWrapper> retrieverWrappers = new ArrayList<>();
        Set<String> attachedKbUuids = new LinkedHashSet<>(
                filteredKb.stream().map(KbInfoResp::getUuid)
                        .filter(StringUtils::isNotBlank).toList());
        KnowledgeScopeDecision scopeDecision = SpringUtil.getBean(KnowledgeScopePreflightGate.class)
                .evaluate(queryText, retrievalQuery, scopeEmbeddings, filteredKb);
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
                    kbUuids.size(), StringUtils.length(queryText));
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
        MemoryRetrievalMode memoryMode = memoryPolicy.decide(
                queryText, routingPlan == null ? null : routingPlan.decision());
        Set<RetrievalRoute> effectiveRoutes = routingPlan == null
                ? Set.of() : routingService.effectiveRoutes(routingPlan);
        if (memoryMode == MemoryRetrievalMode.NONE && effectiveRoutes.isEmpty()) {
            return List.of();
        }
        ZhiMeshProperties properties = SpringUtil.getBean(ZhiMeshProperties.class);
        BgeReranker reranker = resolveReranker(filteredKb);
        List<KbInfoResp> retrievalKnowledgeBases = filteredKb.stream()
                .filter(kb -> kbUuids.contains(kb.getUuid())).toList();
        int rerankTopN = retrievalKnowledgeBases.stream().map(KbInfoResp::getRerankTopN)
                .filter(value -> value != null && value > 0).max(Integer::compareTo).orElse(3);
        int memoryCandidateResults = memoryMode.isAuto()
                ? Math.max(1, properties.getMemory().getAutoProbeCandidateResults())
                : Math.max(1, properties.getMemory().getExplicitCandidateResults());
        int memoryMaxResults = memoryMode.isAuto()
                ? Math.max(1, properties.getMemory().getAutoProbeMaxResults())
                : Math.max(1, properties.getMemory().getExplicitMaxResults());
        memoryMaxResults = Math.min(memoryMaxResults, memoryCandidateResults);
        double memoryMinScore = memoryMode.isAuto()
                ? clampScore(properties.getMemory().getAutoProbeMinScore())
                : clampScore(properties.getMemory().getRetrieveMinScore());

        if (memoryMode.includesSemantic()) {
            Filter semanticFilter = new And(
                    new IsEqualTo(CHARACTER_ID, characterId),
                    new IsNotEqualTo(MEMORY_TYPE, MemoryType.EPISODIC.getDesc()));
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
                    // 单候选不再强制远程 rerank（跨境 ~600ms 纯时延）：记忆候选已过本通道
                    // minScore 向量门，对 1 个候选 rerank 无排序意义；KB 通道保持强制
                    // （rerank 分数是它唯一的相关性过滤门）
                    // A single candidate skips the forced remote rerank (~600ms of pure
                    // cross-border latency): memory candidates already passed this
                    // channel's minScore vector gate and reranking one candidate has no
                    // ordering value; the KB channel keeps forcing (its rerank score is
                    // that channel's only relevance gate)
                    .build();
            retrieverWrappers.addAll(new CompositeRag(
                    ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY).createRetriever(memoryRetrieveParam));
        }

        if (memoryMode.includesEpisodic()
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
                    // 单候选不再强制远程 rerank（跨境 ~600ms 纯时延）：记忆候选已过本通道
                    // minScore 向量门，对 1 个候选 rerank 无排序意义；KB 通道保持强制
                    // （rerank 分数是它唯一的相关性过滤门）
                    // A single candidate skips the forced remote rerank (~600ms of pure
                    // cross-border latency): memory candidates already passed this
                    // channel's minScore vector gate and reranking one candidate has no
                    // ordering value; the KB channel keeps forcing (its rerank score is
                    // that channel's only relevance gate)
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
                if (StringUtils.isNotBlank(knowledgeSearchingSseUuid)) {
                    // 门控已放行且检索即将真实执行（下方执行循环），此时才发前端状态；
                    // 无条件发送会给被 NO_RAG/范围门控跳过的消息（如挂库角色的闲聊
                    // 提问）显示虚假的"正在检索知识库"。
                    // The gates have admitted retrieval and it is about to execute
                    // (loop below); emitting the state unconditionally showed a
                    // false "searching knowledge" indicator for turns the gates
                    // skipped (e.g. chit-chat against a KB-attached character).
                    SseManager.sendPartial(knowledgeSearchingSseUuid,
                            ZhiMeshConstant.SSEEventName.STATE_CHANGED,
                            ZhiMeshConstant.SSEEventData.STATE_KNOWLEDGE_SEARCHING);
                }
            } else {
                log.info("Knowledge-base retrieval skipped by enforced NO_RAG intent");
            }
        }

        // Execute channels concurrently on a dedicated outer executor: the memory
        // channels and the KB channel are independent composites, and running
        // them back-to-back serialized the memory channel's full latency (vector
        // search + rerank) ahead of the KB channel's. Channels must NOT share
        // ragRetrievalExecutor — each composite retrieve() blocks waiting for its
        // own route futures on that pool, so an outer task on the same pool could
        // occupy a worker while waiting for its queued children (starvation).
        // Failure containment matches the legacy sequential loop: a channel that
        // throws (or exceeds the outer budget) keeps a null response and the
        // remaining channels still deliver their content.
        // 通道并发执行（独立外层线程池）：记忆通道与 KB 通道是相互独立的组合检索器，
        // 顺序执行会把记忆通道的全部时延（向量检索+rerank）串在 KB 通道前面。通道
        // 任务不能复用 ragRetrievalExecutor——每个组合检索的 retrieve() 会阻塞等待
        // 自己提交到该池的路由任务，外层任务若占用同池 worker 等待排在自己后面的
        // 子任务会饿死。失败 containment 与原顺序循环一致：抛异常（或超外层预算）
        // 的通道保持空响应，其余通道照常产出。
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
            return retrieverWrappers;
        }
        // 外层预算 = 2×最慢路由超时 + rerank 超时 + 5s 余量（路由自身已有
        // per-route 超时与重试，外层只兜底防挂死，不干扰正常慢路由）
        // Outer budget = 2x slowest route timeout + rerank timeout + 5s slack
        // (routes already carry per-route timeouts and retries; the outer cap
        // only guards against a hung channel, not a legitimately slow one)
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
                // Unreachable in practice: the task body catches its own failures.
                log.error("Retrieve content error", executed.getCause());
            }
        }
        return retrieverWrappers;
    }

    /**
     * 解析最终检索查询：常规路径（用户原话）经 ContextualQueryRewriter 结合对话上下文改写；
     * modelAuthoredQuery=true（Agentic 工具路径，query 由循环中的模型带全上下文自拟）时
     * 跳过改写直接透传——改写器本身是一次 LLM 调用，对模型自拟 query 属于重复消费，
     * 且该调用游离于计费链路之外（评审 M-3）。
     * <p>
     * Resolve the final retrieval query: the regular path (raw user wording)
     * rewrites through ContextualQueryRewriter with conversation context; when
     * modelAuthoredQuery is true (the agentic tool path, where the loop's model
     * authored the query with full context) the rewrite is skipped and the query
     * passes through — the rewriter is itself an LLM call, redundant for a
     * model-authored query, and that call sits outside the billing chain
     * (review finding M-3).
     */
    static ContextualQueryRewriter.Result resolveRetrievalQuery(String queryText, List<KbInfoResp> filteredKb,
                                                                String memoryId, AbstractLLMService llmService,
                                                                boolean modelAuthoredQuery) {
        if (filteredKb.isEmpty()) {
            return new ContextualQueryRewriter.Result(queryText, queryText, false, false,
                    "no attached knowledge base");
        }
        if (modelAuthoredQuery) {
            return new ContextualQueryRewriter.Result(queryText, queryText, false, false,
                    "model-authored query");
        }
        return SpringUtil.getBean(ContextualQueryRewriter.class).resolve(queryText, memoryId, llmService);
    }

    public static ContextualQueryRewriter.Result resolveStandaloneOrContextualQuery(
            String queryText, String memoryId, AbstractLLMService llmService) {
        return SpringUtil.getBean(ContextualQueryRewriter.class).resolve(queryText, memoryId, llmService);
    }

    /**
     * Core-owned character memory retrieval (semantic + episodic channels),
     * separated from knowledge-base retrieval so core continues to manage
     * character memory while KB retrieval runs behind KnowledgeRetrievalPort.
     */
    public static List<RetrieverWrapper> retrieveMemory(Long characterId,
                                                        AbstractLLMService llmService,
                                                        EmbeddingModel embeddingModel,
                                                        String rawQuery,
                                                        String retrievalQuery) {
        MemoryRetrievalPolicy memoryPolicy = SpringUtil.getBean(MemoryRetrievalPolicy.class);
        if (shouldSkipAllExternalSources(rawQuery, memoryPolicy)) {
            return List.of();
        }
        MemoryRetrievalMode memoryMode = memoryPolicy.decide(rawQuery, null);
        if (memoryMode == MemoryRetrievalMode.NONE) {
            return List.of();
        }
        boolean hasSemantic = memoryMode.includesSemantic()
                && EmbeddingRagContext.get(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY) != null;
        boolean hasEpisodic = memoryMode.includesEpisodic()
                && EmbeddingRagContext.get(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC) != null;
        if (!hasSemantic && !hasEpisodic) {
            return List.of();
        }

        RetrievalQueryContext queryContext = RetrievalQueryContext.create(retrievalQuery, embeddingModel);
        TokenCountEstimator tokenEstimator = llmService.resolveTokenCountEstimator();
        ZhiMeshProperties properties = SpringUtil.getBean(ZhiMeshProperties.class);
        BgeReranker reranker = resolveReranker(List.of());
        int memoryCandidateResults = memoryMode.isAuto()
                ? Math.max(1, properties.getMemory().getAutoProbeCandidateResults())
                : Math.max(1, properties.getMemory().getExplicitCandidateResults());
        int memoryMaxResults = memoryMode.isAuto()
                ? Math.max(1, properties.getMemory().getAutoProbeMaxResults())
                : Math.max(1, properties.getMemory().getExplicitMaxResults());
        memoryMaxResults = Math.min(memoryMaxResults, memoryCandidateResults);
        double memoryMinScore = memoryMode.isAuto()
                ? clampScore(properties.getMemory().getAutoProbeMinScore())
                : clampScore(properties.getMemory().getRetrieveMinScore());

        List<RetrieverWrapper> memoryWrappers = new ArrayList<>();
        if (hasSemantic) {
            Filter semanticFilter = new And(
                    new IsEqualTo(CHARACTER_ID, characterId),
                    new IsNotEqualTo(MEMORY_TYPE, MemoryType.EPISODIC.getDesc()));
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

    /**
     * Renders fragments returned by {@link com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort}
     * without trailing section padding or "None" placeholder (matches {@link LabeledEvidenceFormatter#format}).
     */
    public static String formatRawKnowledgeFragments(boolean labelingEnabled, List<KnowledgeFragment> fragments) {
        if (fragments == null || fragments.isEmpty()) {
            return "";
        }
        StringBuilder rendered = new StringBuilder();
        if (!labelingEnabled) {
            for (int i = 0; i < fragments.size(); i++) {
                if (i > 0) {
                    rendered.append('\n');
                }
                rendered.append(StringUtils.defaultString(fragments.get(i).text()));
            }
        } else {
            for (int i = 0; i < fragments.size(); i++) {
                KnowledgeFragment fragment = fragments.get(i);
                if (i > 0) {
                    rendered.append("\n\n");
                }
                String label = KnowledgeFragment.CONTENT_TYPE_GRAPH_RELATION.equals(fragment.contentType())
                        ? (fragment.graphProvenanceAmbiguous() ? "【图谱关系·泛化】" : "【图谱关系·推断】")
                        : "【文档片段】";
                rendered.append('[').append(i + 1).append(']')
                        .append(label)
                        .append('\n')
                        .append(StringUtils.defaultString(fragment.text()));
            }
        }
        return rendered.toString();
    }

    /**
     * Renders fragments returned by {@link com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort}
     * with the exact same labeling and separator format as {@link #buildMemoryAndKnowledge(List)}.
     */
    public static String formatKnowledgeFragments(boolean labelingEnabled, List<KnowledgeFragment> fragments) {
        String raw = formatRawKnowledgeFragments(labelingEnabled, fragments);
        if (raw.isEmpty()) {
            return "None\n";
        }
        return raw + "\n\n";
    }

    /**
     * Only inputs that are provably unable to need retrieval may stop before the
     * fail-open KB and memory gates. Context-dependent, low-information turns
     * such as “这个呢” or “继续” must proceed so conversation-aware routing can
     * return UNCERTAIN instead of being mistaken for a trivial greeting.
     */
    public static boolean shouldSkipAllExternalSources(String queryText, MemoryRetrievalPolicy memoryPolicy) {
        return StringUtils.isBlank(queryText) || memoryPolicy.isTrivialTurn(queryText);
    }

    static Set<String> resolveKnowledgeBaseRetrievalScope(List<KbInfoResp> filteredKb,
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

    /** Resolves one request-scoped cross-encoder, preferring the knowledge-base setting. */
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

    /**
     * 将检索结果分离为记忆文本和知识文本
     * <p>
     * Separate retrieved content into memory text and knowledge text. Memory text
     * combines two channels: stable semantic knowledge and a timeline-flavored
     * "past events" section for episodic memories. Episodic items are formatted
     * with their content from the vector segment as-is (timestamps/importance/event_type
     * already live in the segment metadata and could be surfaced here later if needed).
     * <p>
     * 将检索结果分离为记忆文本和知识文本。记忆文本融合两个通道：稳定的语义知识 +
     * "过往事件"段（episodic）。
     * </p>
     */
    public static Pair<String, String> buildMemoryAndKnowledge(List<RetrieverWrapper> wrappers) {
        StringBuilder semanticMemory = new StringBuilder();
        StringBuilder episodicMemory = new StringBuilder();
        StringBuilder knowledge = new StringBuilder();
        wrappers.forEach(item -> {
            String retrieveType = item.getContentFrom();
            List<Content> response = item.getResponse();
            if (response == null) {
                return;
            }
            if (ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY.equals(retrieveType)) {
                for (Content content : response) {
                    semanticMemory.append("- ").append(content.textSegment().text()).append("\n");
                }
            } else if (ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC.equals(retrieveType)) {
                for (Content content : response) {
                    episodicMemory.append("- ").append(content.textSegment().text()).append("\n");
                }
            } else if (ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE.equals(retrieveType)) {
                if (!response.isEmpty()) {
                    knowledge.append(LabeledEvidenceFormatter.format(SpringUtil.getBean(
                                    ZhiMeshProperties.class).getRetrieval()
                                    .isEvidenceLabelingEnabled(), response))
                            .append('\n');
                }
            }
        });

        StringBuilder memory = new StringBuilder();
        if (semanticMemory.isEmpty() && episodicMemory.isEmpty()) {
            memory.append("None\n");
        } else {
            if (!semanticMemory.isEmpty()) {
                memory.append("[Stable knowledge about the user]\n").append(semanticMemory).append("\n");
            }
            if (!episodicMemory.isEmpty()) {
                memory.append("[Past events you recall]\n").append(episodicMemory).append("\n");
            }
        }
        if (knowledge.isEmpty()) {
            knowledge.append("None\n");
        } else {
            knowledge.append("\n");
        }
        return Pair.of(memory.toString(), knowledge.toString());
    }

    /**
     * 根据 Character 配置构建聊天请求参数
     * <p>
     * Build ChatModelRequest from Character configuration.
     * </p>
     *
     * @param character       角色 / Character
     * @param userPrompt      处理后的用户提示词 / Processed user prompt
     * @param user            用户 / User
     * @param llmService      LLM 服务 / LLM service
     * @param enableMcp       是否启用 MCP 工具 / Enable MCP tools
     * @param enableWebSearch 是否启用联网搜索 / Enable web search
     * @return 聊天请求参数 / Chat request params
     */
    public static ChatModelRequest buildChatRequestParams(Character character, String userPrompt,
                                                                  User user, AbstractLLMService llmService,
                                                                  boolean enableMcp, boolean enableWebSearch,
                                                                  List<String> imageUrls) {
        // 身份行适用标记缺省 false：注入要求调用方显式选择完整重载并表态
        // （design Assumption「身份行注入仅 agentic 生效路径」），本便捷重载不注入
        // The identity-line applicability flag defaults to false: injection
        // requires a caller to explicitly pick the full overload and opt in
        // (design Assumption: identity line on the agentic-effective path
        // only); this convenience overload never injects
        return buildChatRequestParams(character, character.getUuid(), userPrompt, user, llmService,
                enableMcp, enableWebSearch, imageUrls, false);
    }

    public static ChatModelRequest buildChatRequestParams(Character character, String memoryId,
                                                                  String userPrompt, User user,
                                                                  AbstractLLMService llmService,
                                                                  boolean enableMcp, boolean enableWebSearch,
                                                                  List<String> imageUrls,
                                                                  boolean callerIdentityApplicable) {
        ChatModelRequest.ChatModelRequestBuilder builder = ChatModelRequest.builder();

        //System message（注入当前日期与星期：模型自身感知不到“今天”，缺了这个
        //信息时“今天是星期几”这类问题会触发联网查时间的工具往返，实测多花 ~12s；
        //注入后模型可离线推答，日期类问题不再出工具调用）
        //System message with the current date and weekday injected: models have
        // no built-in sense of "today", so trivial date questions otherwise
        // trigger a web-fetch tool round trip (~12s measured).
        String dateContext = "当前日期：" + LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy年MM月dd日"))
                + " " + DayOfWeek.from(LocalDate.now()).getDisplayName(TextStyle.FULL, java.util.Locale.CHINESE);
        //身份行（M2 调用者身份，仅 agentic 生效路径——design.md Assumption 契约）：
        //生效条件 = 调用方显式传入的适用标记 callerIdentityApplicable（聊天侧
        //CharacterChatService 传 agenticEffective = default-agentic-enabled &&
        //角色 is_agentic；工作流 AgentNode 链路 LocalAgentService 恒传 false，该链路
        //零变更）&& 开关 zhimesh.agent.caller-identity-injection-enabled（默认 true）
        //&& 当前对话用户可解析，三者齐备才在 dateContext 之后追加身份行——供模型解析
        //"我/本人"的指代并以该身份办理业务（MCP 写操作"仅限本人"的硬约束在
        //ArgScopeDecorator，这里只解决"模型知道我是谁"）。用户取本方法既有 user 参数
        //（两处调用方均沿 ThreadContext.getCurrentUser() 既有口径填充，工作流线程池上
        //ThreadLocal 不可靠故不做二次回源）；任一条件不满足（非 agentic 回退、
        //AgentNode、开关关、用户 null/姓名空白）不追加任何字符，system message 与
        //注入前逐字节一致——default-agentic-enabled=false 时无论 identity 开关两态
        //全路径均回到改造前口径
        //Identity line (M2 caller identity, agentic-effective path only — the
        //design.md Assumption contract): it takes effect only when the
        //caller-supplied applicability flag callerIdentityApplicable (the chat
        //path in CharacterChatService passes agenticEffective =
        //default-agentic-enabled && the character's is_agentic; the workflow
        //AgentNode path in LocalAgentService always passes false — zero change
        // there) AND the zhimesh.agent.caller-identity-injection-enabled switch
        //(default true) AND a resolvable current chat user all hold; the line
        //is then appended after dateContext so the model can resolve
        //"I/myself" references and act for the user ("self-service only" for
        //MCP writes is enforced by ArgScopeDecorator; this line only gives the
        //model the "who am I" context). The user comes from this method's
        //existing user parameter (both callers populate it along the
        //ThreadContext.getCurrentUser() convention; no re-resolving here — a
        //ThreadLocal is unreliable on workflow pool threads); whenever any
        //condition fails (non-agentic rollback, AgentNode, switch off, null
        //user / blank name) nothing is appended and the system message stays
        //byte-for-byte identical to pre-injection — with
        //default-agentic-enabled=false, every path returns to the pre-change
        //system message regardless of the identity switch
        String systemTail = dateContext;
        if (callerIdentityApplicable && isCallerIdentityInjectionEnabled()
                && null != user && StringUtils.isNotBlank(user.getName())) {
            systemTail = dateContext + "\n" + callerIdentityLine(user.getName());
        }
        if (StringUtils.isNotBlank(character.getAiSystemMessage())) {
            builder.systemMessage(character.getAiSystemMessage() + "\n\n" + systemTail);
        } else {
            builder.systemMessage(systemTail);
        }

        //Memory (for context understanding) — 上下文恒启用（2026-09-24 产品决策：
        //understandContextEnable 开关已下线，列保留不读）；memoryId 为 null 的调用方
        //语义不变（无会话即无记忆接线）
        //Memory (for context understanding) — context is always on (2026-09-24
        //product decision: the understandContextEnable toggle is retired, the
        //column is kept but never read); callers passing a null memoryId keep
        //their semantics (no conversation = no memory wiring)
        builder.memoryId(memoryId);

        //User message
        builder.userMessage(userPrompt);

        //Image URLs (multimodal)
        if (imageUrls != null && !imageUrls.isEmpty()) {
            builder.imageUrls(imageUrls);
        }

        //MCP tools — 生效 id = character.mcp_ids（用户自选存储列）∪ 预设关系运行时解析出的
        //预设配套 MCP（不落存储列、不自动启用）。是否真正创建客户端仍由
        //UserMcpService.createMcpClients 的 adi_user_mcp.is_enable=true 闸门决定：
        //用户须在 MCP 页自行启用后预设工具才生效。
        //MCP tools — effective ids = character.mcp_ids (user-selected stored column)
        //unioned with preset-bound MCPs resolved from the preset relation at runtime
        //(never persisted, never auto-enabled). Client creation is still gated by
        //adi_user_mcp.is_enable=true inside UserMcpService.createMcpClients: preset
        //tools only take effect once the user enables them on the MCP page.
        // enableMcp 参数恒为 true（调用方口径），不能直接作为「工具活跃」依据：
        // 以解析出的生效 mcpIds 是否非空为准（供思考开关判定使用）
        // The enableMcp flag is always true at call sites, so it cannot stand
        // for "tools active": the resolved effective mcpIds decide (consumed by
        // the thinking-switch decision below).
        boolean mcpActive = false;
        if (enableMcp) {
            // 本项目自有 SpringUtil 在无 Spring 上下文（单测）时 getBean 返回 null：
            // 判空退化为「无生效 MCP」，与旧代码「mcpIds 为空即跳过分支」的测试短路语义一致。
            // The project's own SpringUtil returns null from getBean without a Spring
            // context (unit tests): null degrades to "no effective MCPs", matching
            // the legacy branch short-circuit the existing tests were written against.
            CharacterService characterService = SpringUtil.getBean(CharacterService.class);
            List<Long> mcpIds = null == characterService
                    ? Collections.emptyList()
                    : characterService.resolveEffectiveMcpIds(character);
            if (!mcpIds.isEmpty()) {
                mcpActive = true;
                UserMcpService userMcpService = SpringUtil.getBean(UserMcpService.class);
                List<McpClient> mcpClients = userMcpService.createMcpClients(character.getUserId(), mcpIds);
                builder.mcpClients(mcpClients);
            }
        }

        //Thinking — 思考开关跟随模型能力（推理模型=思考），不再读角色 is_enable_thinking；
        //DeepSeek 平台在工具/联网活跃时强制关闭思考（langchain4j #3461，工具优先）；
        //管理端可为「思考可关闭」的推理模型配置默认关思考（adi_ai_model.is_default_close_thinking）
        //Thinking — the switch follows model capability only (reasoner = think);
        //the character's is_enable_thinking column is no longer read. DeepSeek
        //force-disables thinking while tools/web search are active
        //(langchain4j #3461; tools take priority); the admin console may also
        //close thinking by default per closable reasoner model
        //(adi_ai_model.is_default_close_thinking).
        AiModel aiModel = llmService.getAiModel();
        boolean toolsOrWebSearchActive = mcpActive || enableWebSearch || Boolean.TRUE.equals(character.getIsAgentic());
        ModelPlatform platform = llmService.getPlatform();
        Boolean returnThinking = checkIfReturnThinking(aiModel,
                null == platform ? null : platform.getName(), toolsOrWebSearchActive);
        builder.returnThinking(returnThinking);

        //Web search — drop the flag if the resolved model does not support it,
        //so a stale config or capability change cannot cause a confusing LLM error.
        boolean effectiveWebSearch = enableWebSearch;
        if (effectiveWebSearch && !Boolean.TRUE.equals(aiModel.getIsSupportWebSearch())) {
            log.warn("Web search requested but model {}/{} does not support it; ignoring flag",
                    aiModel.getPlatform(), aiModel.getName());
            effectiveWebSearch = false;
        }
        builder.enableWebSearch(effectiveWebSearch);

        return builder.build();
    }

    /**
     * 判断是否返回思考流：模型能力 + 模型级配置判定（2026-09-24 产品决策，前端开关已下线，
     * 角色列 is_enable_thinking 不再读取）。推理模型默认开启思考；DeepSeek 平台在
     * 工具/联网活跃时强制关闭思考——因 langchain4j #3461（partialArguments cannot be null，
     * DeepSeek 思考流与工具调用不兼容），原前端 workaround 是「删工具保思考」，现反转为
     * 后端「保工具关思考」，工具优先且不再改用户数据；管理端可为「思考可关闭」的推理
     * 模型配置默认关思考（adi_ai_model.is_default_close_thinking，迁移 047，默认 false=
     * 行为逐字节现状）——三条件齐（reasoner && is_thinking_closable &&
     * is_default_close_thinking）才关思考，is_thinking_closable=false 的模型（如
     * nemotron）不会被误关；DeepSeek 强制关特例先于该判定，语义不受影响。非推理模型
     * 返回 null（不显式表态，走请求默认）。
     * <p>
     * Decide whether to return the thinking stream: a model-capability plus
     * model-level-config decision (2026-09-24 product decision; the frontend
     * toggle is gone and the character's is_enable_thinking column is no
     * longer read). Reasoner models think by default; on the DeepSeek platform
     * with tools or web search active, thinking is force-disabled — langchain4j
     * #3461 (partialArguments cannot be null) makes the DeepSeek thinking
     * stream incompatible with tool calls. The old frontend workaround dropped
     * tools to keep thinking; the backend now inverts it to keeping tools and
     * disabling thinking, never mutating user data. Additionally the admin
     * console may close thinking by default per closable reasoner model
     * (adi_ai_model.is_default_close_thinking, migration 047; default false
     * keeps behavior byte-identical) — thinking is closed only when all three
     * conditions hold (reasoner && is_thinking_closable &&
     * is_default_close_thinking), so models with is_thinking_closable=false
     * (e.g. nemotron) are never mis-closed; the DeepSeek force-off special
     * case is evaluated before this rule and keeps its semantics untouched.
     * Non-reasoner models return null (no explicit opinion; the request
     * default applies).
     *
     * @param aiModel                模型 / AI model
     * @param platformName           模型平台名（ZhiMeshConstant.ModelPlatform 口径）/ Platform name (per ZhiMeshConstant.ModelPlatform)
     * @param toolsOrWebSearchActive 工具或联网是否活跃 / Whether tools or web search are active
     * @return null=非推理模型不表态；true=返回思考流；false=关闭思考流
     *         null = non-reasoner, no opinion; true = return thinking; false = suppress thinking
     */
    public static Boolean checkIfReturnThinking(AiModel aiModel, String platformName, boolean toolsOrWebSearchActive) {
        if (!Boolean.TRUE.equals(aiModel.getIsReasoner())) {
            return null;
        }
        if (ZhiMeshConstant.ModelPlatform.DEEPSEEK.equals(platformName) && toolsOrWebSearchActive) {
            return false;
        }
        if (Boolean.TRUE.equals(aiModel.getIsThinkingClosable())
                && Boolean.TRUE.equals(aiModel.getIsDefaultCloseThinking())) {
            return false;
        }
        return true;
    }

    /**
     * 身份行文案（逐字约定，eval 剧本与前端断言锚点，改动需同步 design.md）：
     * 「当前对话用户：{name}。以该身份理解"我/本人"的指代；为其办理业务时以其姓名
     * 填写员工姓名类参数。」
     * <p>
     * The identity-line wording (a verbatim contract and the anchor for eval
     * scenarios and frontend assertions; changes must sync design.md):
     * "Current chat user: {name}. Interpret 'I/myself' references as this
     * identity; when handling business for them, fill employee-name-like
     * arguments with this name."
     */
    private static String callerIdentityLine(String name) {
        return "当前对话用户：" + name + "。以该身份理解\"我/本人\"的指代；为其办理业务时以其姓名填写员工姓名类参数。";
    }

    /**
     * 读取身份注入开关（zhimesh.agent.caller-identity-injection-enabled，默认 true）：
     * 容器或配置不可用时回退默认值，沿 ToolRoundExecutor.resolveAgentSettings 的
     * 「解析失败用默认」口径——配置读取异常绝不阻断聊天装配
     * <p>
     * Read the identity-injection switch
     * (zhimesh.agent.caller-identity-injection-enabled, default true): an
     * unavailable container or properties bean falls back to the declared
     * default, following ToolRoundExecutor.resolveAgentSettings's
     * defaults-on-resolution-failure convention — a config-read failure never
     * blocks chat assembly.
     */
    private static boolean isCallerIdentityInjectionEnabled() {
        try {
            ZhiMeshProperties properties = SpringUtil.getBean(ZhiMeshProperties.class);
            return null == properties || null == properties.getAgent()
                    || properties.getAgent().isCallerIdentityInjectionEnabled();
        } catch (Exception e) {
            log.debug("ZhiMeshProperties unavailable, using the default caller-identity injection setting", e);
            return true;
        }
    }
}
