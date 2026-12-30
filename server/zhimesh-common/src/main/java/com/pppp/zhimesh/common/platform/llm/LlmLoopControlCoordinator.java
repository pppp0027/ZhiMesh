package com.pppp.zhimesh.common.platform.llm;

import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.common.platform.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ForcedToolFirstPolicy;
import com.pppp.zhimesh.common.platform.languagemodel.tool.LoopControlState;
import com.pppp.zhimesh.common.platform.languagemodel.tool.LoopProfileResolver;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.VerifyGate;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Agentic 循环控制与验证收敛协调器（T4 / F1 / F2）：负责判档与指令注入、
 * F1 正文缓冲裁决、nudge 打回、Tier1 判定调用（延迟构建 + fail-open）与
 * {@code AGENTIC_LOOP_STATS} 观测日志。流式与阻塞两路径共享同一套判档与收敛语义。
 * <p>
 * Agentic loop-control and verification convergence coordinator (T4 / F1 / F2):
 * resolves loop profiles, appends system directives, manages F1 partial-text
 * buffering, runs ForcedToolFirst nudges and lazy fail-open Tier1 verdicts, and
 * emits {@code AGENTIC_LOOP_STATS}. Shared by both streaming and blocking loops.
 */
@Slf4j
final class LlmLoopControlCoordinator {

    /**
     * Tier1 判定调用的 max_output_tokens 上限（F3 由 64 调至 512）。
     */
    static final int TIER1_VERDICT_MAX_OUTPUT_TOKENS = 512;

    /**
     * 阻塞入口装配产物：请求 + 循环控制状态（未生效时状态为 null）。
     */
    record BlockingLoopControlAssembly(ChatRequest chatRequest, LoopControlState loopControlState) {
    }

    @FunctionalInterface
    interface BlockingContinuation {
        ChatResponse continueLoop(ChatRequest nextRequest, int nextDepth);
    }

    private final ToolRoundExecutor toolRoundExecutor;

    LlmLoopControlCoordinator(ToolRoundExecutor toolRoundExecutor) {
        this.toolRoundExecutor = Objects.requireNonNull(toolRoundExecutor, "toolRoundExecutor");
    }

    /**
     * F1 本轮是否缓冲流式正文：仅 TOOL_FIRST 档 depth==0 且非收尾轮缓冲。
     */
    boolean shouldBufferPartialText(InnerStreamChatParam params) {
        return null != params.getLoopControlState()
                && LoopProfileResolver.LoopProfile.TOOL_FIRST == params.getLoopControlState().getProfile()
                && params.getToolCallDepth() == 0
                && !params.isToollessFinalRound();
    }

    /**
     * F1 冲刷正文缓冲：一次性直发（保持文本先于工具事件/DONE/meta）并退出缓冲态。
     */
    void flushPartialTextBuffer(InnerStreamChatParam params) {
        if (params.getPartialTextBuffer().length() > 0) {
            SseManager.parseAndSendPartialMsg(params.getSseUuid(), params.getPartialTextBuffer().toString());
            params.getPartialTextBuffer().setLength(0);
        }
        params.setPartialTextBuffered(false);
    }

    /**
     * F1 丢弃正文缓冲：nudge / Tier1 打回时本轮坏正文不出门并退出缓冲态。
     */
    void discardPartialTextBuffer(InnerStreamChatParam params) {
        params.getPartialTextBuffer().setLength(0);
        params.setPartialTextBuffered(false);
    }

    /**
     * T4 流式入口的循环控制指令注入：快路径命中（深度已增）则跳过，否则判档并追加指令。
     */
    void applyStreamingDirectives(InnerStreamChatParam innerStreamChatParam,
                                  ChatModelRequest httpRequestParams,
                                  Map<String, ToolExecutor> requestTools,
                                  int toolCallDepthBeforeFastPath) {
        if (innerStreamChatParam.getToolCallDepth() > toolCallDepthBeforeFastPath) {
            return;
        }
        LoopControlState loopControlState = resolveLoopControlState(httpRequestParams, requestTools);
        if (null == loopControlState) {
            return;
        }
        innerStreamChatParam.setChatRequest(
                appendLoopControlDirectives(innerStreamChatParam.getChatRequest(), loopControlState));
        innerStreamChatParam.setLoopControlState(loopControlState);
    }

    /**
     * 阻塞入口请求装配：清单注入与循环控制注入共用一次工具发现结果。
     */
    BlockingLoopControlAssembly createBlockingChatRequest(AbstractLLMService service,
                                                          ChatModelRequest httpRequestParams,
                                                          LlmToolAssembler toolAssembler,
                                                          LlmChatRequestAssembler requestAssembler) {
        Map<String, ToolExecutor> requestTools = toolAssembler.discoverRequestTools(httpRequestParams);
        ChatRequest chatRequest = toolAssembler.injectToolManifest(httpRequestParams, requestTools,
                requestAssembler.createChatRequest(service, httpRequestParams,
                        toolAssembler.toolSpecifications(requestTools)));
        LoopControlState loopControlState = resolveLoopControlState(httpRequestParams, requestTools);
        if (null != loopControlState) {
            chatRequest = appendLoopControlDirectives(chatRequest, loopControlState);
        }
        return new BlockingLoopControlAssembly(chatRequest, loopControlState);
    }

    LoopControlState resolveLoopControlState(ChatModelRequest httpRequestParams,
                                             Map<String, ToolExecutor> requestTools) {
        ZhiMeshProperties.Agent agentSettings = toolRoundExecutor.resolveAgentSettings();
        if (!agentSettings.isLoopControlEnabled()
                || null != httpRequestParams.getResumedMessages()
                || (null != httpRequestParams.getResumedToolCallDepth()
                && httpRequestParams.getResumedToolCallDepth() > 0)
                || !LlmToolAssembler.agenticAssemblyWired(httpRequestParams)
                || requestTools.values().stream().noneMatch(ToolExecutor::isMcpTool)) {
            return null;
        }
        String rawQuestion = StringUtils.isNotBlank(httpRequestParams.getShortTermMemoryUserMessage())
                ? httpRequestParams.getShortTermMemoryUserMessage()
                : httpRequestParams.getUserMessage();
        LoopProfileResolver.LoopProfile profile =
                LoopProfileResolver.resolve(rawQuestion, true, agentSettings.isForcedToolFirstEnabled());
        return new LoopControlState(profile, rawQuestion);
    }

    ChatRequest appendLoopControlDirectives(ChatRequest chatRequest, LoopControlState loopControlState) {
        if (null == loopControlState) {
            return chatRequest;
        }
        String directiveLine = null;
        switch (loopControlState.getProfile()) {
            case TOOL_FIRST -> directiveLine = ForcedToolFirstPolicy.SYSTEM_POLICY_LINE;
            case DEEP -> directiveLine = toolRoundExecutor.resolveAgentSettings().isPlanDirectiveEnabled()
                    ? LoopProfileResolver.DEEP_PLAN_DIRECTIVE_LINE : null;
            default -> {
                // FAST: zero injection
            }
        }
        if (null == directiveLine) {
            return chatRequest;
        }
        List<ChatMessage> messages = chatRequest.messages();
        if (messages.isEmpty() || !(messages.get(0) instanceof SystemMessage systemMessage)) {
            return chatRequest;
        }
        List<ChatMessage> injectedMessages = new ArrayList<>(messages);
        injectedMessages.set(0, SystemMessage.from(systemMessage.text() + "\n" + directiveLine));
        return ChatRequest.builder()
                .messages(injectedMessages)
                .parameters(chatRequest.parameters())
                .build();
    }

    /**
     * T4 流式终答收敛：nudge 打回或 Tier1 判词续环发生时注入反馈并回调递归，返回 true。
     */
    boolean maybeStreamingConvergence(InnerStreamChatParam params,
                                      ChatResponse response,
                                      Supplier<ChatModel> verdictModelSupplier,
                                      Supplier<StringRedisTemplate> redisTemplateSupplier,
                                      Consumer<InnerStreamChatParam> streamingRecurse) {
        LoopControlState loopControlState = params.getLoopControlState();
        if (null == loopControlState) {
            return false;
        }
        ZhiMeshProperties.Agent agentSettings = toolRoundExecutor.resolveAgentSettings();
        if (!agentSettings.isLoopControlEnabled()) {
            return false;
        }
        if (params.isToollessFinalRound() || suspensionSignalPresent(params.getToolContext())) {
            logAgenticLoopStats(loopControlState, params.getToolCallDepth());
            return false;
        }
        String finalAnswerText = response.aiMessage().text();
        if (agentSettings.isForcedToolFirstEnabled()
                && loopControlState.getProfile() == LoopProfileResolver.LoopProfile.TOOL_FIRST
                && !loopControlState.isNudgeUsed()
                && params.getToolCallDepth() == 0) {
            loopControlState.setNudgeUsed(true);
            log.info("ForcedToolFirst nudge bounced a tool-less answer back into the loop, profile:{}, depth:{}",
                    loopControlState.getProfile(), params.getToolCallDepth());
            recurseWithLoopFeedback(params, response, ForcedToolFirstPolicy.NUDGE_MESSAGE, 0,
                    redisTemplateSupplier, streamingRecurse);
            return true;
        }
        List<ToolCallTrace> traces = tracesOf(params.getToolContext());
        if (agentSettings.isVerifyEscalationEnabled()
                && !loopControlState.isTier1Used()
                && (params.getToolCallDepth() > 0 || loopControlState.isNudgeUsed())
                && params.getToolCallDepth() < agentSettings.getMaxToolIterations()
                && VerifyGate.isSuspicious(traces, finalAnswerText)) {
            boolean rejected = runTier1Verdict(loopControlState, traces, finalAnswerText, verdictModelSupplier);
            if (rejected) {
                // 严格保持既有语义（参见 R4 登记坏味道：原实现将 depth+1 作为增量叠加）
                recurseWithLoopFeedback(params, response, VerifyGate.VERDICT_REJECT_FEEDBACK,
                        params.getToolCallDepth() + 1, redisTemplateSupplier, streamingRecurse);
                return true;
            }
        }
        logAgenticLoopStats(loopControlState, params.getToolCallDepth());
        return false;
    }

    /**
     * T4 阻塞路径终答收敛（流式收敛镜像）：触发续环时先缓存本轮 token 再回调阻塞循环。
     */
    ChatResponse convergeBlockingFinalAnswer(String uuid,
                                             ChatModel chatModel,
                                             ChatRequest chatRequest,
                                             ToolContext toolContext,
                                             LoopControlState loopControlState,
                                             int depth,
                                             ChatResponse response,
                                             BiConsumer<String, ChatResponse> tokenUsageRecorder,
                                             BlockingContinuation blockingContinuation) {
        if (null == loopControlState) {
            return null;
        }
        if (suspensionSignalPresent(toolContext)) {
            logAgenticLoopStats(loopControlState, depth);
            return null;
        }
        ZhiMeshProperties.Agent agentSettings = toolRoundExecutor.resolveAgentSettings();
        if (!agentSettings.isLoopControlEnabled()) {
            return null;
        }
        String finalAnswerText = response.aiMessage().text();
        if (agentSettings.isForcedToolFirstEnabled()
                && loopControlState.getProfile() == LoopProfileResolver.LoopProfile.TOOL_FIRST
                && !loopControlState.isNudgeUsed()
                && depth == 0) {
            loopControlState.setNudgeUsed(true);
            log.info("ForcedToolFirst nudge bounced a tool-less answer back into the loop, profile:{}, depth:{}",
                    loopControlState.getProfile(), depth);
            tokenUsageRecorder.accept(uuid, response);
            return blockingContinuation.continueLoop(
                    appendUserMessage(chatRequest, ForcedToolFirstPolicy.NUDGE_MESSAGE), depth);
        }
        List<ToolCallTrace> traces = tracesOf(toolContext);
        if (agentSettings.isVerifyEscalationEnabled()
                && !loopControlState.isTier1Used()
                && (depth > 0 || loopControlState.isNudgeUsed())
                && depth < agentSettings.getMaxToolIterations()
                && VerifyGate.isSuspicious(traces, finalAnswerText)) {
            boolean rejected = runTier1Verdict(loopControlState, traces, finalAnswerText, () -> chatModel);
            if (rejected) {
                tokenUsageRecorder.accept(uuid, response);
                return blockingContinuation.continueLoop(
                        appendUserMessage(chatRequest, VerifyGate.VERDICT_REJECT_FEEDBACK), depth + 1);
            }
        }
        logAgenticLoopStats(loopControlState, depth);
        return null;
    }

    void logAgenticLoopStats(LoopControlState loopControlState, int toolCallDepth) {
        log.info("AGENTIC_LOOP_STATS profile:{}, depth:{}, nudge:{}, tier1:{}, forced:{}",
                loopControlState.getProfile(), toolCallDepth, loopControlState.isNudgeUsed(),
                null != loopControlState.getTier1Outcome() ? loopControlState.getTier1Outcome() : "unused",
                loopControlState.getProfile() == LoopProfileResolver.LoopProfile.TOOL_FIRST);
    }

    private void recurseWithLoopFeedback(InnerStreamChatParam params,
                                         ChatResponse response,
                                         String feedbackText,
                                         int depthDelta,
                                         Supplier<StringRedisTemplate> redisTemplateSupplier,
                                         Consumer<InnerStreamChatParam> streamingRecurse) {
        discardPartialTextBuffer(params);
        if (null != response && null != response.metadata() && null != response.metadata().tokenUsage()) {
            LLMTokenUtil.cacheTokenUsage(redisTemplateSupplier.get(), params.getUuid(),
                    response.metadata().tokenUsage());
        }
        params.setChatRequest(appendUserMessage(params.getChatRequest(), feedbackText));
        params.setToolCallDepth(params.getToolCallDepth() + depthDelta);
        streamingRecurse.accept(params);
    }

    private boolean runTier1Verdict(LoopControlState loopControlState,
                                    List<ToolCallTrace> traces,
                                    String finalAnswerText,
                                    Supplier<ChatModel> verdictModelSupplier) {
        loopControlState.setTier1Used(true);
        String verdictOutput;
        try {
            ChatModel verdictModel = verdictModelSupplier.get();
            ChatResponse verdictResponse = verdictModel.chat(ChatRequest.builder()
                    .messages(List.of(UserMessage.from(VerifyGate.buildVerdictPrompt(
                            loopControlState.getRawQuestion(), traces, finalAnswerText))))
                    .parameters(ChatRequestParameters.builder()
                            .maxOutputTokens(TIER1_VERDICT_MAX_OUTPUT_TOKENS)
                            .build())
                    .build());
            verdictOutput = null != verdictResponse && null != verdictResponse.aiMessage()
                    ? verdictResponse.aiMessage().text() : null;
        } catch (Exception e) {
            log.warn("Tier1 verdict call failed, failing open as supported, profile:{}, errorType:{}",
                    loopControlState.getProfile(), e.getClass().getSimpleName(), e);
            loopControlState.setTier1Outcome("pass");
            return false;
        }
        boolean supported = VerifyGate.parseVerdict(verdictOutput);
        loopControlState.setTier1Outcome(supported ? "pass" : "reject");
        log.info("Tier1 verdict resolved, supported:{}, profile:{}, traces:{}",
                supported, loopControlState.getProfile(), null != traces ? traces.size() : 0);
        return !supported;
    }

    private static boolean suspensionSignalPresent(ToolContext toolContext) {
        return null != toolContext && null != toolContext.getSuspensionSignal();
    }

    private static List<ToolCallTrace> tracesOf(ToolContext toolContext) {
        return null != toolContext ? toolContext.getToolTraces() : null;
    }

    private static ChatRequest appendUserMessage(ChatRequest current, String feedbackText) {
        List<ChatMessage> messages = new ArrayList<>(current.messages());
        messages.add(UserMessage.from(feedbackText));
        return ChatRequest.builder()
                .messages(messages)
                .parameters(current.parameters())
                .build();
    }
}
