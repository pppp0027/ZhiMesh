package com.pppp.zhimesh.common.platform.llm;
import com.pppp.zhimesh.platform.languagemodel.CommonModelService;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.platform.util.LocalCache;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.common.platform.vo.TtsJobInfo;
import com.pppp.zhimesh.common.platform.vo.TtsSetting;
import com.pppp.zhimesh.kernel.util.JsonUtil;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.util.TriConsumer;
import com.pppp.zhimesh.common.platform.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.LoopControlState;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.platform.service.ModelHealthService;

import dev.langchain4j.data.message.*;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.LLM_MAX_INPUT_TOKENS_DEFAULT;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_LLM_SERVICE_DISABLED;

@Slf4j
public abstract class AbstractLLMService extends CommonModelService {

    protected volatile StringRedisTemplate stringRedisTemplate;

    //User#uuid => ttsJobInfo
    private final Cache<String, TtsJobInfo> ttsJobCache;

    /**
     * 工具循环的单轮执行层：一轮请求解析/协作分派/熔断/护栏/轨迹都收敛在
     * {@link ToolRoundExecutor}，流式与阻塞两条循环只保留骨架（深度递归、轮数
     * 上限收尾、挂起检查点合成）
     * <p>
     * The per-round execution layer of the tool loop: request parsing,
     * collaborative dispatch, the breaker, guardrails, and traces all live in
     * {@link ToolRoundExecutor}; the streaming and blocking loops keep only
     * the skeleton (depth recursion, iteration-cap wrap-up, suspension
     * checkpoint synthesis).
     */
    private final ToolRoundExecutor toolRoundExecutor = new ToolRoundExecutor();

    private final LlmToolAssembler toolAssembler = new LlmToolAssembler(toolRoundExecutor);

    private final LlmChatRequestAssembler requestAssembler = new LlmChatRequestAssembler();

    private final LlmDataQueryFastPathExecutor dataQueryFastPathExecutor = new LlmDataQueryFastPathExecutor(toolRoundExecutor);

    private final LlmLoopControlCoordinator loopControlCoordinator = new LlmLoopControlCoordinator(toolRoundExecutor);

    private final LlmSuspensionHandler suspensionHandler = new LlmSuspensionHandler();

    private final LlmStreamingLoopExecutor streamingLoopExecutor = new LlmStreamingLoopExecutor(
            toolRoundExecutor, toolAssembler, requestAssembler,
            dataQueryFastPathExecutor, loopControlCoordinator, suspensionHandler);

    /**
     * 挂起次数达上限（zhimesh.agent.max-suspensions）时回给模型的引导文本：不挂起，
     * 模型基于已有信息直接作答（无限追问防护）
     * <p>
     * Guidance text returned to the model once the suspension cap
     * (zhimesh.agent.max-suspensions) is hit: no further suspension, the model
     * answers directly from what it already gathered (infinite-asking guard).
     */
    public static final String SUSPENSION_LIMIT_REACHED_TEXT = "已达追问上限，请基于已有信息直接回答";

    /**
     * 本请求未接线挂起回调（无 ToolContext.suspensionSink，如 blocking 路径误注册协作类
     * 工具）时回给模型的引导文本
     * <p>
     * Guidance text for the model when this request has no suspension sink
     * wired on ToolContext (e.g. a collaborative tool mistakenly registered on
     * the blocking path).
     */
    public static final String SUSPENSION_UNSUPPORTED_TEXT = "当前会话不支持挂起提问，请基于已有信息直接回答";

    @Getter
    private final TtsSetting ttsSetting;

    protected AbstractLLMService(AiModel aiModel, ModelPlatform modelPlatform) {
        super(aiModel, modelPlatform);

        initMaxInputTokens();
        ttsSetting = JsonUtil.fromJson(LocalCache.CONFIGS.get(ZhiMeshConstant.SysConfigKey.TTS_SETTING), TtsSetting.class);
        if (null == ttsSetting) {
            log.error("TTS configuration not found, please check adi_sys_config for tts_setting entry");
            throw new BaseException(ErrorEnum.B_TTS_SETTING_NOT_FOUND);
        }

        ttsJobCache = CacheBuilder.newBuilder().expireAfterWrite(10, TimeUnit.MINUTES).build();
    }

    private void initMaxInputTokens() {
        if (this.aiModel.getMaxInputTokens() < 1) {
            this.aiModel.setMaxInputTokens(LLM_MAX_INPUT_TOKENS_DEFAULT);
        }
    }

    public StringRedisTemplate getStringRedisTemplate() {
        if (null == this.stringRedisTemplate) {
            this.stringRedisTemplate = SpringUtil.getBean(StringRedisTemplate.class);
        }
        return this.stringRedisTemplate;
    }

    public AbstractLLMService setProxyAddress(InetSocketAddress proxyAddress) {
        this.proxyAddress = proxyAddress;
        return this;
    }

    /**
     * 检测该service是否可用（不可用的情况通常是没有配置key）
     * Check if this service is enabled (usually disabled when API key is not configured)
     *
     * @return
     */
    public abstract boolean isEnabled();

    /** Whether this provider adapter actually forwards the web-search flag. */
    public boolean supportsWebSearch() {
        return false;
    }

    protected boolean checkBeforeChat(SseAskParam params) {
        return true;
    }

    public ChatModel buildChatLLM(ChatModelBuilderProperties properties) {
        ChatModelBuilderProperties tmpProperties = properties;
        if (null == properties) {
            tmpProperties = new ChatModelBuilderProperties();
            tmpProperties.setTemperature(0.7);
            log.info("llmBuilderProperties is null, set default temperature:{}", tmpProperties.getTemperature());
        }
        if (null == tmpProperties.getTemperature() || tmpProperties.getTemperature() <= 0 || tmpProperties.getTemperature() > 1) {
            tmpProperties.setTemperature(0.7);
            log.info("llmBuilderProperties temperature is invalid, set default temperature:{}", tmpProperties.getTemperature());
        }
        return doBuildChatModel(tmpProperties);
    }

    /**
     * Record a user-facing LLM invocation failure so that the model can be
     * marked UNHEALTHY after consecutive failures.
     */
    void recordInvocationFailure(Throwable error) {
        try {
            ModelHealthService healthService = SpringUtil.getBean(ModelHealthService.class);
            String reason = error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
            healthService.recordFailure(platform.getName(), aiModel.getName(), reason);
        } catch (Exception ignored) {
            // ModelHealthService may not be available (e.g. during startup)
        }
    }

    /**
     * Clear stale health failures as soon as a real invocation succeeds.
     */
    void recordInvocationSuccess() {
        try {
            SpringUtil.getBean(ModelHealthService.class).recordSuccess(platform.getName(), aiModel.getName());
        } catch (Exception ignored) {
            // ModelHealthService may not be available (e.g. during startup)
        }
    }

    boolean isGatewayQuotaRejection(Throwable error) {
        if (!"argusgate".equals(aiModel.getPlatform())
                || !StringUtils.contains(error.getMessage(), "LLM_QUOTA_EXCEEDED")) {
            return false;
        }
        var body = JsonUtil.toJsonNode(error.getMessage());
        return body != null && "LLM_QUOTA_EXCEEDED".equals(body.at("/error/code").asText());
    }

    protected abstract ChatModel doBuildChatModel(ChatModelBuilderProperties properties);

    public abstract StreamingChatModel buildStreamingChatModel(ChatModelBuilderProperties properties);

    protected abstract LLMException parseError(Object error);

    public abstract TokenCountEstimator getTokenEstimator();

    /**
     * 普通聊天，将原始的用户问题及历史消息发送给AI
     * Normal chat, send raw user question and history messages to AI
     *
     * @param params   请求参数 / Request parameters
     * @param consumer 响应结果回调 / Response result callback
     */
    public void streamingChat(SseAskParam params, TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta> consumer) {
        if (!isEnabled()) {
            log.error("llm service is disabled");
            throw new BaseException(B_LLM_SERVICE_DISABLED);
        }
        if (!checkBeforeChat(params)) {
            log.error("Chat parameter validation failed");
            throw new BaseException(A_PARAMS_ERROR);
        }
        streamingLoopExecutor.streamingChat(this, params, consumer);
    }

    void executeStreamingLoop(InnerStreamChatParam params) {
        streamingLoopExecutor.executeLoop(this, params);
    }

    public ChatResponse chat(SseAskParam params) {
        if (!isEnabled()) {
            log.error("llm service is disabled");
            throw new BaseException(B_LLM_SERVICE_DISABLED);
        }
        if (!checkBeforeChat(params)) {
            log.error("Chat parameter validation failed");
            throw new BaseException(A_PARAMS_ERROR);
        }

        ChatModelRequest chatModelRequest = params.getHttpRequestParams();
        ChatModelBuilderProperties modelProperties = params.getModelProperties();
        ChatModel chatModel = buildChatLLM(modelProperties);
        LlmLoopControlCoordinator.BlockingLoopControlAssembly assembly =
                loopControlCoordinator.createBlockingChatRequest(this, chatModelRequest, toolAssembler, requestAssembler);
        ChatRequest chatRequest = assembly.chatRequest();

        try {
            ChatResponse chatResponse = chatModel.chat(chatRequest);
            if (chatResponse.aiMessage().hasToolExecutionRequests()) {
                ChatResponse finalResponse = innerChat(params.getUuid(), chatModel, chatModelRequest, chatRequest,
                        requestAssembler.createToolContext(params.getUser(), chatModelRequest), assembly.loopControlState());
                recordInvocationSuccess();
                return finalResponse;
            }

            if (null != assembly.loopControlState()) {
                ToolContext toolContext = requestAssembler.createToolContext(params.getUser(), chatModelRequest);
                ChatResponse converged = loopControlCoordinator.convergeBlockingFinalAnswer(
                        params.getUuid(), chatModel, chatRequest, toolContext,
                        assembly.loopControlState(), 0, chatResponse, this::cacheTokenUsage,
                        (nextReq, nextDepth) -> innerChatWithDepth(params.getUuid(), chatModel, chatModelRequest,
                                nextReq, toolContext, nextDepth, assembly.loopControlState()));
                if (null != converged) {
                    recordInvocationSuccess();
                    return converged;
                }
            }

            cacheTokenUsage(params.getUuid(), chatResponse);
            recordInvocationSuccess();
            return chatResponse;
        } catch (Exception e) {
            recordInvocationFailure(e);
            throw e;
        }
    }

    /**
     * 程序内部调用的聊天方法，通常用于处理工具调用等复杂逻辑
     * Internal chat method, typically used for handling complex logic such as tool calls
     *
     * @param uuid                   唯一标识 / Unique identifier
     * @param chatModel              聊天模型 / Chat model
     * @param chatModelRequest 聊天模型参数 / Chat model parameters
     * @param chatRequest            聊天请求 / Chat request
     * @param toolContext            请求级工具上下文 / Request-scoped tool context
     * @param loopControlState       循环控制层请求级状态（未生效为 null）/ Request-scoped
     *                               loop-control state (null when not engaged)
     * @return ChatResponse 聊天响应 / Chat response
     */
    private ChatResponse innerChat(String uuid, ChatModel chatModel, ChatModelRequest chatModelRequest, ChatRequest chatRequest, ToolContext toolContext, LoopControlState loopControlState) {
        return innerChatWithDepth(uuid, chatModel, chatModelRequest, chatRequest, toolContext, 0, loopControlState);
    }

    /**
     * 六参签名保留（无循环控制状态的等价入口）：存量反射调用方（token 记账、阻塞收尾
     * 等单测）按六参定位方法，语义 = loopControlState 传 null
     * <p>
     * The six-arg signature kept (the equivalent entry without loop-control
     * state): existing reflection callers (token accounting, blocking wrap-up
     * and other unit tests) resolve the method by six args; semantics =
     * loopControlState passed as null.
     */
    private ChatResponse innerChatWithDepth(String uuid, ChatModel chatModel, ChatModelRequest chatModelRequest, ChatRequest chatRequest, ToolContext toolContext, int depth) {
        return innerChatWithDepth(uuid, chatModel, chatModelRequest, chatRequest, toolContext, depth, null);
    }

    private ChatResponse innerChatWithDepth(String uuid, ChatModel chatModel, ChatModelRequest chatModelRequest, ChatRequest chatRequest, ToolContext toolContext, int depth, LoopControlState loopControlState) {
        int maxToolIterations = toolRoundExecutor.resolveAgentSettings().getMaxToolIterations();
        try {
            if (depth >= maxToolIterations) {
                // 达到迭代上限的优雅收尾，镜像流式路径 innerStreamingChat 的收尾轮：不再抛
                // B_LLM_SERVICE_DISABLED（"迭代上限"被误报成"服务禁用"的语义错位），而是剥掉
                // 工具规格并追加指令，让模型基于已获取的信息直接作答
                // Graceful exhaustion at the iteration cap, mirroring the wrap-up round
                // of the streaming path innerStreamingChat: instead of throwing
                // B_LLM_SERVICE_DISABLED (the mismatch of reporting an iteration cap
                // as a disabled service), strip tool specifications and append an
                // instruction so the model answers directly from what it gathered
                log.warn("Tool call depth reached {} — forcing one tool-less wrap-up round", maxToolIterations);
                // 阻塞路径没有 SSE 通道（拿不到 sseUuid，SseManager.sendToolCall 对 null
                // uuid 自行短路），因此不发前端截断标注事件，
                // 截断标注只落进轨迹供 META 合并与历史回放使用
                // The blocking path has no SSE channel (no sseUuid is available;
                // SseManager.sendToolCall short-circuits on a null uuid), so no
                // frontend truncation event is emitted; the marker
                // goes into the trace only, for META merge and history replay
                if (null != toolContext && null != toolContext.getToolTraces()) {
                    List<ToolCallTrace> traces = toolContext.getToolTraces();
                    traces.add(ToolCallTrace.builder()
                            .seq(traces.size())
                            .toolName(LlmStreamingLoopExecutor.TOOL_LIMIT_MARKER_NAME)
                            .resultSummary("已达到工具调用上限，基于已获取的信息直接作答")
                            .durationMs(0L)
                            .success(false)
                            .build());
                }
                List<ChatMessage> wrapUpMessages = new ArrayList<>(chatRequest.messages());
                wrapUpMessages.add(UserMessage.from(LlmStreamingLoopExecutor.TOOL_LIMIT_REACHED_INSTRUCTION));
                ChatResponse wrapUpResponse = chatModel.chat(ChatRequest.builder()
                        .messages(wrapUpMessages)
                        .parameters(LlmChatRequestAssembler.withoutToolSpecifications(chatRequest.parameters()))
                        .build());
                // 收尾轮是一次真实的模型调用，token 与其余各轮一样恰好记录一次
                // The wrap-up round is a real model call; its tokens are recorded
                // exactly once like every other round
                cacheTokenUsage(uuid, wrapUpResponse);
                if (wrapUpResponse.aiMessage().hasToolExecutionRequests()) {
                    // 收尾轮（请求已无工具规格）仍产生工具请求：提供商级异常，按错误终止，绝不无限循环
                    // The wrap-up round (whose request carries no tool specs) still
                    // produced tool requests: a provider-level anomaly, terminate as
                    // an error and never loop
                    log.error("Tool-less wrap-up round still requested tools, terminating execution");
                    throw new BaseException(ErrorEnum.B_TOOL_CALL_LIMIT_EXCEEDED);
                }
                // T4 观测：收尾轮跳过一切循环控制动作，仍打 AGENTIC_LOOP_STATS（每问一行）
                // T4 observability: the wrap-up round skips every loop-control
                // action yet still prints AGENTIC_LOOP_STATS (one line per question)
                if (null != loopControlState) {
                    loopControlCoordinator.logAgenticLoopStats(loopControlState, depth);
                }
                return wrapUpResponse;
            }
            ChatResponse chatResponse = chatModel.chat(chatRequest);
            AiMessage responseAiMessage = chatResponse.aiMessage();
            if (responseAiMessage.hasToolExecutionRequests()) {
                Map<String, ToolExecutor> toolExecutorMap = toolAssembler.discoverRequestTools(chatModelRequest);
                List<ToolExecutionResultMessage> toolExecutionMessages = toolRoundExecutor
                        .executeToolRound(responseAiMessage, toolExecutorMap, toolContext, null).resultMessages();

                AiMessage aiMessage = AiMessage.aiMessage(responseAiMessage.toolExecutionRequests());
                List<ChatMessage> messages = new ArrayList<>(chatRequest.messages());
                messages.add(aiMessage);
                messages.addAll(toolExecutionMessages);

                cacheTokenUsage(uuid, chatResponse);

                return innerChatWithDepth(uuid, chatModel, chatModelRequest, ChatRequest.builder()
                        .messages(messages)
                        .parameters(chatRequest.parameters())
                        .build(), toolContext, depth + 1, loopControlState);
            }
            // T4 阻塞终答收敛（site 2，流式 else 分支的另一镜像点）：nudge/Tier1 续环
            // 发生时本响应的 token 已由 convergeBlockingFinalAnswer 恰好入账一次，直接
            // 返回续环响应；未收敛才走原入账+返回
            // T4 blocking final-answer convergence (site 2, the other mirror of
            // the streaming else branch): on a nudge/Tier1 loop this response's
            // tokens were already recorded exactly once by
            // convergeBlockingFinalAnswer — return the continued response;
            // otherwise the original settle-and-return runs
            ChatResponse converged = loopControlCoordinator.convergeBlockingFinalAnswer(
                    uuid, chatModel, chatRequest, toolContext, loopControlState, depth, chatResponse,
                    this::cacheTokenUsage,
                    (nextReq, nextDepth) -> innerChatWithDepth(uuid, chatModel, chatModelRequest,
                            nextReq, toolContext, nextDepth, loopControlState));
            if (null != converged) {
                return converged;
            }
            cacheTokenUsage(uuid, chatResponse);
            return chatResponse;
        } finally {
            if (depth == 0) {
                toolAssembler.closeMcpClients(chatModelRequest.getMcpClients());
            }
        }
    }

    /**
     * 缓存token使用情况
     * Cache token usage
     *
     * @param uuid         唯一标识 / Unique identifier
     * @param chatResponse 聊天响应 / Chat response
     */
    private void cacheTokenUsage(String uuid, ChatResponse chatResponse) {
        int inputTokenCount = chatResponse.metadata().tokenUsage().inputTokenCount();
        int outputTokenCount = chatResponse.metadata().tokenUsage().outputTokenCount();
        log.info("ChatModel token cost,uuid:{},inputTokenCount:{},outputTokenCount:{}", uuid, inputTokenCount, outputTokenCount);
        LLMTokenUtil.cacheTokenUsage(getStringRedisTemplate(), uuid, chatResponse.metadata().tokenUsage());
    }

    public TokenCountEstimator resolveTokenCountEstimator() {
        return requestAssembler.resolveTokenCountEstimator(this);
    }

    protected ChatRequestParameters doCreateChatRequestParameters(ChatRequestParameters defaultParameters, Map<String, Object> customParameters) {
        return defaultParameters;
    }

    /**
     * 将收到的内容转换成音频
     * 条件：系统设置了tts为服务端转换 && 答案类型为音频
     * Convert received content to audio
     * Condition: System TTS is set to server-side conversion && answer type is audio
     *
     * @param params          内部迭代方法入参 / Internal iteration method input
     * @param partialResponse 文本内容 / Text content
     */
    private void ttsOnPartialMessage(InnerStreamChatParam params, String partialResponse) {
        TtsJobInfo jobInfo = ttsJobCache.getIfPresent(params.getUser().getUuid());
        if (null != jobInfo && null != jobInfo.getTtsModelContext()
            && ZhiMeshConstant.TtsConstant.SYNTHESIZER_SERVER.equals(ttsSetting.getSynthesizerSide())
            && params.getAnswerContentType() == ZhiMeshConstant.CharacterConstant.ANSWER_CONTENT_TYPE_AUDIO) {
            jobInfo.getTtsModelContext().processPartialText(jobInfo.getJobId(), partialResponse);
        }
    }

    private TtsJobInfo ttsOnComplete(InnerStreamChatParam params) {
        TtsJobInfo jobInfo = ttsJobCache.getIfPresent(params.getUser().getUuid());
        if (null != jobInfo && null != jobInfo.getTtsModelContext()) {
            // complete() 内部会阻塞至 TTS 异步回调结束（最多 30s），保证 jobInfo.filePath 已被回填。
            // 详见 AbstractTtsModelService#complete 的模板方法实现。
            // <p>
            // complete() blocks until the TTS async callback finishes (up to 30s), guaranteeing that
            // jobInfo.filePath has been populated. See the template method in AbstractTtsModelService#complete.
            jobInfo.getTtsModelContext().complete(jobInfo.getJobId());
        }
        //Remove job info
        ttsJobCache.invalidate(params.getUser().getUuid());
        return jobInfo;
    }
}
