package com.pppp.zhimesh.common.platform.llm;

import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.common.platform.languagemodel.tool.LoopControlState;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 阻塞 LLM 多轮调用执行器：负责阻塞入口请求装配串联、多轮工具递归、迭代上限无工具
 * 优雅收尾、终答循环控制收敛、每轮 token 缓存、健康度上报与 MCP 客户端回收。
 * <p>
 * Blocking LLM multi-round loop executor: wires blocking request assembly,
 * drives recursive tool rounds, enforces tool-less graceful wrap-up at the
 * iteration cap, runs final-answer loop-control convergence, caches per-round
 * token usage, reports health, and closes MCP clients.
 */
@Slf4j
final class LlmBlockingLoopExecutor {

    private final ToolRoundExecutor toolRoundExecutor;
    private final LlmToolAssembler toolAssembler;
    private final LlmChatRequestAssembler requestAssembler;
    private final LlmLoopControlCoordinator loopControlCoordinator;

    LlmBlockingLoopExecutor(ToolRoundExecutor toolRoundExecutor,
                            LlmToolAssembler toolAssembler,
                            LlmChatRequestAssembler requestAssembler,
                            LlmLoopControlCoordinator loopControlCoordinator) {
        this.toolRoundExecutor = Objects.requireNonNull(toolRoundExecutor, "toolRoundExecutor");
        this.toolAssembler = Objects.requireNonNull(toolAssembler, "toolAssembler");
        this.requestAssembler = Objects.requireNonNull(requestAssembler, "requestAssembler");
        this.loopControlCoordinator = Objects.requireNonNull(loopControlCoordinator, "loopControlCoordinator");
    }

    ChatResponse chat(AbstractLLMService service, SseAskParam params) {
        ChatModelRequest chatModelRequest = params.getHttpRequestParams();
        ChatModelBuilderProperties modelProperties = params.getModelProperties();
        ChatModel chatModel = service.buildChatLLM(modelProperties);
        LlmLoopControlCoordinator.BlockingLoopControlAssembly assembly =
                loopControlCoordinator.createBlockingChatRequest(service, chatModelRequest, toolAssembler, requestAssembler);
        ChatRequest chatRequest = assembly.chatRequest();

        try {
            ChatResponse chatResponse = chatModel.chat(chatRequest);
            if (chatResponse.aiMessage().hasToolExecutionRequests()) {
                ChatResponse finalResponse = executeWithDepth(
                        service, params.getUuid(), chatModel, chatModelRequest, chatRequest,
                        requestAssembler.createToolContext(params.getUser(), chatModelRequest),
                        0, assembly.loopControlState());
                service.recordInvocationSuccess();
                return finalResponse;
            }

            if (null != assembly.loopControlState()) {
                ToolContext toolContext = requestAssembler.createToolContext(params.getUser(), chatModelRequest);
                ChatResponse converged = loopControlCoordinator.convergeBlockingFinalAnswer(
                        params.getUuid(), chatModel, chatRequest, toolContext,
                        assembly.loopControlState(), 0, chatResponse,
                        (u, r) -> cacheTokenUsage(service, u, r),
                        (nextReq, nextDepth) -> executeWithDepth(service, params.getUuid(), chatModel, chatModelRequest,
                                nextReq, toolContext, nextDepth, assembly.loopControlState()));
                if (null != converged) {
                    service.recordInvocationSuccess();
                    return converged;
                }
            }

            cacheTokenUsage(service, params.getUuid(), chatResponse);
            service.recordInvocationSuccess();
            return chatResponse;
        } catch (Exception e) {
            service.recordInvocationFailure(e);
            throw e;
        }
    }

    ChatResponse executeWithDepth(AbstractLLMService service,
                                  String uuid,
                                  ChatModel chatModel,
                                  ChatModelRequest chatModelRequest,
                                  ChatRequest chatRequest,
                                  ToolContext toolContext,
                                  int depth,
                                  LoopControlState loopControlState) {
        int maxToolIterations = toolRoundExecutor.resolveAgentSettings().getMaxToolIterations();
        try {
            if (depth >= maxToolIterations) {
                log.warn("Tool call depth reached {} — forcing one tool-less wrap-up round", maxToolIterations);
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
                cacheTokenUsage(service, uuid, wrapUpResponse);
                if (wrapUpResponse.aiMessage().hasToolExecutionRequests()) {
                    log.error("Tool-less wrap-up round still requested tools, terminating execution");
                    throw new BaseException(ErrorEnum.B_TOOL_CALL_LIMIT_EXCEEDED);
                }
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

                AiMessage aiMessage = StringUtils.isNotBlank(responseAiMessage.thinking())
                        ? AiMessage.builder()
                        .thinking(responseAiMessage.thinking())
                        .toolExecutionRequests(responseAiMessage.toolExecutionRequests())
                        .build()
                        : AiMessage.aiMessage(responseAiMessage.toolExecutionRequests());
                List<ChatMessage> messages = new ArrayList<>(chatRequest.messages());
                messages.add(aiMessage);
                messages.addAll(toolExecutionMessages);

                cacheTokenUsage(service, uuid, chatResponse);

                return executeWithDepth(service, uuid, chatModel, chatModelRequest, ChatRequest.builder()
                        .messages(messages)
                        .parameters(chatRequest.parameters())
                        .build(), toolContext, depth + 1, loopControlState);
            }
            ChatResponse converged = loopControlCoordinator.convergeBlockingFinalAnswer(
                    uuid, chatModel, chatRequest, toolContext, loopControlState, depth, chatResponse,
                    (u, r) -> cacheTokenUsage(service, u, r),
                    (nextReq, nextDepth) -> executeWithDepth(service, uuid, chatModel, chatModelRequest,
                            nextReq, toolContext, nextDepth, loopControlState));
            if (null != converged) {
                return converged;
            }
            cacheTokenUsage(service, uuid, chatResponse);
            return chatResponse;
        } finally {
            if (depth == 0) {
                toolAssembler.closeMcpClients(chatModelRequest.getMcpClients());
            }
        }
    }

    private void cacheTokenUsage(AbstractLLMService service, String uuid, ChatResponse chatResponse) {
        int inputTokenCount = chatResponse.metadata().tokenUsage().inputTokenCount();
        int outputTokenCount = chatResponse.metadata().tokenUsage().outputTokenCount();
        log.info("ChatModel token cost,uuid:{},inputTokenCount:{},outputTokenCount:{}", uuid, inputTokenCount, outputTokenCount);
        LLMTokenUtil.cacheTokenUsage(service.getStringRedisTemplate(), uuid, chatResponse.metadata().tokenUsage());
    }
}
