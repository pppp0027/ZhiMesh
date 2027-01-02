package com.pppp.zhimesh.common.chat.service;
import com.pppp.zhimesh.common.chat.vo.AgentRequest;
import com.pppp.zhimesh.common.chat.vo.AgentResult;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.platform.service.SysConfigService;
import com.pppp.zhimesh.common.platform.service.UserDayCostService;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;

import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.Conversation;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import com.pppp.zhimesh.common.chat.helper.CharacterChatHelper;
import com.pppp.zhimesh.common.chat.helper.PromptUtil;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryKeyResolver;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryWindow;
import com.pppp.zhimesh.common.chat.mapper.CharacterMapper;


import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.output.TokenUsage;
import dev.langchain4j.model.embedding.EmbeddingModel;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_CHARACTER_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_CONVERSATION_CHARACTER_MISMATCH;

/**
 * Local in-process implementation of {@link AgentService}.
 *
 * <p>Loads a Character's configuration and executes the full agent pipeline:
 * RAG retrieval → prompt enhancement → LLM call.</p>
 *
 * <p>When {@code manageMemoryTurn} is enabled, this service owns the complete
 * short-memory turn and appends the final AI message. The LLM consumption is
 * charged to the initiating user's daily cost here (the workflow agent node
 * runs under a workflow uuid that no aggregator ever reads), while database
 * message persistence remains the caller's responsibility.</p>
 */
@Slf4j
@Service
public class LocalAgentService implements AgentService {

    @Resource
    private CharacterService characterService;

    @Resource
    private CharacterMapper characterMapper;

    @Resource
    private ConversationService conversationService;

    @Resource
    private ShortTermMemoryKeyResolver shortTermMemoryKeyResolver;
    @Resource
    private ShortTermMemoryService shortTermMemoryService;
    @Resource
    private ShortTermMemoryTurnCoordinator shortTermMemoryTurnCoordinator;

    @Resource
    private EmbeddingModel embeddingModel;

    @Resource
    private KnowledgeRetrievalPort knowledgeRetrievalPort;

    @Override
    public AgentResult invoke(AgentRequest request, User user, String uuid) {
        // 1. Load Character
        Character character = findOwnedCharacter(request, user);

        String memoryId = resolveMemoryId(request, user, character);
        boolean manageMemoryTurn = !Boolean.FALSE.equals(request.getManageMemoryTurn());
        ShortTermMemoryTurnCoordinator.TurnLease turnLease = manageMemoryTurn
                ? shortTermMemoryTurnCoordinator.acquire(memoryId, null)
                : shortTermMemoryTurnCoordinator.acquire(null, null);
        try {

        // 2. Resolve LLM service (use config override or system default)
        AbstractLLMService llmService = LLMContext.getServiceOrDefault(
                request.getModelPlatform(), request.getModelName());

        // 3. RAG retrieval (if enabled)
        List<RetrieverWrapper> retrieverWrappers = new ArrayList<>();
        KnowledgeRetrievalResult knowledgeResult = null;
        boolean usedKnowledgePort = false;
        int retrievalCount = 0;
        if (request.isEnableRag()) {
            CharacterService.CandidateKbBinding candidateBinding =
                    knowledgeRetrievalPort != null ? characterService.resolveCandidateKbBinding(character) : null;
            if (candidateBinding != null) {
                usedKnowledgePort = true;
                if (!candidateBinding.isEmpty()) {
                    MemoryRetrievalPolicy memoryPolicy = SpringUtil.getBean(MemoryRetrievalPolicy.class);
                    boolean skipExternalSearch = CharacterChatHelper.shouldSkipAllExternalSources(
                            request.getInputText(), memoryPolicy);
                    if (!skipExternalSearch) {
                        String retrievalQuery = CharacterChatHelper.resolveStandaloneOrContextualQuery(
                                request.getInputText(), memoryId, llmService).retrievalQuery();
                        knowledgeResult = knowledgeRetrievalPort.retrieve(KnowledgeRetrievalRequest.builder()
                                .principal(KnowledgePrincipal.from(user))
                                .candidateKbIds(candidateBinding.boundKbIds())
                                .allowedSystemKbIds(candidateBinding.allowedSystemKbIds())
                                .rawQuery(request.getInputText())
                                .query(retrievalQuery)
                                .strategy(KnowledgeRetrievalStrategy.builder()
                                        .routes(Set.of())
                                        .maxResults(3)
                                        .minScore(ZhiMeshConstant.RAG_RETRIEVE_MIN_SCORE_DEFAULT)
                                        .rerankSingleCandidate(true)
                                        .relevanceGateEnabled(true)
                                        .strict(false)
                                        .scopePreflightEnabled(true)
                                        .intentRoutingEnabled(true)
                                        .maxInputTokens(llmService.getAiModel() == null
                                                ? null : llmService.getAiModel().getContextWindow())
                                        .modelPlatform(llmService.getPlatform() == null
                                                ? null : llmService.getPlatform().getName())
                                        .modelName(llmService.getAiModel() == null
                                                ? null : llmService.getAiModel().getName())
                                        .build())
                                .traceId(TraceContext.current())
                                .build());
                        if (knowledgeResult != null && knowledgeResult.status() == KnowledgeRetrievalStatus.FAILED) {
                            log.warn("LocalAgentService knowledge retrieval failed, code:{}, reason:{}",
                                    knowledgeResult.failureCode(), knowledgeResult.failureMessage());
                        } else if (knowledgeResult != null
                                && knowledgeResult.status() == KnowledgeRetrievalStatus.UNAUTHORIZED) {
                            log.info("LocalAgentService knowledge retrieval denied: unauthorized candidate scope");
                        }
                        if (knowledgeResult != null
                                && knowledgeResult.status() != KnowledgeRetrievalStatus.UNAUTHORIZED
                                && !knowledgeResult.authorizedKnowledgeBases().isEmpty()) {
                            retrieverWrappers = CharacterChatHelper.retrieveMemory(
                                    character.getId(), llmService, embeddingModel,
                                    request.getInputText(), retrievalQuery);
                        }
                        int kbHits = knowledgeResult == null ? 0 : knowledgeResult.fragments().size();
                        int memHits = retrieverWrappers.stream()
                                .mapToInt(w -> w.getResponse() != null ? w.getResponse().size() : 0).sum();
                        retrievalCount = kbHits + memHits;
                    }
                }
            } else {
                // Fallback for legacy unit tests that do not inject KnowledgeRetrievalPort
                List<KbInfoResp> filteredKb = characterService.filterEnableKb(user, character);
                retrieverWrappers = CharacterChatHelper.retrieve(
                        character.getId(), filteredKb, llmService, embeddingModel,
                        request.getInputText(), memoryId);
                retrievalCount = retrieverWrappers.stream()
                        .mapToInt(w -> w.getResponse() != null ? w.getResponse().size() : 0).sum();
            }
        }

        // 4. Prompt enhancement
        Pair<String, String> memoryAndKnowledge = CharacterChatHelper.buildMemoryAndKnowledge(retrieverWrappers);
        String knowledgeText = usedKnowledgePort
                ? CharacterChatHelper.formatKnowledgeFragments(
                        SpringUtil.getBean(ZhiMeshProperties.class).getRetrieval().isEvidenceLabelingEnabled(),
                        knowledgeResult == null ? List.of() : knowledgeResult.fragments())
                : memoryAndKnowledge.getRight();
        String effectiveLocale = StringUtils.isNotBlank(user.getLocale())
                ? user.getLocale()
                : Objects.toString(SysConfigService.getByKey(ZhiMeshConstant.SysConfigKey.DEFAULT_LOCALE), "zh-CN");
        String processedPrompt = PromptUtil.createPrompt(
                request.getInputText(), memoryAndKnowledge.getLeft(), knowledgeText, "", effectiveLocale);

        // 5. Build request params (system message + memory + MCP tools + thinking + web search)
        // 身份行适用标记恒 false：AgentNode 工作流链路零变更（design Out 明确排除
        // 工作流 AgentNode 链路行为变更），system message 与改造前逐字节一致
        // The identity-line applicability flag is hard-coded false: the
        // workflow AgentNode path stays byte-for-byte unchanged (design's Out
        // explicitly excludes any AgentNode-chain behavior change)
        ChatModelRequest chatRequestParams = CharacterChatHelper.buildChatRequestParams(
                character, memoryId,
                processedPrompt, user, llmService, request.isEnableMcp(), request.isEnableWebSearch(), null,
                false, request.getReasoningEffort());
        chatRequestParams.setShortTermMemoryUserMessage(request.getInputText());

        // 6. Blocking LLM call
        SseAskParam sseAskParam = new SseAskParam();
        sseAskParam.setUser(user);
        sseAskParam.setUuid(uuid);
        sseAskParam.setModelName(llmService.getAiModel().getName());
        sseAskParam.setHttpRequestParams(chatRequestParams);
        sseAskParam.setModelProperties(
                ChatModelBuilderProperties.builder()
                        .temperature(character.getLlmTemperature())
                        .returnThinking(chatRequestParams.getReturnThinking())
                        .reasoningEffort(chatRequestParams.getWireReasoningEffort())
                        .build()
        );

        ChatResponse chatResponse = llmService.chat(sseAskParam);

        if (manageMemoryTurn && StringUtils.isNotBlank(memoryId)) {
            int maxTokens = chatRequestParams.getMemoryWindowMaxTokens() != null
                    && chatRequestParams.getMemoryWindowMaxTokens() > 0
                    ? chatRequestParams.getMemoryWindowMaxTokens()
                    : llmService.getAiModel().getContextWindow();
            ShortTermMemoryWindow.append(
                    shortTermMemoryService,
                    memoryId,
                    maxTokens,
                    llmService.resolveTokenCountEstimator(),
                    AiMessage.builder()
                            .text(chatResponse.aiMessage().text())
                            .thinking(chatResponse.aiMessage().thinking())
                            .build());
        }

        // 7. Build result
        Integer inputTokens = null;
        Integer outputTokens = null;
        int reasoningTokens = 0;
        if (chatResponse.metadata() != null && chatResponse.metadata().tokenUsage() != null) {
            inputTokens = chatResponse.metadata().tokenUsage().inputTokenCount();
            outputTokens = chatResponse.metadata().tokenUsage().outputTokenCount();
            reasoningTokens = LLMTokenUtil.extractReasoningTokens(chatResponse.metadata().tokenUsage());
            appendLlmCostToUserSafely(user, llmService, chatResponse.metadata().tokenUsage());
        }
        return AgentResult.builder()
                .callId(sseAskParam.getModelProperties().getCallId())
                .answer(chatResponse.aiMessage().text())
                .thinking(chatResponse.aiMessage().thinking())
                .reasoningEffort(chatRequestParams.getReasoningEffort())
                .inputTokens(inputTokens)
                .outputTokens(outputTokens)
                .reasoningTokens(reasoningTokens)
                .retrievalCount(retrievalCount)
                .memoryWindowMaxTokens(chatRequestParams.getMemoryWindowMaxTokens())
                .build();
        } finally {
            turnLease.close();
        }
    }

    /**
     * 工作流 Agent 节点的 LLM 消耗计入发起用户日成本：节点跑在工作流 uuid 下、
     * 该 uuid 的 token 缓存没有任何聚合方读取，若不在此处直接入账则永久漏账；
     * 入账失败只记日志，不回滚已生成的节点回答（与 WorkflowUtil 入账语义一致）
     * <p>
     * Charge the workflow agent node's LLM consumption to the initiating user's
     * daily cost: the node runs under a workflow uuid whose token cache is never
     * read by any aggregator, so skipping the charge here leaks the cost
     * permanently; a ledger failure only logs and never rolls back the generated
     * node output (same semantics as the WorkflowUtil accounting).
     */
    void appendLlmCostToUserSafely(User user, AbstractLLMService llmService, TokenUsage tokenUsage) {
        if (null == tokenUsage) {
            return;
        }
        Integer totalTokens = tokenUsage.totalTokenCount();
        int tokens = null != totalTokens ? totalTokens
                : (null != tokenUsage.inputTokenCount() ? tokenUsage.inputTokenCount() : 0)
                        + (null != tokenUsage.outputTokenCount() ? tokenUsage.outputTokenCount() : 0);
        try {
            boolean isFree = null != llmService && null != llmService.getAiModel()
                    && Boolean.TRUE.equals(llmService.getAiModel().getIsFree());
            SpringUtil.getBean(UserDayCostService.class).appendCostToUser(user, tokens, isFree);
        } catch (Exception e) {
            log.error("Failed to append workflow agent LLM cost, characterUuid:{}", user.getUuid(), e);
        }
    }

    Character findOwnedCharacter(AgentRequest request, User user) {
        Character character = characterMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Character>()
                        .eq(Character::getUuid, request.getCharacterUuid())
                        .eq(Character::getUserId, user.getId())
                        );
        if (character == null) {
            throw new BaseException(A_CHARACTER_NOT_FOUND);
        }
        return character;
    }

    String resolveMemoryId(AgentRequest request, User user, Character character) {
        String memoryId = request.getMemoryId();
        if (StringUtils.isNotBlank(request.getConversationUuid())) {
            Conversation conversation = conversationService.getOwnedOrThrow(user.getId(), request.getConversationUuid());
            if (!character.getId().equals(conversation.getCharacterId())) {
                throw new BaseException(A_CONVERSATION_CHARACTER_MISMATCH);
            }
            memoryId = shortTermMemoryKeyResolver.forConversation(conversation.getUuid());
        }
        return memoryId;
    }
}
