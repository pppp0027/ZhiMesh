package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.common.chat.entity.AgentPendingCheckpoint;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.CharacterMessage;
import com.pppp.zhimesh.common.chat.helper.CharacterChatHelper;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.common.chat.service.AgentService;
import com.pppp.zhimesh.common.chat.service.ChatContextResolver;
import com.pppp.zhimesh.common.chat.vo.AgentRequest;
import com.pppp.zhimesh.common.chat.vo.AgentResult;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.vo.SuspensionMeta;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.helper.QuotaHelper;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.vo.AudioInfo;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.util.NumberUtil;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.service.FileService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SSEEventData;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SSEEventName;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SSE_TIMEOUT;

/**
 * Thin chat orchestration facade coordinating the SSE and blocking character-chat pipelines
 * across retrieval, checkpoint resume/suspension, agentic tool assembly, and persistence.
 */
@Slf4j
@Service
public class CharacterChatService {

    @Lazy
    @Resource
    private CharacterChatService self;

    private final ChatContextResolver chatContextResolver;
    private final ShortTermMemoryTurnCoordinator shortTermMemoryTurnCoordinator;
    private final AgentService agentService;
    private final QuotaHelper quotaHelper;
    private final SseManager sseManager;
    private final FileService fileService;
    private final AsyncTaskExecutor chatExecutor;
    private final CharacterChatRetrievalService retrievalService;
    private final CharacterChatCheckpointCoordinator checkpointCoordinator;
    private final CharacterChatAgenticAssembler agenticAssembler;
    private final CharacterChatPersistenceService persistenceService;

    @Autowired
    public CharacterChatService(ChatContextResolver chatContextResolver,
                                ShortTermMemoryTurnCoordinator shortTermMemoryTurnCoordinator,
                                AgentService agentService,
                                QuotaHelper quotaHelper,
                                SseManager sseManager,
                                FileService fileService,
                                @Qualifier("chatExecutor") AsyncTaskExecutor chatExecutor,
                                CharacterChatRetrievalService retrievalService,
                                CharacterChatCheckpointCoordinator checkpointCoordinator,
                                CharacterChatAgenticAssembler agenticAssembler,
                                CharacterChatPersistenceService persistenceService) {
        this.chatContextResolver = chatContextResolver;
        this.shortTermMemoryTurnCoordinator = shortTermMemoryTurnCoordinator;
        this.agentService = agentService;
        this.quotaHelper = quotaHelper;
        this.sseManager = sseManager;
        this.fileService = fileService;
        this.chatExecutor = chatExecutor;
        this.retrievalService = retrievalService;
        this.checkpointCoordinator = checkpointCoordinator;
        this.agenticAssembler = agenticAssembler;
        this.persistenceService = persistenceService;
    }

    public SseEmitter sseAsk(AskReq askReq) {
        String sseUuid = UuidUtil.createShort();
        SseEmitter sseEmitter = new SseEmitter(SSE_TIMEOUT);
        User user = ThreadContext.getCurrentUser();
        if (!sseManager.checkOrComplete(user, sseUuid, sseEmitter)) {
            return sseEmitter;
        }
        sseManager.startSse(user, sseUuid, sseEmitter, null);
        try {
            self.asyncCheckAndChat(sseUuid, user, askReq);
        } catch (TaskRejectedException exception) {
            log.warn("Chat task rejected, userId:{}, sseUuid:{}", user.getId(), sseUuid);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, SpringUtil.getMessage("A_SYSTEM_BUSY"));
        }
        return sseEmitter;
    }

    /**
     * Blocking chat: calls AgentService for the core pipeline, then persists messages to DB.
     */
    public Map<String, Object> blockingAsk(AskReq askReq) {
        User user = ThreadContext.getExistCurrentUser();
        ChatContext chatContext = chatContextResolver.resolve(user, askReq);
        try (ShortTermMemoryTurnCoordinator.TurnLease turnLease =
                     shortTermMemoryTurnCoordinator.acquire(chatContext.shortTermMemoryId(), null)) {
            Character character = chatContext.character();

            AbstractLLMService llmService = LLMContext.getServiceOrDefault(
                    askReq.getModelPlatform(), askReq.getModelName());
            askReq.setModelPlatform(llmService.getPlatform().getName());
            askReq.setModelName(llmService.getAiModel().getName());

            validateModelCapabilities(character, askReq, llmService);

            AiModel aiModel = llmService.getAiModel();
            if (null != aiModel && !aiModel.getIsFree()) {
                ErrorEnum quotaError = quotaHelper.checkTextQuota(user);
                if (null != quotaError) {
                    throw new BaseException(quotaError);
                }
            }

            String questionUuid = UuidUtil.createShort();
            AgentRequest request = AgentRequest.builder()
                    .characterUuid(character.getUuid())
                    .memoryId(chatContext.shortTermMemoryId())
                    .manageMemoryTurn(false)
                    .modelPlatform(askReq.getModelPlatform())
                    .modelName(askReq.getModelName())
                    .inputText(askReq.getPrompt())
                    .enableRag(true)
                    .enableMcp(true)
                    .enableWebSearch(true)
                    .build();
            long llmStartTime = System.currentTimeMillis();
            AgentResult result = agentService.invoke(request, user, questionUuid);
            int llmDuration = NumberUtil.saturatedCastToInt(System.currentTimeMillis() - llmStartTime);

            PromptMeta questionMeta = new PromptMeta(
                    result.getInputTokens() != null ? result.getInputTokens() : 0, questionUuid);
            AnswerMeta answerMeta = AnswerMeta.builder()
                    .inputTokens(result.getInputTokens() != null ? result.getInputTokens() : 0)
                    .outputTokens(result.getOutputTokens() != null ? result.getOutputTokens() : 0)
                    .duration(llmDuration)
                    .uuid(UuidUtil.createShort())
                    .build();
            LLMResponseContent responseContent = new LLMResponseContent(
                    result.getThinking(), result.getAnswer(), null);
            responseContent.setCallId(result.getCallId());
            persistenceService.saveAfterAiResponse(chatContext, askReq, new ArrayList<>(), responseContent,
                    questionMeta, answerMeta, null, llmService, result.getMemoryWindowMaxTokens(), null);

            Map<String, Object> data = new LinkedHashMap<>();
            data.put("message_id", questionUuid);
            data.put("answer", result.getAnswer());
            data.put("conversation_uuid", chatContext.conversation() == null ? null : chatContext.conversation().getUuid());
            Map<String, Object> usage = new LinkedHashMap<>();
            int promptTokens = result.getInputTokens() != null ? result.getInputTokens() : 0;
            int completionTokens = result.getOutputTokens() != null ? result.getOutputTokens() : 0;
            usage.put("prompt_tokens", promptTokens);
            usage.put("completion_tokens", completionTokens);
            usage.put("total_tokens", promptTokens + completionTokens);
            data.put("usage", usage);
            return data;
        }
    }

    @Async("chatExecutor")
    public void asyncCheckAndChat(String sseUuid, User user, AskReq askReq) {
        try {
            executeChat(sseUuid, user, askReq);
        } catch (Exception e) {
            log.error("Async chat pipeline failed, userId:{}, characterUuid:{}, conversationUuid:{}, sseUuid:{}",
                    user.getId(), askReq.getCharacterUuid(), askReq.getConversationUuid(), sseUuid, e);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, e.getMessage());
        }
    }

    @Transactional
    public void saveAfterAiResponse(ChatContext chatContext, AskReq askReq, List<RetrieverWrapper> retrievers,
                                    LLMResponseContent response, PromptMeta questionMeta, AnswerMeta answerMeta,
                                    AudioInfo audioInfo, AbstractLLMService llmService,
                                    Integer memoryWindowMaxTokens, ToolContext toolContext) {
        persistenceService.saveAfterAiResponse(chatContext, askReq, retrievers, response,
                questionMeta, answerMeta, audioInfo, llmService, memoryWindowMaxTokens, toolContext);
    }

    @Transactional
    public void saveAfterAiResponse(ChatContext chatContext, AskReq askReq, List<RetrieverWrapper> retrievers,
                                    LLMResponseContent response, PromptMeta questionMeta, AnswerMeta answerMeta,
                                    AudioInfo audioInfo, AbstractLLMService llmService,
                                    Integer memoryWindowMaxTokens, ToolContext toolContext,
                                    KnowledgeTypedReferences knowledgeRefs) {
        persistenceService.saveAfterAiResponse(chatContext, askReq, retrievers, response,
                questionMeta, answerMeta, audioInfo, llmService, memoryWindowMaxTokens, toolContext, knowledgeRefs);
    }

    void executeChat(String sseUuid, User user, AskReq askReq) {
        log.info("asyncCheckAndChat,userId:{}", user.getId());
        // 1. Resolve conversation and character context
        ChatContext chatContext;
        try {
            chatContext = chatContextResolver.resolve(user, askReq);
        } catch (Exception e) {
            log.warn("Chat context resolution failed, userId:{}, characterUuid:{}, conversationUuid:{}, sseUuid:{}",
                    user.getId(), askReq.getCharacterUuid(), askReq.getConversationUuid(), sseUuid, e);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, e.getMessage());
            return;
        }
        // 2. Regenerate handling
        Character character = chatContext.character();
        if (StringUtils.isNotBlank(askReq.getRegenerateQuestionUuid())) {
            CharacterMessage originalQuestion = persistenceService.getRegeneratePrompt(
                    chatContext, askReq.getRegenerateQuestionUuid());
            askReq.setPrompt(originalQuestion.getRemark());
            askReq.setProcessedPrompt(null);
            if (CollectionUtils.isEmpty(askReq.getImageUrls()) && StringUtils.isNotBlank(originalQuestion.getAttachments())) {
                askReq.setImageUrls(Arrays.asList(originalQuestion.getAttachments().split(",")));
            }
        }
        // 2.5 Suspension-resume pre-check (invalidates before quota checks)
        AgentPendingCheckpoint resumeCheckpoint =
                checkpointCoordinator.resolveResumeCheckpoint(chatContext, character, askReq);

        // 3. Notify client: analysing question
        SseManager.sendPartial(sseUuid, SSEEventName.STATE_CHANGED, SSEEventData.STATE_QUESTION_ANALYSING);

        // 5. Select healthy LLM & validate capabilities
        AbstractLLMService llmService = LLMContext.getServiceOrDefault(askReq.getModelPlatform(), askReq.getModelName());
        askReq.setModelPlatform(llmService.getPlatform().getName());
        askReq.setModelName(llmService.getAiModel().getName());
        validateModelCapabilities(character, askReq, llmService);

        // 6. Check paid quota against the actually selected model
        if (!checkModelQuota(sseUuid, user, llmService.getAiModel())) {
            return;
        }
        // 6.5 Suspension-resume assembly
        CharacterChatCheckpointCoordinator.ResumeAssembly resumeAssembly = null;
        if (null != resumeCheckpoint) {
            resumeAssembly = checkpointCoordinator.tryResumeFromCheckpoint(
                    chatContext, character, askReq, resumeCheckpoint, llmService);
        }
        boolean resumed = null != resumeAssembly;
        boolean agenticEffective = agenticAssembler.isAgenticEffective(character);

        // 7-8. Knowledge & memory retrieval + prompt context assembly
        CharacterChatRetrievalService.RetrievalTurnContext retrievalContext = retrievalService.retrieveForTurn(
                resumed, agenticEffective, user, character, llmService, askReq.getPrompt(),
                chatContext.shortTermMemoryId(), askReq.getModelPlatform(), askReq.getModelName(), sseUuid);

        int answerContentType = CharacterChatPersistenceService.resolveAnswerContentType(character, askReq);
        if (!resumed) {
            String processedPrompt = retrievalService.buildProcessedPrompt(
                    user, askReq.getPrompt(), false, retrievalContext);
            if (!Objects.equals(askReq.getPrompt(), processedPrompt)) {
                askReq.setProcessedPrompt(processedPrompt);
            }
        }

        String questionUuid = StringUtils.isNotBlank(askReq.getRegenerateQuestionUuid())
                ? askReq.getRegenerateQuestionUuid() : UuidUtil.createShort();
        // 9.5 Switch state to responding before MCP assembly + TTFT window
        SseManager.sendPartial(sseUuid, SSEEventName.STATE_CHANGED, SSEEventData.STATE_RESPONDING);

        // 10-11. Build SSE and chat model request parameters
        SseAskParam sseAskParam = new SseAskParam();
        sseAskParam.setUser(user);
        sseAskParam.setUuid(questionUuid);
        sseAskParam.setModelPlatform(askReq.getModelPlatform());
        sseAskParam.setModelName(askReq.getModelName());
        sseAskParam.setSseUuid(sseUuid);
        sseAskParam.setRegenerateQuestionUuid(askReq.getRegenerateQuestionUuid());
        sseAskParam.setAnswerContentType(answerContentType);

        ChatModelRequest chatRequestParams = CharacterChatHelper.buildChatRequestParams(
                character, chatContext.shortTermMemoryId(),
                askReq.getProcessedPrompt() != null ? askReq.getProcessedPrompt() : askReq.getPrompt(),
                user, llmService, true, Boolean.TRUE.equals(character.getIsEnableWebSearch()),
                askReq.getImageUrls(), agenticEffective);
        chatRequestParams.setShortTermMemoryUserMessage(askReq.getPrompt());
        if (resumed) {
            chatRequestParams.setResumedMessages(resumeAssembly.resumedMessages());
            chatRequestParams.setResumedToolCallDepth(null != resumeCheckpoint.getToolCallDepth()
                    ? resumeCheckpoint.getToolCallDepth() : 0);
        }

        // 11.5 Agentic branch assembly
        ToolContext toolContext = agenticAssembler.assembleAgenticBranch(
                chatContext, character, user, askReq,
                retrievalContext.filteredKb(),
                retrievalContext.authorizedKbsForTools(),
                retrievalContext.allowedSystemKbIdsForTools(),
                llmService, resumeCheckpoint, resumed, sseAskParam, chatRequestParams, agenticEffective);

        // 12. Model runtime parameters & short-term memory turn lease
        sseAskParam.setHttpRequestParams(chatRequestParams);
        sseAskParam.setModelProperties(ChatModelBuilderProperties.builder()
                .temperature(character.getLlmTemperature())
                .returnThinking(chatRequestParams.getReturnThinking())
                .build());

        ShortTermMemoryTurnCoordinator.TurnLease turnLease;
        try {
            turnLease = shortTermMemoryTurnCoordinator.acquire(chatContext.shortTermMemoryId(), sseUuid);
        } catch (Exception exception) {
            log.warn("Unable to acquire short-memory turn lock, memoryId:{}, sseUuid:{}",
                    chatContext.shortTermMemoryId(), sseUuid, exception);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, exception.getMessage());
            return;
        }

        // 13. Invoke streaming LLM; sendComplete before transactional persistence
        try {
            long llmStartTime = System.currentTimeMillis();
            sseManager.call(llmService, sseAskParam, chatExecutor, (response, questionMeta, answerMeta) -> {
                response.setCallId(sseAskParam.getModelProperties().getCallId());
                turnLease.requireValid();
                answerMeta.setDuration(NumberUtil.saturatedCastToInt(System.currentTimeMillis() - llmStartTime));

                CharacterChatRetrievalService.MergedReferenceOutcome refOutcome =
                        retrievalService.mergeAndEvaluateReferences(retrievalContext, toolContext);
                answerMeta.setIsRefEmbedding(refOutcome.isRefEmbedding());
                answerMeta.setIsRefGraph(refOutcome.isRefGraph());
                answerMeta.setIsRefMemoryEmbedding(refOutcome.isRefMemoryEmbedding());
                answerMeta.setIsRefBm25(refOutcome.isRefBm25());
                if (null != toolContext && CollectionUtils.isNotEmpty(toolContext.getToolTraces())) {
                    answerMeta.setToolCalls(toolContext.getToolTraces());
                }
                SuspensionMeta suspensionMeta = checkpointCoordinator.buildSuspensionMeta(toolContext);
                if (null != suspensionMeta) {
                    answerMeta.setSuspension(suspensionMeta);
                }

                sseManager.sendComplete(user.getId(), sseUuid, questionMeta, answerMeta, null,
                        chatContext.conversation() == null ? null : chatContext.conversation().getUuid());
                try {
                    if (refOutcome.effectiveKnowledgeRefs() != null) {
                        persistenceService.saveAfterAiResponse(chatContext, askReq, refOutcome.effectiveRetrievers(),
                                response, questionMeta, answerMeta, null, llmService,
                                chatRequestParams.getMemoryWindowMaxTokens(), toolContext,
                                refOutcome.effectiveKnowledgeRefs());
                    } else {
                        persistenceService.saveAfterAiResponse(chatContext, askReq, refOutcome.effectiveRetrievers(),
                                response, questionMeta, answerMeta, null, llmService,
                                chatRequestParams.getMemoryWindowMaxTokens(), toolContext);
                    }
                } catch (Exception e) {
                    log.error("saveAfterAiResponse failed after sendComplete, userId:{}, sseUuid:{}",
                            user.getId(), sseUuid, e);
                }
            });
        } catch (Exception e) {
            turnLease.close();
            log.error("Chat pipeline failed, userId:{}, sseUuid:{}", user.getId(), sseUuid, e);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, e.getMessage());
        }
    }

    private void validateModelCapabilities(Character character, AskReq askReq, AbstractLLMService llmService) {
        boolean webSearchRequested = Boolean.TRUE.equals(character.getIsEnableWebSearch());
        boolean webSearchSupported = Boolean.TRUE.equals(llmService.getAiModel().getIsSupportWebSearch())
                && llmService.supportsWebSearch();
        if (webSearchRequested && !webSearchSupported) {
            throw new BaseException(ErrorEnum.B_WEB_SEARCH_NOT_SUPPORTED);
        }
        if (CollectionUtils.isNotEmpty(askReq.getImageUrls())
                && Arrays.stream(StringUtils.defaultString(llmService.getAiModel().getInputTypes()).split(","))
                .map(String::trim)
                .noneMatch("image"::equalsIgnoreCase)) {
            throw new BaseException(ErrorEnum.B_IMAGE_INPUT_NOT_SUPPORTED);
        }
    }

    private boolean checkModelQuota(String sseUuid, User user, AiModel aiModel) {
        try {
            if (null != aiModel && !aiModel.getIsFree()) {
                ErrorEnum errorMsg = quotaHelper.checkTextQuota(user);
                if (null != errorMsg) {
                    sseManager.sendErrorAndComplete(user.getId(), sseUuid, SpringUtil.getMessage(errorMsg.getInfo()));
                    return false;
                }
            }
        } catch (Exception e) {
            log.error("error", e);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, e.getMessage());
            return false;
        }
        return true;
    }
}
