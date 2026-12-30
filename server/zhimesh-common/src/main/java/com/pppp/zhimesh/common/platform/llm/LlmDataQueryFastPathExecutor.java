package com.pppp.zhimesh.common.platform.llm;

import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.common.platform.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.platform.languagemodel.tool.DataQueryFastPath;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.platform.entity.User;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.request.ChatRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * C {@code data_query} 快路径执行器（T3）：规则命中白名单只读工具且装配前提全满足时，
 * 跳过模型决策轮、服务端以 {@code @caller} 直通执行该只读工具并将结果注入消息链，
 * 任一前提不满足或执行失败均原样回退正常循环。
 * <p>
 * C {@code data_query} fast-path executor (T3): when the rule matches a
 * whitelisted read-only tool and every assembly precondition holds, skips the
 * model's decision round by directly executing the tool as {@code @caller} and
 * injecting the result into the message chain; any precondition miss or
 * execution failure falls back cleanly to the normal loop.
 */
@Slf4j
final class LlmDataQueryFastPathExecutor {

    private final ToolRoundExecutor toolRoundExecutor;

    LlmDataQueryFastPathExecutor(ToolRoundExecutor toolRoundExecutor) {
        this.toolRoundExecutor = Objects.requireNonNull(toolRoundExecutor, "toolRoundExecutor");
    }

    void apply(InnerStreamChatParam innerStreamChatParam,
               ChatModelRequest httpRequestParams,
               Map<String, ToolExecutor> requestTools) {
        if (!toolRoundExecutor.resolveAgentSettings().isDataQueryFastpathEnabled()
                || null != httpRequestParams.getResumedMessages()
                || (null != httpRequestParams.getResumedToolCallDepth()
                && httpRequestParams.getResumedToolCallDepth() > 0)) {
            return;
        }
        String rawQuestion = StringUtils.isNotBlank(httpRequestParams.getShortTermMemoryUserMessage())
                ? httpRequestParams.getShortTermMemoryUserMessage()
                : httpRequestParams.getUserMessage();
        DataQueryFastPath.FastPathPlan plan = DataQueryFastPath.match(rawQuestion);
        if (null == plan || !DataQueryFastPath.isWhitelistedTool(plan.toolName())) {
            return;
        }
        ToolExecutor executor = requestTools.get(plan.toolName());
        if (null == executor || executor.isCollaborative()) {
            return;
        }
        ToolContext toolContext = innerStreamChatParam.getToolContext();
        String arguments = DataQueryFastPath.resolveArguments(plan, resolveFastPathCaller(toolContext));
        if (StringUtils.isBlank(arguments)) {
            return;
        }
        ToolExecutionRequest request = ToolExecutionRequest.builder()
                .id("fastpath_" + UuidUtil.createShort())
                .name(plan.toolName())
                .arguments(arguments)
                .build();
        List<ToolCallTrace> traces = null != toolContext ? toolContext.getToolTraces() : null;
        int traceMark = null != traces ? traces.size() : -1;
        try {
            ToolRoundExecutor.ToolRoundOutcome toolRound = toolRoundExecutor.executeToolRound(
                    AiMessage.aiMessage(List.of(request)), requestTools, toolContext,
                    innerStreamChatParam.getSseUuid());
            if (null != toolContext && null != toolContext.getSuspensionSignal()) {
                toolContext.setSuspensionSignal(null);
                log.warn("data_query fast path saw an unexpected suspension signal, falling back to the normal loop, toolName:{}",
                        plan.toolName());
                return;
            }
            if (!fastPathRoundSucceeded(traces, traceMark, plan.toolName())) {
                log.warn("data_query fast path tool execution failed, falling back to the normal loop, toolName:{}",
                        plan.toolName());
                return;
            }
            List<ChatMessage> messages = new ArrayList<>(innerStreamChatParam.getChatRequest().messages());
            messages.add(AiMessage.aiMessage(toolRound.parsedRequests()));
            messages.addAll(toolRound.resultMessages());
            innerStreamChatParam.setChatRequest(ChatRequest.builder()
                    .messages(messages)
                    .parameters(innerStreamChatParam.getChatRequest().parameters())
                    .build());
            innerStreamChatParam.setToolCallDepth(innerStreamChatParam.getToolCallDepth() + 1);
            log.info("data_query fast path applied, toolName:{}, toolCallDepth:{}",
                    plan.toolName(), innerStreamChatParam.getToolCallDepth());
        } catch (Exception e) {
            log.warn("data_query fast path execution error, falling back to the normal loop, toolName:{}",
                    plan.toolName(), e);
        }
    }

    private static boolean fastPathRoundSucceeded(List<ToolCallTrace> traces, int traceMark, String toolName) {
        if (null == traces) {
            return true;
        }
        for (int i = traceMark; i < traces.size(); i++) {
            ToolCallTrace trace = traces.get(i);
            if (toolName.equals(trace.getToolName()) && trace.isSuccess()) {
                return true;
            }
        }
        return false;
    }

    private static String resolveFastPathCaller(ToolContext toolContext) {
        User user = null != toolContext ? toolContext.getUser() : null;
        return null != user && StringUtils.isNotBlank(user.getName()) ? user.getName() : null;
    }
}
