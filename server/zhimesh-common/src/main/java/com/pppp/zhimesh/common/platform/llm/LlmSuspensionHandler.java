package com.pppp.zhimesh.common.platform.llm;

import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.platform.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SuspensionSignal;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.kernel.enums.PendingCheckpointKind;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.ChatResponseMetadata;
import dev.langchain4j.model.output.TokenUsage;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * 协作挂起处理器：负责协作工具（{@code ask_user} / {@code request_human_approval} /
 * 审批门 MCP 装饰器）触发挂起后的检查点持久化、SSE 卡片事件分发与合成收尾响应构造。
 * <p>
 * Collaborative suspension handler: persists the checkpoint via
 * {@link ToolContext#getSuspensionSink()}, emits the kind-dispatched SSE card
 * event only after durable persistence, and hands a synthetic
 * {@link ChatResponse} carrying the round's real token usage to the completion
 * callback.
 */
@Slf4j
final class LlmSuspensionHandler {

    /**
     * adi_agent_pending_checkpoint.pending_request_id 列宽上限（迁移 044, varchar(128)）。
     */
    static final int PENDING_REQUEST_ID_MAX_CHARS = 128;

    void suspendToolLoop(InnerStreamChatParam params,
                         ChatResponse response,
                         ToolRoundExecutor.ToolRoundOutcome toolRound,
                         SuspensionSignal signal,
                         BiConsumer<InnerStreamChatParam, ChatResponse> completionCallback) {
        ToolContext toolContext = params.getToolContext();
        if (null == toolContext.getSuspensionSink()) {
            throw new IllegalStateException(
                    "Collaborative tool suspended without a checkpoint sink, toolName:" + signal.getToolName());
        }
        int suspensionToolCallDepth = params.getToolCallDepth() + 1;
        int suspensionCount = toolContext.getSuspensionCount() + 1;
        signal.setRequestId(StringUtils.substring(signal.getRequestId(), 0, PENDING_REQUEST_ID_MAX_CHARS));
        List<ChatMessage> snapshot = new ArrayList<>(params.getChatRequest().messages());
        snapshot.add(AiMessage.aiMessage(toolRound.parsedRequests()));
        snapshot.addAll(toolRound.resultMessages());
        String checkpointUuid = toolContext.getSuspensionSink().persist(signal, snapshot,
                suspensionToolCallDepth, suspensionCount);
        signal.setCheckpointUuid(checkpointUuid);

        Map<String, Object> suspensionPayload = buildSuspensionEventPayload(signal);
        if (isApprovalKind(signal.getKind())) {
            SseManager.sendApprovalRequest(params.getSseUuid(), suspensionPayload);
        } else {
            SseManager.sendAgentQuestion(params.getSseUuid(), suspensionPayload);
        }
        log.info("Tool loop suspended by collaborative tool, toolName:{}, checkpointUuid:{}, suspensionCount:{}, toolCallDepth:{}",
                signal.getToolName(), checkpointUuid, suspensionCount, suspensionToolCallDepth);
        TokenUsage roundUsage = null != response.metadata() ? response.metadata().tokenUsage() : null;
        ChatResponse syntheticResponse = ChatResponse.builder()
                .aiMessage(AiMessage.aiMessage(signal.getQuestion()))
                .metadata(null != roundUsage
                        ? ChatResponseMetadata.builder().tokenUsage(roundUsage).build()
                        : ChatResponseMetadata.builder().build())
                .build();
        completionCallback.accept(params, syntheticResponse);
    }

    /**
     * 挂起是否属审批类（APPROVAL / MCP_APPROVAL）：事件名分发与载荷形态的判定依据。
     */
    static boolean isApprovalKind(PendingCheckpointKind kind) {
        return PendingCheckpointKind.APPROVAL == kind || PendingCheckpointKind.MCP_APPROVAL == kind;
    }

    /**
     * 挂起 SSE 事件载荷：公共键 kind/toolName/question/checkpointUuid；
     * ASK_USER 追加非空 options；审批类追加非空 action/summary/riskLevel。
     */
    static Map<String, Object> buildSuspensionEventPayload(SuspensionSignal signal) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", null != signal.getKind() ? signal.getKind().getCode() : null);
        payload.put("toolName", signal.getToolName());
        payload.put("question", signal.getQuestion());
        if (CollectionUtils.isNotEmpty(signal.getOptions())) {
            payload.put("options", signal.getOptions());
        }
        if (isApprovalKind(signal.getKind())) {
            if (null != signal.getAction()) {
                payload.put("action", signal.getAction());
            }
            if (null != signal.getSummary()) {
                payload.put("summary", signal.getSummary());
            }
            if (null != signal.getRiskLevel()) {
                payload.put("riskLevel", signal.getRiskLevel());
            }
        }
        payload.put("checkpointUuid", signal.getCheckpointUuid());
        return payload;
    }
}
