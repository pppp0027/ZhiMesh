package com.pppp.zhimesh.common.platform.llm;

import com.pppp.zhimesh.common.chat.helper.ImageUtil;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTokenBudget;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryWindow;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.languagemodel.TokenEstimatorFactory;
import com.pppp.zhimesh.platform.languagemodel.TokenEstimatorThreadLocal;
import com.pppp.zhimesh.platform.util.SpringUtil;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.CustomChatRequestParameterKeys.ENABLE_THINKING;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.CustomChatRequestParameterKeys.ENABLE_WEB_SEARCH;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.CustomChatRequestParameterKeys.REASONING_EFFORT;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RESPONSE_FORMAT_TYPE_JSON_OBJECT;

/**
 * LLM 请求与短期记忆窗口装配器：负责构造 {@link ChatRequest}、管理短期记忆
 * 滑动窗口与 token 预算计算、解析 {@link TokenCountEstimator}、装配挂起恢复消息链
 * 以及构造请求级 {@link ToolContext}。
 * <p>
 * LLM request and short-term memory window assembler: builds {@link ChatRequest},
 * manages the short-term memory sliding window and token budgeting, resolves
 * {@link TokenCountEstimator}, handles checkpoint-resumed message chains, and
 * creates request-scoped {@link ToolContext}.
 */
@Slf4j
final class LlmChatRequestAssembler {

    /**
     * 构造与 original 参数等价但不携带任何工具规格的 ChatRequestParameters。
     * LC4J 的 {@code overrideWith} 对空集合按未设置处理，因此显式逐字段拷贝、
     * 唯独不设 toolSpecifications。
     */
    static ChatRequestParameters withoutToolSpecifications(ChatRequestParameters original) {
        if (null == original) {
            return null;
        }
        if (original instanceof OpenAiChatRequestParameters openAi) {
            return OpenAiChatRequestParameters.builder()
                    .modelName(openAi.modelName())
                    .temperature(openAi.temperature())
                    .topP(openAi.topP())
                    .topK(openAi.topK())
                    .frequencyPenalty(openAi.frequencyPenalty())
                    .presencePenalty(openAi.presencePenalty())
                    .maxOutputTokens(openAi.maxOutputTokens())
                    .stopSequences(openAi.stopSequences())
                    .responseFormat(openAi.responseFormat())
                    .maxCompletionTokens(openAi.maxCompletionTokens())
                    .logitBias(openAi.logitBias())
                    .parallelToolCalls(openAi.parallelToolCalls())
                    .seed(openAi.seed())
                    .user(openAi.user())
                    .store(openAi.store())
                    .metadata(openAi.metadata())
                    .serviceTier(openAi.serviceTier())
                    .reasoningEffort(openAi.reasoningEffort())
                    .logprobs(openAi.logprobs())
                    .topLogprobs(openAi.topLogprobs())
                    .customParameters(openAi.customParameters())
                    .build();
        }
        return ChatRequestParameters.builder()
                .modelName(original.modelName())
                .temperature(original.temperature())
                .topP(original.topP())
                .topK(original.topK())
                .frequencyPenalty(original.frequencyPenalty())
                .presencePenalty(original.presencePenalty())
                .maxOutputTokens(original.maxOutputTokens())
                .stopSequences(original.stopSequences())
                .responseFormat(original.responseFormat())
                .build();
    }

    ChatRequest createChatRequest(AbstractLLMService service,
                                  ChatModelRequest httpRequestParams,
                                  Collection<ToolSpecification> toolSpecifications) {
        AiModel aiModel = service.getAiModel();
        log.info("sseChat,messageId:{}", httpRequestParams.getMemoryId());
        List<ChatMessage> chatMessages;
        if (null != httpRequestParams.getResumedMessages()) {
            if (StringUtils.isNotBlank(httpRequestParams.getMemoryId())
                    && null == httpRequestParams.getMemoryWindowMaxTokens()) {
                httpRequestParams.setMemoryWindowMaxTokens(calculateShortTermMemoryBudget(
                        aiModel, httpRequestParams, toolSpecifications, resolveTokenCountEstimator(service))
                        .messageWindowTokens());
            }
            chatMessages = httpRequestParams.getResumedMessages();
        } else {
            chatMessages = createChatMessages(service, httpRequestParams, toolSpecifications);
        }

        DefaultChatRequestParameters.Builder<?> builder = ChatRequestParameters.builder();
        builder.toolSpecifications(new ArrayList<>(toolSpecifications));

        String responseFormat = httpRequestParams.getResponseFormat();
        log.info("Response format:{}", responseFormat);
        if (StringUtils.isNotBlank(responseFormat)) {
            if ("text".equalsIgnoreCase(responseFormat) || aiModel.supportsStructuredOutput(responseFormat)) {
                builder.responseFormat(RESPONSE_FORMAT_TYPE_JSON_OBJECT.equals(responseFormat)
                        ? ResponseFormat.JSON : ResponseFormat.TEXT);
            } else {
                log.warn("Current model does not support JSON response format (check ai_model.capabilities.structured_output), model name: {}, supported formats: {}",
                        aiModel.getName(), aiModel.getEffectiveCapabilities().getStructuredOutput());
            }
        }

        Map<String, Object> customParameters = new HashMap<>();
        if (null != httpRequestParams.getReturnThinking()) {
            customParameters.put(ENABLE_THINKING, httpRequestParams.getReturnThinking());
        }
        if (StringUtils.isNotBlank(httpRequestParams.getWireReasoningEffort())) {
            customParameters.put(REASONING_EFFORT, httpRequestParams.getWireReasoningEffort());
        }
        if (null != httpRequestParams.getEnableWebSearch()) {
            customParameters.put(ENABLE_WEB_SEARCH, httpRequestParams.getEnableWebSearch());
        }
        ChatRequestParameters parameters = service.doCreateChatRequestParameters(builder.build(), customParameters);

        return ChatRequest.builder()
                .messages(chatMessages)
                .parameters(parameters)
                .build();
    }

    TokenCountEstimator resolveTokenCountEstimator(AbstractLLMService service) {
        String tokenEstimatorName = TokenEstimatorThreadLocal.getTokenEstimator();
        if (StringUtils.isBlank(tokenEstimatorName) && null != service.getTokenEstimator()) {
            return service.getTokenEstimator();
        }
        return TokenEstimatorFactory.create(tokenEstimatorName);
    }

    ToolContext createToolContext(User user, ChatModelRequest chatModelRequest) {
        return ToolContext.builder()
                .user(user)
                .memoryId(chatModelRequest.getMemoryId())
                .toolTraces(new ArrayList<>())
                .build();
    }

    private List<ChatMessage> createChatMessages(AbstractLLMService service,
                                                 ChatModelRequest chatModelRequest,
                                                 Collection<ToolSpecification> toolSpecifications) {
        String memoryId = chatModelRequest.getMemoryId();
        List<Content> userContents = new ArrayList<>();
        userContents.add(TextContent.from(chatModelRequest.getUserMessage()));
        List<ChatMessage> chatMessages = new ArrayList<>();
        if (StringUtils.isNotBlank(memoryId)) {
            TokenCountEstimator tokenCountEstimator = resolveTokenCountEstimator(service);
            ShortTermMemoryTokenBudget tokenBudget = calculateShortTermMemoryBudget(
                    service.getAiModel(), chatModelRequest, toolSpecifications, tokenCountEstimator);
            chatModelRequest.setMemoryWindowMaxTokens(tokenBudget.messageWindowTokens());

            ShortTermMemoryService shortTermMemoryService = SpringUtil.getBean(ShortTermMemoryService.class);

            // 处理重复的 UserMessage（上轮重试/挂起遗留的待答消息）：整表一次读出裁掉尾部，至多一次整表写回
            List<ChatMessage> existingMessages = shortTermMemoryService.getMessages(memoryId);
            if (!existingMessages.isEmpty()
                    && existingMessages.get(existingMessages.size() - 1) instanceof UserMessage) {
                shortTermMemoryService.updateMessages(memoryId,
                        existingMessages.subList(0, existingMessages.size() - 1));
            }

            TokenWindowChatMemory memory = ShortTermMemoryWindow.open(
                    shortTermMemoryService, memoryId,
                    tokenBudget.messageWindowTokens(), tokenCountEstimator);
            if (StringUtils.isNotBlank(chatModelRequest.getSystemMessage())) {
                memory.add(SystemMessage.from(chatModelRequest.getSystemMessage()));
            }
            memory.add(UserMessage.from(userContents));

            List<ChatMessage> requestMemoryMessages = List.copyOf(memory.messages());
            chatMessages.addAll(requestMemoryMessages);

            // Retrieval evidence is request-scoped. Keep it in the model snapshot,
            // but persist only the original user text in Redis short-term memory.
            if (StringUtils.isNotBlank(chatModelRequest.getShortTermMemoryUserMessage())) {
                ShortTermMemoryWindow.persistRawUserMessage(
                        shortTermMemoryService,
                        memoryId,
                        requestMemoryMessages,
                        UserMessage.from(chatModelRequest.getShortTermMemoryUserMessage()));
            }

            List<Content> imageContents = ImageUtil.urlsToImageContent(chatModelRequest.getImageUrls());
            if (CollectionUtils.isNotEmpty(imageContents)) {
                int lastIndex = chatMessages.size() - 1;
                UserMessage lastMessage = (UserMessage) chatMessages.get(lastIndex);
                chatMessages.remove(lastIndex);
                List<Content> userMessage = new ArrayList<>();
                userMessage.addAll(lastMessage.contents());
                userMessage.addAll(imageContents);
                chatMessages.add(UserMessage.from(userMessage));
            }
            return chatMessages;
        } else {
            if (StringUtils.isNotBlank(chatModelRequest.getSystemMessage())) {
                chatMessages.add(SystemMessage.from(chatModelRequest.getSystemMessage()));
            }
            List<Content> imageContents = ImageUtil.urlsToImageContent(chatModelRequest.getImageUrls());
            if (CollectionUtils.isNotEmpty(imageContents)) {
                userContents.addAll(imageContents);
            }
            chatMessages.add(UserMessage.from(userContents));
        }
        return chatMessages;
    }

    private ShortTermMemoryTokenBudget calculateShortTermMemoryBudget(
            AiModel aiModel,
            ChatModelRequest chatModelRequest,
            Collection<ToolSpecification> toolSpecifications,
            TokenCountEstimator tokenCountEstimator) {
        List<ChatMessage> fixedMessages = new ArrayList<>();
        if (StringUtils.isNotBlank(chatModelRequest.getSystemMessage())) {
            fixedMessages.add(SystemMessage.from(chatModelRequest.getSystemMessage()));
        }
        fixedMessages.add(UserMessage.from(chatModelRequest.getUserMessage()));
        int fixedMessageTokens = tokenCountEstimator.estimateTokenCountInMessages(fixedMessages);
        int toolTokens = toolSpecifications.stream()
                .mapToInt(tool -> tokenCountEstimator.estimateTokenCountInText(tool.toJson()))
                .sum();

        ZhiMeshProperties.Conversation settings = SpringUtil.getBean(ZhiMeshProperties.class).getConversation();
        ShortTermMemoryTokenBudget budget = ShortTermMemoryTokenBudget.calculate(
                aiModel.getContextWindow(),
                settings.getShortMemoryMaxHistoryTokens(),
                fixedMessageTokens,
                toolTokens,
                settings.getShortMemoryReservedOutputTokens(),
                settings.getShortMemorySafetyRatio());
        if (budget.overcommitted()) {
            log.warn("Short-term memory fixed input exceeds reserved model budget, model:{}, fixedTokens:{}, "
                            + "toolTokens:{}, outputReserve:{}, safetyTokens:{}, messageWindow:{}",
                    aiModel.getName(), budget.fixedMessageTokens(), budget.toolTokens(),
                    budget.reservedOutputTokens(), budget.safetyTokens(), budget.messageWindowTokens());
        } else {
            log.debug("Short-term memory budget, model:{}, messageWindow:{}, history:{}, fixed:{}, tools:{}",
                    aiModel.getName(), budget.messageWindowTokens(), budget.historyTokens(),
                    budget.fixedMessageTokens(), budget.toolTokens());
        }
        return budget;
    }
}
