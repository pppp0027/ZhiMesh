package com.pppp.zhimesh.common.chat.service;

import com.pppp.zhimesh.common.chat.dto.KbQaDto;
import com.pppp.zhimesh.common.chat.entity.KnowledgeBaseQa;
import com.pppp.zhimesh.common.chat.helper.CharacterChatHelper;
import com.pppp.zhimesh.common.chat.helper.ContextualQueryRewriter;
import com.pppp.zhimesh.common.chat.helper.PromptUtil;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryWindow;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.vo.UpdateQaParam;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.LLMCallRecord;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.helper.InputAdaptor;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.platform.languagemodel.TokenEstimatorThreadLocal;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.common.platform.service.LLMCallRecordService;
import com.pppp.zhimesh.platform.service.SysConfigService;
import com.pppp.zhimesh.common.platform.service.UserDayCostService;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.platform.util.QueryContextRules;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller;
import com.pppp.zhimesh.contract.knowledge.dto.evaluation.RagEvaluationAskReq;
import com.pppp.zhimesh.contract.knowledge.dto.evaluation.RagEvaluationAskResp;
import com.pppp.zhimesh.contract.knowledge.dto.evaluation.RetrievalMode;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Access;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog.Detail;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.contract.knowledge.retrieval.RetrievalRoute;
import com.pppp.zhimesh.kernel.constant.RedisKeyConstant;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.LLMCallRecordSourceType;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.LocalDateTimeUtil;
import com.pppp.zhimesh.kernel.util.NumberUtil;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.text.MessageFormat;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_QA_PROCESS_LOCK;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SSE_TIMEOUT;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SysConfigKey.QUOTA_BY_QA_ASK_DAILY;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_DATA_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_ENABLE_MODEL_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_QA_ASK_LIMIT;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_USER_NOT_AUTH;
import static com.pppp.zhimesh.kernel.util.LocalDateTimeUtil.PATTERN_YYYY_MM_DD;

/**
 * Core-owned knowledge-base Q&A and offline RAG evaluation orchestration.
 * Interacts with the knowledge domain strictly via {@link KnowledgeRetrievalPort}.
 */
@Slf4j
@Service
public class KnowledgeBaseQaAskService {

    private static final String NO_KNOWLEDGE_EVIDENCE_ANSWER = "根据当前知识库无法确定。";
    private static final DefaultRedisScript<Long> RELEASE_QA_PROCESS_LOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    @Lazy
    @Resource
    private KnowledgeBaseQaAskService self;

    @Lazy
    @Resource
    private KnowledgeRetrievalPort knowledgeRetrievalPort;

    @Resource
    private AsyncTaskExecutor chatExecutor;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private KnowledgeBaseQaService knowledgeBaseQaRecordService;

    @Resource
    private SseManager sseManager;

    @Resource
    private UserDayCostService userDayCostService;

    @Resource
    private AiModelService aiModelService;

    @Resource
    private LLMCallRecordService llmCallRecordService;

    @Resource
    private ZhiMeshProperties adiProperties;

    @Resource
    private ShortTermMemoryService shortTermMemoryService;

    @Resource
    private ShortTermMemoryTurnCoordinator shortTermMemoryTurnCoordinator;

    @Resource
    private ContextualQueryRewriter contextualQueryRewriter;

    public SseEmitter sseAsk(String qaRecordUuid) {
        checkRequestTimesOrThrow();
        User user = ThreadContext.getCurrentUser();
        KnowledgeBaseQa record = knowledgeBaseQaRecordService.getOwnedOrThrow(qaRecordUuid, user.getId());
        Access access = ThreadContext.isExtApiRequest() ? Access.EXTERNAL_OWNER : Access.WORKSPACE;
        KnowledgeBase kb = knowledgeRetrievalPort.catalog().detail(new Detail(record.getKbUuid(), access));
        String sseUuid = UuidUtil.createShort();
        SseEmitter sseEmitter = new SseEmitter(SSE_TIMEOUT);
        if (!sseManager.checkOrComplete(user, sseUuid, sseEmitter)) {
            return sseEmitter;
        }
        sseManager.startSse(user, sseUuid, sseEmitter, null);
        String processLockKey = MessageFormat.format(KB_QA_PROCESS_LOCK, qaRecordUuid);
        boolean acquired = Boolean.TRUE.equals(stringRedisTemplate.opsForValue()
                .setIfAbsent(processLockKey, sseUuid, Duration.ofMinutes(10)));
        if (!acquired) {
            log.warn("Duplicate knowledge-base QA process ignored, qaRecordUuid:{}, userId:{}",
                    qaRecordUuid, user.getId());
            sseManager.sendErrorAndComplete(user.getId(), sseUuid,
                    "该问题正在处理中，请等待当前回答完成");
            return sseEmitter;
        }
        sseEmitter.onCompletion(() -> releaseKnowledgeBaseQaProcessLock(qaRecordUuid, sseUuid));
        try {
            self.retrieveAndPushToLLM(user, sseUuid, qaRecordUuid, kb);
        } catch (TaskRejectedException exception) {
            releaseKnowledgeBaseQaProcessLock(qaRecordUuid, sseUuid);
            log.warn("Knowledge-base chat task rejected, userId:{}, sseUuid:{}", user.getId(), sseUuid);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, SpringUtil.getMessage("A_SYSTEM_BUSY"));
        }
        return sseEmitter;
    }

    /**
     * Blocking knowledge base Q&A: retrieve from knowledge base, then call LLM synchronously.
     */
    public Map<String, Object> blockingAsk(User user, KnowledgeBase knowledgeBase, KbQaDto qaDto) {
        checkRequestTimesOrThrow();
        KnowledgeBaseQa qaRecord = knowledgeBaseQaRecordService.getOwnedOrThrow(qaDto.getUuid(), user.getId());
        if (!Objects.equals(qaRecord.getKbUuid(), knowledgeBase.getUuid())) {
            throw new BaseException(A_DATA_NOT_FOUND);
        }
        AiModel aiModel = qaRecord.getAiModelId() > 0
                ? aiModelService.getByIdOrThrow(qaRecord.getAiModelId())
                : LLMContext.getAiModel(null, null);
        AbstractLLMService llmService = aiModel != null
                ? LLMContext.getServiceOrDefault(null, aiModel.getName())
                : LLMContext.getServiceOrDefault(null, null);
        String memoryId = knowledgeBase.getUuid() + "_" + user.getUuid();

        int maxInputTokens = aiModel == null ? 8192 : aiModel.getContextWindow();
        int maxResults = knowledgeBase.getRetrieveMaxResults();
        if (maxResults < 1) {
            maxResults = InputAdaptor.getRetrieveMaxResults(qaRecord.getQuestion(), maxInputTokens);
        }

        String knowledgeContext = "";
        if (maxResults == 0) {
            if (Boolean.TRUE.equals(knowledgeBase.getIsStrict())) {
                throw new BaseException(A_PARAMS_ERROR);
            }
        }
        if (maxResults > 0) {
            boolean definiteNoRag = QueryContextRules.isDefiniteNoRag(qaRecord.getQuestion());
            if (definiteNoRag && Boolean.TRUE.equals(knowledgeBase.getIsStrict())) {
                return completeBlockingWithoutKnowledgeEvidence(qaRecord);
            }
            if (!definiteNoRag) {
                String retrievalQuery = contextualQueryRewriter
                        .resolve(qaRecord.getQuestion(), memoryId, llmService)
                        .retrievalQuery();
                KnowledgeRetrievalResult retrievalResult = retrieveDedicatedKnowledgeForQa(
                        user, knowledgeBase, qaRecord.getQuestion(), retrievalQuery,
                        maxResults, maxInputTokens, aiModel);
                if (retrievalResult == null) {
                    log.error("KnowledgeBase blockingAsk received null result from KnowledgeRetrievalPort");
                    throw new IllegalStateException("Knowledge retrieval returned null result");
                }
                if (retrievalResult.status() == KnowledgeRetrievalStatus.UNAUTHORIZED) {
                    log.warn("KnowledgeBase blockingAsk denied: caller has no read access");
                    throw new BaseException(A_DATA_NOT_FOUND);
                }
                if (retrievalResult.status() == KnowledgeRetrievalStatus.FAILED) {
                    log.error("KnowledgeBase blockingAsk retrieval failed, code:{}, reason:{}",
                            retrievalResult.failureCode(), retrievalResult.failureMessage());
                    throw new IllegalStateException("Knowledge retrieval failed [" + retrievalResult.failureCode() + "]: "
                            + StringUtils.defaultString(retrievalResult.failureMessage()));
                }
                if (retrievalResult.status() == KnowledgeRetrievalStatus.NO_HIT
                        && Boolean.TRUE.equals(knowledgeBase.getIsStrict())) {
                    return completeBlockingWithoutKnowledgeEvidence(qaRecord);
                }
                boolean evidenceLabeling = adiProperties.getRetrieval().isEvidenceLabelingEnabled();
                knowledgeContext = CharacterChatHelper.formatRawKnowledgeFragments(
                        evidenceLabeling, retrievalResult.fragments());
            }
        }

        String prompt = PromptUtil.createPrompt(qaRecord.getQuestion(), "", knowledgeContext, "");

        String uuid = UuidUtil.createShort();
        ChatModelBuilderProperties modelProperties = ChatModelBuilderProperties.builder()
                .temperature(knowledgeBase.getQueryLlmTemperature())
                .build();
        ChatModelRequest chatRequestParams = ChatModelRequest.builder()
                .memoryId(memoryId)
                .systemMessage(knowledgeBase.getQuerySystemMessage())
                .userMessage(prompt)
                .shortTermMemoryUserMessage(qaRecord.getQuestion())
                .build();
        SseAskParam sseAskParam = SseAskParam.builder()
                .user(user)
                .uuid(uuid)
                .modelProperties(modelProperties)
                .httpRequestParams(chatRequestParams)
                .build();

        long llmStartTime = System.currentTimeMillis();
        ChatResponse chatResponse;
        try (ShortTermMemoryTurnCoordinator.TurnLease turnLease =
                     shortTermMemoryTurnCoordinator.acquire(memoryId, null)) {
            chatResponse = llmService.chat(sseAskParam);
            turnLease.requireValid();
            appendKnowledgeBaseAiMessage(memoryId, chatRequestParams, llmService,
                    chatResponse.aiMessage());
        }
        int llmDuration = NumberUtil.saturatedCastToInt(System.currentTimeMillis() - llmStartTime);

        KnowledgeBaseQa updateRecord = new KnowledgeBaseQa();
        updateRecord.setId(qaRecord.getId());
        updateRecord.setPrompt(prompt);
        updateRecord.setAnswer(chatResponse.aiMessage().text());
        knowledgeBaseQaRecordService.updateById(updateRecord);

        if (chatResponse.metadata() != null && chatResponse.metadata().tokenUsage() != null) {
            int allToken = chatResponse.metadata().tokenUsage().totalTokenCount().intValue();
            if (allToken > 0) {
                userDayCostService.appendCostToUser(user, allToken, false);
            }
            LLMCallRecord callRecord = new LLMCallRecord();
            callRecord.setUuid(modelProperties.getCallId());
            callRecord.setSourceType(LLMCallRecordSourceType.KNOWLEDGE_BASE_QA.getValue());
            callRecord.setSourceId(qaRecord.getId());
            callRecord.setUserId(user.getId());
            callRecord.setAiModelId(aiModel != null && aiModel.getId() != null ? aiModel.getId() : 0L);
            callRecord.setModelPlatform(aiModel.getPlatform());
            callRecord.setModelName(aiModel.getName());
            callRecord.setReasoningEffort("");
            callRecord.setInputTokens(chatResponse.metadata().tokenUsage().inputTokenCount());
            callRecord.setOutputTokens(chatResponse.metadata().tokenUsage().outputTokenCount());
            callRecord.setReasoningTokens(LLMTokenUtil.extractReasoningTokens(chatResponse.metadata().tokenUsage()));
            callRecord.setDuration(llmDuration);
            llmCallRecordService.saveRecord(callRecord);
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message_id", uuid);
        data.put("answer", chatResponse.aiMessage().text());
        if (chatResponse.metadata() != null && chatResponse.metadata().tokenUsage() != null) {
            Map<String, Object> usage = new LinkedHashMap<>();
            usage.put("prompt_tokens", chatResponse.metadata().tokenUsage().inputTokenCount());
            usage.put("completion_tokens", chatResponse.metadata().tokenUsage().outputTokenCount());
            usage.put("total_tokens", chatResponse.metadata().tokenUsage().totalTokenCount());
            data.put("usage", usage);
        }
        return data;
    }

    /**
     * Runs one isolated RAG question for offline evaluation. This method deliberately does not
     * create a QA record or attach chat memory, and it never receives reference answers.
     */
    public RagEvaluationAskResp evaluateAsk(User user, String kbUuid, RagEvaluationAskReq request) {
        if (user == null || !Boolean.TRUE.equals(user.getIsAdmin())) {
            log.warn("Admin retrieval evaluation denied: non-admin caller");
            throw new BaseException(A_USER_NOT_AUTH);
        }
        KnowledgeBase knowledgeBase = knowledgeRetrievalPort.catalog().detail(new Detail(kbUuid, Access.ADMIN));
        AiModel answerModel = aiModelService.getByIdOrThrow(request.answerModelId());
        AbstractLLMService answerService = null;
        if (!request.effectiveRetrievalOnly()) {
            answerService = LLMContext.getServiceById(answerModel.getId(), false);
            if (answerService == null) {
                throw new BaseException(A_ENABLE_MODEL_NOT_FOUND);
            }
        }

        int maxInputTokens = answerModel.getContextWindow();
        int maxResults = Optional.ofNullable(knowledgeBase.getRetrieveMaxResults()).orElse(0);
        if (maxResults < 1) {
            maxResults = InputAdaptor.getRetrieveMaxResults(request.question(), maxInputTokens);
        }
        if (maxResults < 1) {
            throw new BaseException(A_PARAMS_ERROR);
        }

        TokenEstimatorThreadLocal.setTokenEstimator(knowledgeBase.getIngestTokenEstimator());
        long totalStartedAt = System.currentTimeMillis();
        long generationMs = 0L;
        ChatResponse chatResponse = null;
        String answer;
        try {
            if (request.retrievalMode() != null && request.retrievalRoutes() != null
                    && !request.retrievalRoutes().isEmpty()) {
                throw new IllegalArgumentException(
                        "Specify either retrievalMode or retrievalRoutes, not both");
            }
            boolean intentRouting = request.effectiveIntentRouting();
            if (intentRouting && (request.retrievalMode() != null
                    || (request.retrievalRoutes() != null && !request.retrievalRoutes().isEmpty()))) {
                throw new IllegalArgumentException(
                        "intentRouting cannot be combined with retrievalMode or retrievalRoutes");
            }
            Set<KnowledgeRetrievalRoute> requestedRoutes = intentRouting
                    ? Set.of()
                    : toPublicRoutes(request.effectiveRetrievalRoutes());
            if (!intentRouting && requestedRoutes.isEmpty()) {
                throw new IllegalArgumentException("At least one retrieval route is required");
            }

            KnowledgeEvaluationResult evalResult = knowledgeRetrievalPort.evaluate(
                    KnowledgeEvaluationRequest.builder()
                            .principal(KnowledgePrincipal.from(user))
                            .kbUuid(kbUuid)
                            .question(request.question())
                            .routes(requestedRoutes)
                            .intentRouting(intentRouting)
                            .useReranker(request.useReranker())
                            .maxResults(maxResults)
                            .maxInputTokens(maxInputTokens)
                            .includeQueryEmbedding(request.effectiveIncludeQueryEmbedding())
                            .traceId(TraceContext.current())
                            .build());
            if (evalResult == null) {
                throw new IllegalStateException("Knowledge evaluation returned null result");
            }
            if (evalResult.status() == KnowledgeRetrievalStatus.UNAUTHORIZED) {
                log.warn("Admin retrieval evaluation denied by KnowledgeRetrievalPort");
                throw new BaseException(A_USER_NOT_AUTH);
            }
            if (evalResult.status() == KnowledgeRetrievalStatus.FAILED) {
                log.error("Admin retrieval evaluation failed, code:{}, reason:{}",
                        evalResult.failureCode(), evalResult.failureMessage());
                throw new IllegalStateException("Knowledge evaluation failed [" + evalResult.failureCode() + "]: "
                        + StringUtils.defaultString(evalResult.failureMessage()));
            }

            List<KnowledgeFragment> selectedFragments = evalResult.selectedFragments();
            Set<RetrievalRoute> effectiveInternalRoutes = toInternalRoutes(evalResult.effectiveRoutes());
            if (request.effectiveRetrievalOnly()) {
                answer = null;
            } else if (effectiveInternalRoutes.isEmpty()
                    && Boolean.TRUE.equals(knowledgeBase.getIsStrict())) {
                answer = NO_KNOWLEDGE_EVIDENCE_ANSWER;
            } else if (evalResult.noEvidence()) {
                answer = "根据当前知识库无法确定。";
            } else {
                String knowledgeContext = selectedFragments.stream()
                        .map(KnowledgeFragment::text)
                        .collect(java.util.stream.Collectors.joining("\n"));
                String prompt = PromptUtil.createPrompt(request.question(), "", knowledgeContext, "");
                SseAskParam askParam = SseAskParam.builder()
                        .user(user)
                        .uuid(UuidUtil.createShort())
                        .modelProperties(ChatModelBuilderProperties.builder()
                                .temperature(request.effectiveTemperature())
                                .build())
                        .httpRequestParams(ChatModelRequest.builder()
                                .systemMessage(knowledgeBase.getQuerySystemMessage())
                                .userMessage(prompt)
                                .build())
                        .build();
                long generationStartedAt = System.currentTimeMillis();
                chatResponse = answerService.chat(askParam);
                generationMs = System.currentTimeMillis() - generationStartedAt;
                answer = chatResponse.aiMessage().text();
            }

            Map<String, Integer> usage = tokenUsage(chatResponse);
            if (usage.get("totalTokens") > 0) {
                userDayCostService.appendCostToUser(user, usage.get("totalTokens"), Boolean.TRUE.equals(answerModel.getIsFree()));
            }
            Map<String, Long> timing = new LinkedHashMap<>();
            timing.put("retrieval", evalResult.retrievalMs());
            timing.put("generation", generationMs);
            timing.put("total", System.currentTimeMillis() - totalStartedAt);

            return RagEvaluationAskResp.builder()
                    .questionId(request.questionId())
                    .kbUuid(kbUuid)
                    .answerModelId(answerModel.getId())
                    .answerModel(answerModel.getName())
                    .answer(answer)
                    .contexts(selectedFragments.stream().map(KnowledgeFragment::text).toList())
                    .retrievedDocumentIds(evalResult.retrievedDocumentIds())
                    .retrievedDocumentNames(evalResult.retrievedDocumentNames())
                    .retrievedSegmentIds(evalResult.retrievedSegmentIds())
                    .candidates(evalResult.candidates())
                    .routes(evalResult.routes())
                    .rerank(evalResult.rerank())
                    .graphTrace(evalResult.graphTrace())
                    .timingMs(timing)
                    .usage(usage)
                    .configSnapshot(evaluationConfig(knowledgeBase, answerModel, request.effectiveTemperature(),
                            maxResults, request.retrievalMode(), effectiveInternalRoutes, evalResult.rerankerUsed(),
                            request.effectiveRetrievalOnly(),
                            request.effectiveIncludeQueryEmbedding(), intentRouting))
                    .intent(evalResult.intent())
                    .queryEmbedding(evalResult.queryEmbedding())
                    .build();
        } finally {
            TokenEstimatorThreadLocal.clearTokenEstimator();
        }
    }

    @Async("chatExecutor")
    public void retrieveAndPushToLLM(User user, String sseUuid, String qaRecordUuid, KnowledgeBase knowledgeBase) {
        log.info("retrieveAndPushToLLM,qaRecordUuid:{},userId:{}", qaRecordUuid, user.getId());
        KnowledgeBaseQa qaRecord = knowledgeBaseQaRecordService.getOwnedOrThrow(qaRecordUuid, user.getId());
        AiModel aiModel = aiModelService.getByIdOrThrow(qaRecord.getAiModelId());
        AbstractLLMService answerLlmService = LLMContext.getServiceById(aiModel.getId(), true);

        TokenEstimatorThreadLocal.setTokenEstimator(knowledgeBase.getIngestTokenEstimator());
        boolean processLockReleaseDeferred = false;

        try {
            int maxInputTokens = aiModel.getContextWindow();
            int maxResults = knowledgeBase.getRetrieveMaxResults();
            if (maxResults < 1) {
                maxResults = InputAdaptor.getRetrieveMaxResults(qaRecord.getQuestion(), maxInputTokens);
            }

            String memoryId = qaRecord.getKbUuid() + "_" + user.getUuid();
            SseAskParam sseAskParam = new SseAskParam();
            sseAskParam.setUuid(qaRecord.getUuid());
            sseAskParam.setHttpRequestParams(
                    ChatModelRequest.builder()
                            .memoryId(memoryId)
                            .systemMessage(knowledgeBase.getQuerySystemMessage())
                            .userMessage(qaRecord.getQuestion())
                            .build()
            );
            sseAskParam.setModelProperties(
                    ChatModelBuilderProperties.builder()
                            .temperature(knowledgeBase.getQueryLlmTemperature())
                            .build()
            );
            sseAskParam.setSseUuid(sseUuid);
            sseAskParam.setModelPlatform(answerLlmService.getPlatform().getName());
            sseAskParam.setModelName(answerLlmService.getAiModel().getName());
            sseAskParam.setUser(user);
            if (maxResults == 0) {
                log.info("User question too long, no need to retrieve docs; strict mode returns error, relaxed mode continues to LLM");
                if (Boolean.TRUE.equals(knowledgeBase.getIsStrict())) {
                    sseManager.sendErrorAndComplete(user.getId(), sseUuid, "Question too long, max " + maxInputTokens + " tokens");
                } else {
                    processLockReleaseDeferred = true;
                    streamWithoutRetrieval(answerLlmService, sseAskParam, qaRecord, aiModel, user, qaRecordUuid);
                }
            } else if (QueryContextRules.isDefiniteNoRag(qaRecord.getQuestion())) {
                log.info("Dedicated knowledge-base retrieval skipped before query embedding by definite NO_RAG rule");
                if (Boolean.TRUE.equals(knowledgeBase.getIsStrict())) {
                    completeStreamingWithoutKnowledgeEvidence(user, sseAskParam, qaRecord, 0);
                } else {
                    processLockReleaseDeferred = true;
                    streamWithoutRetrieval(answerLlmService, sseAskParam, qaRecord, aiModel, user, qaRecordUuid);
                }
            } else {
                log.info("Performing RAG request via KnowledgeRetrievalPort, maxResults:{}", maxResults);
                long retrievalStartedAt = System.currentTimeMillis();
                String retrievalQuery = contextualQueryRewriter
                        .resolve(qaRecord.getQuestion(), memoryId, answerLlmService)
                        .retrievalQuery();
                sseAskParam.getHttpRequestParams().setRetrievalQuery(retrievalQuery);

                KnowledgeRetrievalResult retrievalResult = retrieveDedicatedKnowledgeForQa(
                        user, knowledgeBase, qaRecord.getQuestion(), retrievalQuery,
                        maxResults, maxInputTokens, aiModel);
                int retrievalDurationMs = NumberUtil.saturatedCastToInt(System.currentTimeMillis() - retrievalStartedAt);

                if (retrievalResult == null) {
                    log.error("KnowledgeBase sseAsk received null result from KnowledgeRetrievalPort");
                    sseManager.sendErrorAndComplete(user.getId(), sseUuid, "Knowledge retrieval returned null result");
                } else if (retrievalResult.status() == KnowledgeRetrievalStatus.UNAUTHORIZED) {
                    log.warn("KnowledgeBase sseAsk denied: caller has no read access");
                    sseManager.sendErrorAndComplete(user.getId(), sseUuid, SpringUtil.getMessage(A_DATA_NOT_FOUND.getInfo()));
                } else if (retrievalResult.status() == KnowledgeRetrievalStatus.FAILED) {
                    log.error("KnowledgeBase sseAsk retrieval failed, code:{}, reason:{}",
                            retrievalResult.failureCode(), retrievalResult.failureMessage());
                    sseManager.sendErrorAndComplete(user.getId(), sseUuid,
                            StringUtils.defaultIfBlank(retrievalResult.failureMessage(), "Knowledge retrieval failed"));
                } else if (retrievalResult.status() == KnowledgeRetrievalStatus.NO_HIT) {
                    if (Boolean.TRUE.equals(knowledgeBase.getIsStrict())) {
                        completeStreamingWithoutKnowledgeEvidence(user, sseAskParam, qaRecord, retrievalDurationMs);
                    } else {
                        processLockReleaseDeferred = true;
                        streamWithRetrievedReferences(answerLlmService, sseAskParam, qaRecord, aiModel,
                                user, qaRecordUuid, null);
                    }
                } else {
                    boolean evidenceLabeling = adiProperties.getRetrieval().isEvidenceLabelingEnabled();
                    String knowledgeContext = CharacterChatHelper.formatRawKnowledgeFragments(
                            evidenceLabeling, retrievalResult.fragments());
                    String enhancedPrompt = PromptUtil.createPrompt(
                            qaRecord.getQuestion(), "", knowledgeContext, "");
                    sseAskParam.getHttpRequestParams().setUserMessage(enhancedPrompt);
                    sseAskParam.getHttpRequestParams().setShortTermMemoryUserMessage(qaRecord.getQuestion());
                    processLockReleaseDeferred = true;
                    streamWithRetrievedReferences(answerLlmService, sseAskParam, qaRecord, aiModel,
                            user, qaRecordUuid, retrievalResult.references());
                }
            }
        } finally {
            TokenEstimatorThreadLocal.clearTokenEstimator();
            if (!processLockReleaseDeferred) {
                releaseKnowledgeBaseQaProcessLock(qaRecordUuid, sseUuid);
            }
        }
    }

    private void checkRequestTimesOrThrow() {
        String key = MessageFormat.format(RedisKeyConstant.AQ_ASK_TIMES, ThreadContext.getCurrentUserId(), LocalDateTimeUtil.format(LocalDateTime.now(), PATTERN_YYYY_MM_DD));
        String askTimes = stringRedisTemplate.opsForValue().get(key);
        String askQuota = SysConfigService.getByKey(QUOTA_BY_QA_ASK_DAILY);
        if (null != askQuota && null != askTimes && Integer.parseInt(askTimes) >= Integer.parseInt(askQuota)) {
            throw new BaseException(A_QA_ASK_LIMIT);
        }
        stringRedisTemplate.opsForValue().increment(key);
        stringRedisTemplate.expire(key, Duration.ofDays(1));
    }

    private Map<String, Object> completeBlockingWithoutKnowledgeEvidence(KnowledgeBaseQa qaRecord) {
        persistNoKnowledgeEvidenceAnswer(qaRecord);
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", 0);
        usage.put("completion_tokens", 0);
        usage.put("total_tokens", 0);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message_id", qaRecord.getUuid());
        data.put("answer", NO_KNOWLEDGE_EVIDENCE_ANSWER);
        data.put("usage", usage);
        return data;
    }

    private void completeStreamingWithoutKnowledgeEvidence(User user,
                                                           SseAskParam sseAskParam,
                                                           KnowledgeBaseQa qaRecord,
                                                           int duration) {
        persistNoKnowledgeEvidenceAnswer(qaRecord);
        SseManager.parseAndSendPartialMsg(sseAskParam.getSseUuid(), NO_KNOWLEDGE_EVIDENCE_ANSWER);
        PromptMeta promptMeta = PromptMeta.builder()
                .uuid(qaRecord.getUuid())
                .inputTokens(0)
                .build();
        AnswerMeta answerMeta = AnswerMeta.builder()
                .uuid(qaRecord.getUuid())
                .inputTokens(0)
                .outputTokens(0)
                .duration(Math.max(0, duration))
                .build();
        sseManager.sendComplete(user.getId(), sseAskParam.getSseUuid(),
                promptMeta, answerMeta);
    }

    private void persistNoKnowledgeEvidenceAnswer(KnowledgeBaseQa qaRecord) {
        KnowledgeBaseQa updateRecord = new KnowledgeBaseQa();
        updateRecord.setId(qaRecord.getId());
        updateRecord.setPrompt(qaRecord.getQuestion());
        updateRecord.setAnswer(NO_KNOWLEDGE_EVIDENCE_ANSWER);
        knowledgeBaseQaRecordService.updateById(updateRecord);
    }

    private KnowledgeRetrievalResult retrieveDedicatedKnowledgeForQa(User user,
                                                                     KnowledgeBase knowledgeBase,
                                                                     String rawQuestion,
                                                                     String retrievalQuery,
                                                                     int maxResults,
                                                                     int maxInputTokens,
                                                                     AiModel aiModel) {
        return KnowledgeRetrievalPort.call(knowledgeRetrievalPort, KnowledgeRetrievalCaller.QA, KnowledgeRetrievalRequest.builder()
                .principal(KnowledgePrincipal.from(user))
                .candidateKbUuids(Set.of(knowledgeBase.getUuid()))
                .allowedSystemKbIds(Set.of())
                .rawQuery(rawQuestion)
                .query(retrievalQuery)
                .strategy(KnowledgeRetrievalStrategy.builder()
                        .routes(Set.of())
                        .maxResults(maxResults)
                        .minScore(knowledgeBase.getRetrieveMinScore() == null
                                ? ZhiMeshConstant.RAG_RETRIEVE_MIN_SCORE_DEFAULT
                                : knowledgeBase.getRetrieveMinScore())
                        .rerankTopN(knowledgeBase.getRerankTopN() == null ? 5 : knowledgeBase.getRerankTopN())
                        .rerankEnabled(knowledgeBase.getRerankModelId() != null && knowledgeBase.getRerankModelId() > 0)
                        .rerankSingleCandidate(false)
                        .relevanceGateEnabled(false)
                        .strict(Boolean.TRUE.equals(knowledgeBase.getIsStrict()))
                        .scopePreflightEnabled(true)
                        .dedicatedSingleKbScope(true)
                        .intentRoutingEnabled(true)
                        .maxInputTokens(maxInputTokens)
                        .modelPlatform(aiModel == null ? null : aiModel.getPlatform())
                        .modelName(aiModel == null ? null : aiModel.getName())
                        .systemMessage(knowledgeBase.getQuerySystemMessage())
                        .build())
                .traceId(TraceContext.current())
                .build());
    }

    private void streamWithoutRetrieval(AbstractLLMService answerLlmService,
                                        SseAskParam sseAskParam,
                                        KnowledgeBaseQa qaRecord,
                                        AiModel aiModel,
                                        User user,
                                        String qaRecordUuid) {
        streamWithRetrievedReferences(answerLlmService, sseAskParam, qaRecord, aiModel, user, qaRecordUuid, null);
    }

    private void streamWithRetrievedReferences(AbstractLLMService answerLlmService,
                                               SseAskParam sseAskParam,
                                               KnowledgeBaseQa qaRecord,
                                               AiModel aiModel,
                                               User user,
                                               String qaRecordUuid,
                                               KnowledgeTypedReferences knowledgeRefs) {
        ChatModelRequest chatRequest = sseAskParam.getHttpRequestParams();
        String memoryId = chatRequest.getMemoryId();
        ShortTermMemoryTurnCoordinator.TurnLease turnLease;
        try {
            turnLease = shortTermMemoryTurnCoordinator.acquire(memoryId, sseAskParam.getSseUuid());
        } catch (RuntimeException exception) {
            log.warn("Unable to acquire knowledge-base short-memory turn lock, memoryId:{}, sseUuid:{}",
                    memoryId, sseAskParam.getSseUuid(), exception);
            sseManager.sendErrorAndComplete(user.getId(), sseAskParam.getSseUuid(), exception.getMessage());
            releaseKnowledgeBaseQaProcessLock(qaRecordUuid, sseAskParam.getSseUuid());
            return;
        }

        try {
            long llmStartTime = System.currentTimeMillis();
            sseManager.call(answerLlmService, sseAskParam, chatExecutor, (response, questionMeta, answerMeta) -> {
                try {
                    turnLease.requireValid();
                    appendKnowledgeBaseAiMessage(memoryId, chatRequest, answerLlmService,
                            AiMessage.builder()
                                    .text(response.getContent())
                                    .thinking(response.getThinkingContent())
                                    .build());
                    answerMeta.setDuration(NumberUtil.saturatedCastToInt(
                            System.currentTimeMillis() - llmStartTime));
                    if (knowledgeRefs != null) {
                        answerMeta.setIsRefEmbedding(knowledgeRefs.hasVectorRefs());
                        answerMeta.setIsRefGraph(knowledgeRefs.hasGraphRefs());
                    }
                    updateQaRecord(UpdateQaParam.builder()
                            .user(user)
                            .qaRecord(qaRecord)
                            .retrievers(null)
                            .knowledgeRefs(knowledgeRefs)
                            .sseAskParam(sseAskParam)
                            .response(response.getContent())
                            .duration(answerMeta.getDuration())
                            .isTokenFree(aiModel.getIsFree())
                            .build(),
                            aiModel.getId(),
                            answerMeta.getReasoningTokens());
                    sseManager.sendComplete(user.getId(), sseAskParam.getSseUuid(),
                            questionMeta, answerMeta);
                } finally {
                    turnLease.close();
                    releaseKnowledgeBaseQaProcessLock(qaRecordUuid, sseAskParam.getSseUuid());
                }
            });
        } catch (RuntimeException exception) {
            turnLease.close();
            log.error("Knowledge-base streaming chat failed, memoryId:{}, sseUuid:{}",
                    memoryId, sseAskParam.getSseUuid(), exception);
            sseManager.sendErrorAndComplete(user.getId(), sseAskParam.getSseUuid(),
                    exception.getMessage());
            releaseKnowledgeBaseQaProcessLock(qaRecordUuid, sseAskParam.getSseUuid());
        }
    }

    private void releaseKnowledgeBaseQaProcessLock(String qaRecordUuid, String sseUuid) {
        if (StringUtils.isNotBlank(qaRecordUuid)) {
            stringRedisTemplate.execute(RELEASE_QA_PROCESS_LOCK_SCRIPT,
                    List.of(MessageFormat.format(KB_QA_PROCESS_LOCK, qaRecordUuid)), sseUuid);
        }
    }

    private void appendKnowledgeBaseAiMessage(String memoryId,
                                              ChatModelRequest chatRequest,
                                              AbstractLLMService llmService,
                                              AiMessage aiMessage) {
        int maxTokens = chatRequest.getMemoryWindowMaxTokens() != null
                && chatRequest.getMemoryWindowMaxTokens() > 0
                ? chatRequest.getMemoryWindowMaxTokens()
                : llmService.getAiModel().getContextWindow();
        ShortTermMemoryWindow.append(shortTermMemoryService, memoryId, maxTokens,
                llmService.resolveTokenCountEstimator(), aiMessage);
    }

    private void updateQaRecord(UpdateQaParam updateQaParam, Long aiModelId, Integer reasoningTokens) {
        Pair<Integer, Integer> inputOutputTokenCost = LLMTokenUtil.calAllTokenCostByUuid(
                stringRedisTemplate, updateQaParam.getSseAskParam().getUuid());

        KnowledgeBaseQa qaRecord = updateQaParam.getQaRecord();
        User user = updateQaParam.getUser();

        KnowledgeBaseQa updateRecord = new KnowledgeBaseQa();
        updateRecord.setId(qaRecord.getId());
        updateRecord.setPrompt(updateQaParam.getSseAskParam().getHttpRequestParams().getUserMessage());
        updateRecord.setAnswer(updateQaParam.getResponse());
        knowledgeBaseQaRecordService.updateById(updateRecord);

        LLMCallRecord callRecord = new LLMCallRecord();
        callRecord.setUuid(updateQaParam.getSseAskParam().getModelProperties().getCallId());
        callRecord.setSourceType(LLMCallRecordSourceType.KNOWLEDGE_BASE_QA.getValue());
        callRecord.setSourceId(qaRecord.getId());
        callRecord.setUserId(user.getId());
        callRecord.setAiModelId(aiModelId != null ? aiModelId : 0L);
        callRecord.setModelPlatform(updateQaParam.getSseAskParam().getModelPlatform());
        callRecord.setModelName(updateQaParam.getSseAskParam().getModelName());
        callRecord.setReasoningEffort("");
        callRecord.setInputTokens(inputOutputTokenCost.getLeft());
        callRecord.setOutputTokens(inputOutputTokenCost.getRight());
        callRecord.setReasoningTokens(reasoningTokens != null ? reasoningTokens : 0);
        callRecord.setDuration(updateQaParam.getDuration());
        llmCallRecordService.saveRecord(callRecord);

        if (updateQaParam.getKnowledgeRefs() != null) {
            createQaKnowledgeRefs(updateQaParam.getKnowledgeRefs(), user, qaRecord.getId());
        }
        int allToken = inputOutputTokenCost.getLeft() + inputOutputTokenCost.getRight();
        log.info("User {} total token consumption for this request: {}", user.getName(), allToken);
        if (allToken > 0) {
            userDayCostService.appendCostToUser(user, allToken, updateQaParam.isTokenFree());
        }
    }

    private void createQaKnowledgeRefs(KnowledgeTypedReferences refs, User user, Long qaId) {
        if (refs == null) {
            return;
        }
        if (refs.hasVectorRefs()) {
            knowledgeBaseQaRecordService.createEmbeddingRefs(user, qaId, refs.toEmbeddingScoreMap());
        }
        if (refs.hasGraphRefs()) {
            knowledgeBaseQaRecordService.createGraphRefs(user, qaId, refs.graphRef().toRefGraphDto());
        }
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

    private static Set<RetrievalRoute> toInternalRoutes(Set<KnowledgeRetrievalRoute> routes) {
        if (routes == null || routes.isEmpty()) {
            return Set.of();
        }
        EnumSet<RetrievalRoute> mapped = EnumSet.noneOf(RetrievalRoute.class);
        for (KnowledgeRetrievalRoute route : routes) {
            switch (route) {
                case VECTOR -> mapped.add(RetrievalRoute.VECTOR);
                case GRAPH -> mapped.add(RetrievalRoute.GRAPH);
                case BM25 -> mapped.add(RetrievalRoute.BM25);
            }
        }
        return Set.copyOf(mapped);
    }

    private Map<String, Integer> tokenUsage(ChatResponse response) {
        Map<String, Integer> usage = new LinkedHashMap<>();
        int input = 0;
        int output = 0;
        int total = 0;
        if (response != null && response.metadata() != null && response.metadata().tokenUsage() != null) {
            input = response.metadata().tokenUsage().inputTokenCount();
            output = response.metadata().tokenUsage().outputTokenCount();
            total = response.metadata().tokenUsage().totalTokenCount();
        }
        usage.put("inputTokens", input);
        usage.put("outputTokens", output);
        usage.put("totalTokens", total);
        return usage;
    }

    private Map<String, Object> evaluationConfig(KnowledgeBase kb, AiModel answerModel,
                                                 double temperature, int maxResults,
                                                 RetrievalMode retrievalMode,
                                                 Set<RetrievalRoute> retrievalRoutes,
                                                 boolean useReranker,
                                                 boolean retrievalOnly, boolean includeQueryEmbedding,
                                                 boolean intentRouting) {
        ZhiMeshProperties.Retrieval retrieval = adiProperties.getRetrieval();
        ZhiMeshProperties.Retrieval.Bm25 bm25 = retrieval.getBm25();
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("kbUuid", kb.getUuid());
        config.put("embeddingModel", adiProperties.getEmbeddingModel());
        config.put("answerModelId", answerModel.getId());
        config.put("answerModel", answerModel.getName());
        config.put("temperature", temperature);
        config.put("retrievalMode", retrievalMode == null ? null : retrievalMode.toJson());
        config.put("retrievalRoutes", retrievalRoutes.stream()
                .sorted(Comparator.comparingInt(RetrievalRoute::ordinal))
                .map(RetrievalRoute::toJson)
                .toList());
        if (intentRouting) {
            config.put("intentRouting", true);
        }
        config.put("useReranker", useReranker);
        config.put("retrievalOnly", retrievalOnly);
        config.put("queryEmbeddingIncluded", includeQueryEmbedding);
        config.put("effectiveRerankModelId", useReranker ? kb.getRerankModelId() : null);
        config.put("retrieveMaxResults", maxResults);
        config.put("retrieveMinScore", kb.getRetrieveMinScore());
        config.put("strict", kb.getIsStrict());
        config.put("graphHopDepth", kb.getGraphHopDepth());
        config.put("rerankModelId", kb.getRerankModelId());
        config.put("rerankTopN", kb.getRerankTopN());
        config.put("chunkStrategy", kb.getIngestSplitStrategy());
        config.put("chunkMaxTokens", kb.getIngestMaxSegmentSize());
        config.put("chunkOverlap", kb.getIngestMaxOverlap());
        config.put("contextMaxTokens", retrieval.getContextMaxTokens());
        config.put("contextReservedOutputTokens", retrieval.getContextReservedOutputTokens());
        config.put("contextReservedHistoryTokens", retrieval.getContextReservedHistoryTokens());
        config.put("rerankTimeoutMs", retrieval.getRerankTimeoutMs());
        config.put("rerankCandidateLimit", retrieval.getRerankCandidateLimit());
        config.put("rerankRelativeScoreThreshold", retrieval.getRerankRelativeScoreThreshold());
        config.put("rerankMinCandidates", retrieval.getRerankMinCandidates());
        config.put("hybridProtectedVectorCount", retrieval.getHybridProtectedVectorCount());
        config.put("hybridVectorProtectionMinMargin",
                retrieval.getHybridVectorProtectionMinMargin());
        config.put("bm25Enabled", bm25.isEnabled());
        config.put("bm25TopK", bm25.getTopK());
        config.put("bm25K1", bm25.getK1());
        config.put("bm25B", bm25.getB());
        config.put("bm25TimeoutMs", bm25.getTimeoutMs());
        config.put("bm25MaxQueryTerms", bm25.getMaxQueryTerms());
        config.put("bm25AnalyzerVersion", bm25.getAnalyzerVersion());
        return config;
    }
}
