package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.CharacterMessage;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageToolCall;
import com.pppp.zhimesh.common.chat.enums.MemoryType;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageToolCallMapper;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import com.pppp.zhimesh.common.chat.memory.longterm.LongTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryWindow;
import com.pppp.zhimesh.common.chat.memory.vo.MemoryAddParam;
import com.pppp.zhimesh.common.chat.service.CharacterMessageService;
import com.pppp.zhimesh.common.chat.service.ConversationService;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.common.platform.entity.LLMCallRecord;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.service.LLMCallRecordService;
import com.pppp.zhimesh.common.platform.service.UserDayCostService;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.kernel.enums.ChatMessageRoleEnum;
import com.pppp.zhimesh.kernel.enums.LLMCallRecordSourceType;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.rag.Bm25EvidenceRetriever;
import com.pppp.zhimesh.platform.rag.CompositeContentRetriever;
import com.pppp.zhimesh.platform.rag.GraphEvidenceRetriever;
import com.pppp.zhimesh.platform.rag.VectorEvidenceRetriever;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RetrieveContentFrom;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_MESSAGE_NOT_FOUND;

/**
 * Transactional post-response persistence for character chat turns:
 * messages, conversation touch/title, LLM call record, citation refs, tool-call traces,
 * daily token cost, short-term memory append, and best-effort long-term memory submission.
 */
@Slf4j
@Service
public class CharacterChatPersistenceService {

    private final CharacterMessageService characterMessageService;
    private final ConversationService conversationService;
    private final ShortTermMemoryService shortTermMemoryService;
    private final UserDayCostService userDayCostService;
    private final LongTermMemoryService longTermMemoryService;
    private final LLMCallRecordService llmCallRecordService;
    private final CharacterMessageToolCallMapper characterMessageToolCallMapper;

    @Autowired
    public CharacterChatPersistenceService(CharacterMessageService characterMessageService,
                                           ConversationService conversationService,
                                           ShortTermMemoryService shortTermMemoryService,
                                           UserDayCostService userDayCostService,
                                           LongTermMemoryService longTermMemoryService,
                                           LLMCallRecordService llmCallRecordService,
                                           CharacterMessageToolCallMapper characterMessageToolCallMapper) {
        this.characterMessageService = characterMessageService;
        this.conversationService = conversationService;
        this.shortTermMemoryService = shortTermMemoryService;
        this.userDayCostService = userDayCostService;
        this.longTermMemoryService = longTermMemoryService;
        this.llmCallRecordService = llmCallRecordService;
        this.characterMessageToolCallMapper = characterMessageToolCallMapper;
    }

    @Transactional
    public void saveAfterAiResponse(ChatContext chatContext, AskReq askReq, List<RetrieverWrapper> retrievers,
                                    LLMResponseContent response, PromptMeta questionMeta, AnswerMeta answerMeta,
                                    AbstractLLMService llmService,
                                    Integer memoryWindowMaxTokens, ToolContext toolContext) {
        saveAfterAiResponse(chatContext, askReq, retrievers, response, questionMeta, answerMeta,
                llmService, memoryWindowMaxTokens, toolContext, null);
    }

    @Transactional
    public void saveAfterAiResponse(ChatContext chatContext, AskReq askReq, List<RetrieverWrapper> retrievers,
                                    LLMResponseContent response, PromptMeta questionMeta, AnswerMeta answerMeta,
                                    AbstractLLMService llmService,
                                    Integer memoryWindowMaxTokens, ToolContext toolContext,
                                    KnowledgeTypedReferences knowledgeRefs) {
        User user = chatContext.user();
        Character character = chatContext.character();
        String prompt = askReq.getPrompt();
        String characterUuid = character.getUuid();
        String modelPlatform = askReq.getModelPlatform();
        String modelName = askReq.getModelName();
        AiModel aiModel = LLMContext.getAiModel(modelPlatform, modelName);

        CharacterMessage promptMsg;
        if (StringUtils.isNotBlank(askReq.getRegenerateQuestionUuid())) {
            promptMsg = getRegeneratePrompt(chatContext, askReq.getRegenerateQuestionUuid());
        } else {
            CharacterMessage question = new CharacterMessage();
            question.setUserId(user.getId());
            question.setUuid(questionMeta.getUuid());
            question.setCharacterId(character.getId());
            question.setCharacterUuid(characterUuid);
            setConversationOwnership(question, chatContext);
            question.setMessageRole(ChatMessageRoleEnum.USER.getValue());
            question.setRemark(prompt);
            question.setProcessedRemark(askReq.getProcessedPrompt());
            question.setAiModelId(aiModel.getId());
            question.setAttachments(String.join(",", askReq.getImageUrls()));
            characterMessageService.save(question);

            promptMsg = characterMessageService.lambdaQuery()
                    .eq(CharacterMessage::getUuid, questionMeta.getUuid())
                    .one();
        }

        CharacterMessage aiAnswer = new CharacterMessage();
        aiAnswer.setUserId(user.getId());
        aiAnswer.setUuid(answerMeta.getUuid());
        aiAnswer.setCharacterId(character.getId());
        aiAnswer.setCharacterUuid(characterUuid);
        setConversationOwnership(aiAnswer, chatContext);
        aiAnswer.setMessageRole(ChatMessageRoleEnum.ASSISTANT.getValue());
        aiAnswer.setThinkingContent(Objects.toString(response.getThinkingContent(), ""));
        aiAnswer.setReasoningEffort(StringUtils.defaultString(answerMeta.getReasoningEffort()));
        aiAnswer.setRemark(response.getContent());
        aiAnswer.setParentMessageId(promptMsg.getId());
        aiAnswer.setAiModelId(aiModel.getId());
        aiAnswer.setIsRefEmbedding(answerMeta.getIsRefEmbedding());
        aiAnswer.setIsRefGraph(answerMeta.getIsRefGraph());
        aiAnswer.setIsRefMemoryEmbedding(answerMeta.getIsRefMemoryEmbedding());
        aiAnswer.setIsRefBm25(answerMeta.getIsRefBm25());
        aiAnswer.setDurationMs(null == answerMeta.getDuration()
                ? null : answerMeta.getDuration().longValue());
        characterMessageService.save(aiAnswer);

        if (chatContext.conversation() != null) {
            if (characterMessageService.countByConversationId(chatContext.conversation().getId()) == 2) {
                conversationService.editTitle(user.getId(), chatContext.conversation().getUuid(),
                        StringUtils.substring(prompt, 0, 100));
            }
            conversationService.touch(chatContext.conversation().getId(), aiAnswer.getCreateTime());
        }

        LLMCallRecord callRecord = new LLMCallRecord();
        callRecord.setUuid(response.getCallId() != null ? response.getCallId() : UuidUtil.createShort());
        callRecord.setSourceType(LLMCallRecordSourceType.CHARACTER_CHAT.getValue());
        callRecord.setSourceId(aiAnswer.getId());
        callRecord.setUserId(user.getId());
        callRecord.setAiModelId(aiModel != null && aiModel.getId() != null ? aiModel.getId() : 0L);
        callRecord.setModelPlatform(modelPlatform);
        callRecord.setModelName(modelName);
        callRecord.setReasoningEffort(StringUtils.defaultString(answerMeta.getReasoningEffort()));
        callRecord.setInputTokens(answerMeta.getInputTokens());
        callRecord.setOutputTokens(answerMeta.getOutputTokens());
        callRecord.setReasoningTokens(answerMeta.getReasoningTokens() != null ? answerMeta.getReasoningTokens() : 0);
        callRecord.setDuration(answerMeta.getDuration());
        llmCallRecordService.saveRecord(callRecord);

        createKnowledgeRefs(knowledgeRefs, user, aiAnswer.getId());
        createRef(retrievers, user, aiAnswer.getId());
        saveToolCallTraces(toolContext, aiAnswer.getId());
        calcTodayCost(user, character, questionMeta, answerMeta, aiModel.getIsFree());

        int maxTokens = memoryWindowMaxTokens != null && memoryWindowMaxTokens > 0
                ? memoryWindowMaxTokens
                : aiModel.getContextWindow();
        TokenCountEstimator tokenCountEstimator = llmService.resolveTokenCountEstimator();
        ShortTermMemoryWindow.append(
                shortTermMemoryService,
                chatContext.shortTermMemoryId(),
                maxTokens,
                tokenCountEstimator,
                AiMessage.builder().text(response.getContent()).thinking(response.getThinkingContent()).build());

        if (!SpringUtil.getBean(MemoryRetrievalPolicy.class).shouldExtract(askReq.getPrompt())) {
            log.info("Skipping long-term memory extraction for a trivial turn, characterId:{}", character.getId());
            return;
        }

        dispatchLongTermMemory(user, character, aiModel, modelPlatform, modelName, askReq, response, aiAnswer);
    }

    public CharacterMessage getRegeneratePrompt(ChatContext chatContext, String questionUuid) {
        if (chatContext.conversation() != null) {
            return characterMessageService.getOwnedQuestionInConversation(
                    questionUuid, chatContext.conversation().getId(), chatContext.user().getId());
        }
        return getPromptMsgByQuestionUuid(
                questionUuid, chatContext.user().getId(), chatContext.character().getId());
    }

    void createKnowledgeRefs(KnowledgeTypedReferences refs, User user, Long msgId) {
        if (refs == null) {
            return;
        }
        if (refs.hasVectorRefs()) {
            characterMessageService.createEmbeddingRefs(user, msgId, refs.toEmbeddingScoreMap());
        }
        if (refs.hasGraphRefs()) {
            characterMessageService.createGraphRefs(user, msgId, refs.graphRef().toRefGraphDto());
        }
        if (refs.hasBm25Refs()) {
            characterMessageService.createBm25Refs(user, msgId,
                    refs.bm25Ref().queryTerms(), refs.bm25Ref().hits());
        }
    }

    void createRef(List<RetrieverWrapper> wrappers, User user, Long msgId) {
        if (CollectionUtils.isEmpty(wrappers)) {
            return;
        }
        for (RetrieverWrapper wrapper : wrappers) {
            if (RetrieveContentFrom.KNOWLEDGE_BASE.equals(wrapper.getContentFrom())) {
                for (ContentRetriever sourceRetriever : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                    if (sourceRetriever instanceof VectorEvidenceRetriever embeddingRetriever) {
                        characterMessageService.createEmbeddingRefs(
                                user, msgId, embeddingRetriever.getRetrievedEmbeddingToScore());
                    } else if (sourceRetriever instanceof GraphEvidenceRetriever graphRetriever) {
                        characterMessageService.createGraphRefs(user, msgId, graphRetriever.getGraphRef());
                    } else if (sourceRetriever instanceof Bm25EvidenceRetriever bm25Retriever) {
                        characterMessageService.createBm25Refs(user, msgId,
                                bm25Retriever.getRetrievedTerms(), bm25Retriever.getRetrievedHits());
                    }
                }
            } else if (RetrieveContentFrom.CHARACTER_MEMORY.equals(wrapper.getContentFrom())) {
                for (ContentRetriever sourceRetriever : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                    if (sourceRetriever instanceof VectorEvidenceRetriever memoryRetriever) {
                        characterMessageService.createMemoryRefs(user, msgId,
                                memoryRetriever.getRetrievedEmbeddingToScore(), MemoryType.SEMANTIC);
                    }
                }
            } else if (RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC.equals(wrapper.getContentFrom())) {
                for (ContentRetriever sourceRetriever : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                    if (sourceRetriever instanceof VectorEvidenceRetriever memoryRetriever) {
                        characterMessageService.createMemoryRefs(user, msgId,
                                memoryRetriever.getRetrievedEmbeddingToScore(), MemoryType.EPISODIC);
                    }
                }
            }
        }
    }

    void saveToolCallTraces(ToolContext toolContext, Long messageId) {
        if (null == toolContext || CollectionUtils.isEmpty(toolContext.getToolTraces())) {
            return;
        }
        for (ToolCallTrace trace : toolContext.getToolTraces()) {
            CharacterMessageToolCall record = new CharacterMessageToolCall();
            record.setMessageId(messageId);
            record.setToolName(trace.getToolName());
            record.setArgs(trace.getArgs());
            record.setResultSummary(trace.getResultSummary());
            record.setDurationMs(trace.getDurationMs());
            record.setSuccess(trace.isSuccess());
            record.setSeq(trace.getSeq());
            characterMessageToolCallMapper.insert(record);
        }
    }

    private void dispatchLongTermMemory(User user, Character character, AiModel aiModel,
                                        String modelPlatform, String modelName,
                                        AskReq askReq, LLMResponseContent response, CharacterMessage aiAnswer) {
        String memoryPlatform = modelPlatform;
        String memoryModelName = modelName;
        boolean memoryIsFreeToken = aiModel.getIsFree();
        boolean supportsJsonOutput = aiModel.supportsStructuredOutput("json_object");
        if (!supportsJsonOutput) {
            Optional<AbstractLLMService> fallback = LLMContext.getFirstEnableAndFree();
            if (fallback.isEmpty()) {
                log.warn("No available model supports JSON output, skipping long-term memory for characterId:{}",
                        character.getId());
                return;
            }
            memoryPlatform = fallback.get().getPlatform().getName();
            memoryModelName = fallback.get().getAiModel().getName();
            memoryIsFreeToken = fallback.get().getAiModel().getIsFree();
            log.info("Current model {} does not support JSON output, using fallback model {} for long-term memory",
                    modelName, memoryModelName);
        }
        submitLongTermMemory(MemoryAddParam.builder()
                .characterId(character.getId())
                .modelPlatform(memoryPlatform)
                .modelName(memoryModelName)
                .userMessage(askReq.getPrompt())
                .assistantMessage(response.getContent())
                .user(user)
                .isFreeToken(memoryIsFreeToken)
                .sourceMsgId(aiAnswer.getId())
                .sourceMessageTime(aiAnswer.getCreateTime())
                .build());
    }

    private void submitLongTermMemory(MemoryAddParam request) {
        try {
            longTermMemoryService.asyncAdd(request);
        } catch (TaskRejectedException exception) {
            log.warn("Long-term memory task rejected, characterId:{}, sourceMsgId:{}",
                    request.getCharacterId(), request.getSourceMsgId());
        }
    }

    private void calcTodayCost(User user, Character character, PromptMeta questionMeta,
                               AnswerMeta answerMeta, boolean isFreeToken) {
        int todayTokenCost = answerMeta.getInputTokens() + answerMeta.getOutputTokens();
        try {
            userDayCostService.appendCostToUser(user, todayTokenCost, isFreeToken);
        } catch (Exception e) {
            log.error("calcTodayCost error", e);
        }
    }

    private CharacterMessage getPromptMsgByQuestionUuid(String questionUuid, Long userId, Long characterId) {
        return characterMessageService.lambdaQuery()
                .eq(CharacterMessage::getUuid, questionUuid)
                .eq(CharacterMessage::getUserId, userId)
                .eq(CharacterMessage::getCharacterId, characterId)
                .eq(CharacterMessage::getParentMessageId, 0L)
                .oneOpt()
                .orElseThrow(() -> new BaseException(B_MESSAGE_NOT_FOUND));
    }

    private void setConversationOwnership(CharacterMessage message, ChatContext chatContext) {
        if (chatContext.conversation() == null) {
            return;
        }
        message.setConversationId(chatContext.conversation().getId());
        message.setConversationUuid(chatContext.conversation().getUuid());
    }
}
