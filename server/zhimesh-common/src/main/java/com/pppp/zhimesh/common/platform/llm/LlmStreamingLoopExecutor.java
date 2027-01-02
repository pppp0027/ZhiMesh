package com.pppp.zhimesh.common.platform.llm;

import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.common.platform.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SuspensionSignal;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.TriConsumer;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 流式 LLM 多轮调用执行器：负责流式请求装配串联（工具发现/清单注入/快路径/循环控制指令）、
 * 多轮工具递归骨架、迭代上限无工具优雅收尾、SSE 断开取消与 {@link TraceContext} 透传、
 * 中间轮 token 缓存、协作挂起交接以及终态结算与 MCP 资源回收。
 * <p>
 * Streaming LLM multi-round loop executor: wires the streaming request
 * pipeline (tool discovery, manifest injection, fast path, loop-control
 * directives), drives recursive tool rounds, graceful wrap-up at iteration
 * cap, SSE forwarding/cancellation with {@link TraceContext} propagation,
 * per-round token caching, suspension handoff, and terminal settlement.
 */
@Slf4j
final class LlmStreamingLoopExecutor {

    /**
     * 工具循环达上限后注入的收尾指令：告知模型不得再调用工具，直接基于已获取信息作答。
     */
    static final String TOOL_LIMIT_REACHED_INSTRUCTION =
            "[系统提示] 工具调用次数已达上限，请不要再调用任何工具，直接基于以上已获取的信息生成最终回答。";

    /**
     * 循环截断在前端步骤条与轨迹中的标注事件名。
     */
    static final String TOOL_LIMIT_MARKER_NAME = "loop_limit_reached";

    private final ToolRoundExecutor toolRoundExecutor;
    private final LlmToolAssembler toolAssembler;
    private final LlmChatRequestAssembler requestAssembler;
    private final LlmDataQueryFastPathExecutor dataQueryFastPathExecutor;
    private final LlmLoopControlCoordinator loopControlCoordinator;
    private final LlmSuspensionHandler suspensionHandler;

    LlmStreamingLoopExecutor(ToolRoundExecutor toolRoundExecutor,
                             LlmToolAssembler toolAssembler,
                             LlmChatRequestAssembler requestAssembler,
                             LlmDataQueryFastPathExecutor dataQueryFastPathExecutor,
                             LlmLoopControlCoordinator loopControlCoordinator,
                             LlmSuspensionHandler suspensionHandler) {
        this.toolRoundExecutor = Objects.requireNonNull(toolRoundExecutor, "toolRoundExecutor");
        this.toolAssembler = Objects.requireNonNull(toolAssembler, "toolAssembler");
        this.requestAssembler = Objects.requireNonNull(requestAssembler, "requestAssembler");
        this.dataQueryFastPathExecutor = Objects.requireNonNull(dataQueryFastPathExecutor, "dataQueryFastPathExecutor");
        this.loopControlCoordinator = Objects.requireNonNull(loopControlCoordinator, "loopControlCoordinator");
        this.suspensionHandler = Objects.requireNonNull(suspensionHandler, "suspensionHandler");
    }

    void streamingChat(AbstractLLMService service,
                       SseAskParam params,
                       TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta> consumer) {
        ChatModelRequest httpRequestParams = params.getHttpRequestParams();
        ChatModelBuilderProperties modelProperties = params.getModelProperties();
        log.info("sseChat,messageId:{}", httpRequestParams.getMemoryId());

        Map<String, ToolExecutor> requestTools = toolAssembler.discoverRequestTools(httpRequestParams);
        ChatRequest chatRequest = toolAssembler.injectToolManifest(httpRequestParams, requestTools,
                requestAssembler.createChatRequest(service, httpRequestParams,
                        toolAssembler.toolSpecifications(requestTools)));
        StreamingChatModel streamingChatModel = service.buildStreamingChatModel(modelProperties);
        InnerStreamChatParam innerStreamChatParam = InnerStreamChatParam.builder()
                .uuid(params.getUuid())
                .user(params.getUser())
                .streamingChatModel(streamingChatModel)
                .chatRequest(chatRequest)
                .sseUuid(params.getSseUuid())
                .mcpClients(httpRequestParams.getMcpClients())
                .toolExecutorMap(requestTools)
                .toolContext(null != params.getToolContext()
                        ? params.getToolContext()
                        : requestAssembler.createToolContext(params.getUser(), httpRequestParams))
                .toolCallDepth(null != httpRequestParams.getResumedToolCallDepth()
                        && httpRequestParams.getResumedToolCallDepth() > 0
                        ? httpRequestParams.getResumedToolCallDepth() : 0)
                .consumer(consumer)
                .modelProperties(modelProperties)
                .build();

        int toolCallDepthBeforeFastPath = innerStreamChatParam.getToolCallDepth();
        dataQueryFastPathExecutor.apply(innerStreamChatParam, httpRequestParams, requestTools);
        loopControlCoordinator.applyStreamingDirectives(
                innerStreamChatParam, httpRequestParams, requestTools, toolCallDepthBeforeFastPath);
        try {
            executeLoop(service, innerStreamChatParam);
        } catch (Exception e) {
            if (params.getHttpRequestParams() != null) {
                toolAssembler.closeMcpClients(params.getHttpRequestParams().getMcpClients());
            }
            throw e;
        }
    }

    void executeLoop(AbstractLLMService service, InnerStreamChatParam params) {
        int maxToolIterations = toolRoundExecutor.resolveAgentSettings().getMaxToolIterations();
        if (params.getToolCallDepth() >= maxToolIterations && !params.isToollessFinalRound()) {
            log.warn("Tool call depth reached {} — forcing one tool-less wrap-up round", maxToolIterations);
            SseManager.sendToolCall(params.getSseUuid(), TOOL_LIMIT_MARKER_NAME, 0L, false, null,
                    "已达到工具调用上限，基于已获取的信息直接作答");
            ToolContext markerContext = params.getToolContext();
            if (null != markerContext && null != markerContext.getToolTraces()) {
                List<ToolCallTrace> traces = markerContext.getToolTraces();
                traces.add(ToolCallTrace.builder()
                        .seq(traces.size())
                        .toolName(TOOL_LIMIT_MARKER_NAME)
                        .resultSummary("已达到工具调用上限，基于已获取的信息直接作答")
                        .durationMs(0L)
                        .success(false)
                        .build());
            }
            ChatRequest current = params.getChatRequest();
            List<ChatMessage> wrapUpMessages = new ArrayList<>(current.messages());
            wrapUpMessages.add(UserMessage.from(TOOL_LIMIT_REACHED_INSTRUCTION));
            params.setChatRequest(ChatRequest.builder()
                    .messages(wrapUpMessages)
                    .parameters(LlmChatRequestAssembler.withoutToolSpecifications(current.parameters()))
                    .build());
            params.setToollessFinalRound(true);
            executeLoop(service, params);
            return;
        }

        Map<String, ToolExecutor> toolExecutorMap = params.getToolExecutorMap();
        params.setPartialTextBuffered(loopControlCoordinator.shouldBufferPartialText(params));
        String traceId = TraceContext.current();
        params.getStreamingChatModel().chat(params.getChatRequest(), new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(PartialResponse response, PartialResponseContext context) {
                try (var scope = TraceContext.open(traceId)) {
                    SseManager.forwardWhileConnected(params.getSseUuid(), context.streamingHandle(),
                            () -> onPartialResponse(response.text()),
                            () -> toolAssembler.closeMcpClients(params.getMcpClients()));
                }
            }

            @Override
            public void onPartialResponse(String partialResponse) {
                try (var scope = TraceContext.open(traceId)) {
                    if (params.isPartialTextBuffered()) {
                        params.getPartialTextBuffer().append(partialResponse);
                        return;
                    }
                    SseManager.parseAndSendPartialMsg(params.getSseUuid(), partialResponse);
                }
            }

            @Override
            public void onPartialThinking(PartialThinking partialThinking) {
                try (var scope = TraceContext.open(traceId)) {
                    SseManager.sendThinking(params.getSseUuid(), partialThinking.text());
                }
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                try (var scope = TraceContext.open(traceId)) {
                    finishResponse(service, params, toolExecutorMap, response);
                }
            }

            @Override
            public void onError(Throwable error) {
                try (var scope = TraceContext.open(traceId)) {
                    if (service.isGatewayQuotaRejection(error)) {
                        // A daily key limit says nothing about the health of the model.
                        error = new IllegalStateException(SpringUtil.getMessage("LLM_GATEWAY_QUOTA_EXCEEDED"));
                    } else {
                        service.recordInvocationFailure(error);
                    }
                    SseManager.errorAndShutdown(error, params.getSseUuid());
                    toolAssembler.closeMcpClients(params.getMcpClients());
                }
            }
        });
    }

    private void finishResponse(AbstractLLMService service,
                                InnerStreamChatParam params,
                                Map<String, ToolExecutor> toolExecutorMap,
                                ChatResponse response) {
        AiMessage responseAiMessage = response.aiMessage();
        if (responseAiMessage.hasToolExecutionRequests()) {
            loopControlCoordinator.flushPartialTextBuffer(params);
            if (params.isToollessFinalRound()) {
                log.error("Tool-less wrap-up round still requested tools, terminating execution");
                SseManager.errorAndShutdown(
                        new RuntimeException("Tool call count exceeded limit"), params.getSseUuid());
                toolAssembler.closeMcpClients(params.getMcpClients());
                return;
            }
            ToolRoundExecutor.ToolRoundOutcome toolRound = toolRoundExecutor.executeToolRound(
                    responseAiMessage, toolExecutorMap, params.getToolContext(), params.getSseUuid());
            SuspensionSignal suspensionSignal = null != params.getToolContext()
                    ? params.getToolContext().getSuspensionSignal() : null;
            if (null != suspensionSignal) {
                suspensionHandler.suspendToolLoop(params, response, toolRound, suspensionSignal,
                        (p, r) -> completeStreamingResponse(service, p, r));
                return;
            }
            if (response.metadata() != null && response.metadata().tokenUsage() != null) {
                LLMTokenUtil.cacheTokenUsage(service.getStringRedisTemplate(), params.getUuid(),
                        response.metadata().tokenUsage());
            }
            List<ToolExecutionResultMessage> toolExecutionMessages = toolRound.resultMessages();
            AiMessage aiMessage = StringUtils.isNotBlank(responseAiMessage.thinking())
                    ? AiMessage.builder()
                    .thinking(responseAiMessage.thinking())
                    .toolExecutionRequests(responseAiMessage.toolExecutionRequests())
                    .build()
                    : AiMessage.aiMessage(responseAiMessage.toolExecutionRequests());
            List<ChatMessage> messages = new ArrayList<>(params.getChatRequest().messages());
            messages.add(aiMessage);
            messages.addAll(toolExecutionMessages);
            params.setChatRequest(ChatRequest.builder()
                    .messages(messages)
                    .parameters(params.getChatRequest().parameters())
                    .build());
            params.setToolCallDepth(params.getToolCallDepth() + 1);
            executeLoop(service, params);
        } else {
            if (loopControlCoordinator.maybeStreamingConvergence(
                    params, response, () -> service.buildChatLLM(params.getModelProperties()),
                    service::getStringRedisTemplate, p -> executeLoop(service, p))) {
                loopControlCoordinator.discardPartialTextBuffer(params);
                return;
            }
            loopControlCoordinator.flushPartialTextBuffer(params);
            completeStreamingResponse(service, params, response);
        }
    }

    private void completeStreamingResponse(AbstractLLMService service,
                                           InnerStreamChatParam params,
                                           ChatResponse response) {
        service.recordInvocationSuccess();
        Pair<PromptMeta, AnswerMeta> pair = SseManager.calculateToken(response, params.getUuid());
        params.getConsumer().accept(
                new LLMResponseContent(response.aiMessage().thinking(), response.aiMessage().text()),
                pair.getLeft(), pair.getRight());
        toolAssembler.closeMcpClients(params.getMcpClients());
    }
}
