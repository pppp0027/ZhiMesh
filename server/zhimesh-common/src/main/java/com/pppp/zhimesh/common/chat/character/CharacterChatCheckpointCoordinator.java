package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.common.chat.entity.AgentPendingCheckpoint;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryWindow;
import com.pppp.zhimesh.common.chat.service.PendingCheckpointService;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.common.chat.vo.SuspensionMeta;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ApprovalRequiredDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ChatMessageSnapshotCodec;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SuspensionSignal;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.kernel.enums.PendingCheckpointKind;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.User;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.LLM_MAX_INPUT_TOKENS_DEFAULT;

/**
 * Coordinates collaborative tool suspension checkpoints and resumed-round message reconstruction.
 */
@Slf4j
@Service
public class CharacterChatCheckpointCoordinator {

    static final String IGNORED_PEER_RESULT_TEXT = "已被忽略，请单独重新发起";

    private final PendingCheckpointService pendingCheckpointService;
    private final ShortTermMemoryService shortTermMemoryService;
    private final ZhiMeshProperties adiProperties;

    @Autowired
    public CharacterChatCheckpointCoordinator(PendingCheckpointService pendingCheckpointService,
                                              ShortTermMemoryService shortTermMemoryService,
                                              @Nullable ZhiMeshProperties adiProperties) {
        this.pendingCheckpointService = pendingCheckpointService;
        this.shortTermMemoryService = shortTermMemoryService;
        this.adiProperties = adiProperties;
    }

    public record ResumeAssembly(List<ChatMessage> resumedMessages) {
    }

    /**
     * Pre-check whether the conversation holds an ACTIVE pending checkpoint; invalidates it immediately
     * on regenerate re-ask or character mismatch before quota checks run.
     */
    public AgentPendingCheckpoint resolveResumeCheckpoint(ChatContext chatContext, Character character, AskReq askReq) {
        if (null == chatContext.conversation()) {
            return null;
        }
        AgentPendingCheckpoint activeCheckpoint =
                pendingCheckpointService.findActive(chatContext.conversation().getId());
        if (null == activeCheckpoint) {
            return null;
        }
        boolean regenerateReAsk = StringUtils.isNotBlank(askReq.getRegenerateQuestionUuid());
        boolean characterMismatch = !Objects.equals(activeCheckpoint.getCharacterId(), character.getId());
        if (regenerateReAsk || characterMismatch) {
            pendingCheckpointService.markSuperseded(activeCheckpoint.getId());
            log.info("Pending checkpoint superseded before resume, checkpointId:{}, conversationId:{}, regenerateReAsk:{}, characterMismatch:{}",
                    activeCheckpoint.getId(), chatContext.conversation().getId(), regenerateReAsk, characterMismatch);
            return null;
        }
        return activeCheckpoint;
    }

    /**
     * Idempotently consume the checkpoint, append the user's answer to short-term memory, decode the
     * snapshot, and build paired tool results. Any failure degrades cleanly to a normal round.
     */
    public ResumeAssembly tryResumeFromCheckpoint(ChatContext chatContext,
                                                  Character character,
                                                  AskReq askReq,
                                                  AgentPendingCheckpoint checkpoint,
                                                  AbstractLLMService llmService) {
        String userAnswer = askReq.getPrompt();
        if (!pendingCheckpointService.consume(checkpoint.getId())) {
            log.info("Pending checkpoint no longer ACTIVE (consumed/expired/superseded concurrently), falling back to a normal round, checkpointId:{}",
                    checkpoint.getId());
            return null;
        }
        try {
            Integer maxInputTokens = llmService.getAiModel().getMaxInputTokens();
            int maxTokens = null != maxInputTokens && maxInputTokens > 0
                    ? maxInputTokens : LLM_MAX_INPUT_TOKENS_DEFAULT;
            ShortTermMemoryWindow.append(
                    shortTermMemoryService,
                    chatContext.shortTermMemoryId(),
                    maxTokens,
                    llmService.resolveTokenCountEstimator(),
                    UserMessage.from(userAnswer));
        } catch (Exception e) {
            log.warn("Failed to append the resume answer into short-term memory, resuming anyway (the answer rides in the snapshot pairing chain), memoryId:{}",
                    chatContext.shortTermMemoryId(), e);
        }
        List<ChatMessage> snapshot;
        try {
            snapshot = ChatMessageSnapshotCodec.decode(checkpoint.getMessagesSnapshot());
        } catch (ChatMessageSnapshotCodec.SnapshotDecodeException e) {
            log.warn("Pending checkpoint snapshot undecodable, superseding and falling back to a normal round, checkpointId:{}",
                    checkpoint.getId(), e);
            pendingCheckpointService.markSuperseded(checkpoint.getId());
            return null;
        }
        List<ChatMessage> resumedMessages = buildResumeMessages(
                snapshot, checkpoint.getPendingRequestId(), userAnswer, isApprovalResume(checkpoint));
        if (null == resumedMessages) {
            log.warn("Pending tool request not found in the snapshot, superseding and falling back to a normal round, checkpointId:{}, pendingRequestId:{}",
                    checkpoint.getId(), checkpoint.getPendingRequestId());
            pendingCheckpointService.markSuperseded(checkpoint.getId());
            return null;
        }
        log.info("Chat resumed from pending checkpoint, checkpointId:{}, toolCallDepth:{}, suspensionCount:{}, snapshotMessages:{}",
                checkpoint.getId(), checkpoint.getToolCallDepth(), checkpoint.getSuspensionCount(), resumedMessages.size());
        return new ResumeAssembly(resumedMessages);
    }

    /**
     * Wire the checkpoint-persistence callback onto the request-scoped tool context when a conversation exists.
     */
    public void wireSuspensionSink(ToolContext toolContext, ChatContext chatContext, Character character, User user) {
        if (null == chatContext.conversation()) {
            return;
        }
        Long conversationId = chatContext.conversation().getId();
        toolContext.setSuspensionSink((signal, messagesSnapshot, toolCallDepth, suspensionCount) ->
                pendingCheckpointService.create(
                        conversationId,
                        character.getId(),
                        user.getId(),
                        signal.getKind(),
                        signal.getToolName(),
                        signal.getRequestId(),
                        suspensionPayload(signal),
                        messagesSnapshot,
                        toolCallDepth,
                        suspensionCount,
                        signal.getApprovalGrant()).getUuid());
    }

    /**
     * Build the META event suspension payload when the turn ended in a collaborative suspension.
     */
    public SuspensionMeta buildSuspensionMeta(ToolContext toolContext) {
        if (null == toolContext || null == toolContext.getSuspensionSignal()) {
            return null;
        }
        SuspensionSignal signal = toolContext.getSuspensionSignal();
        return SuspensionMeta.builder()
                .type(null != signal.getKind() ? signal.getKind().getCode() : null)
                .question(signal.getQuestion())
                .options(signal.getOptions())
                .action(signal.getAction())
                .summary(signal.getSummary())
                .riskLevel(signal.getRiskLevel())
                .checkpointUuid(signal.getCheckpointUuid())
                .build();
    }

    private List<ChatMessage> buildResumeMessages(List<ChatMessage> snapshot,
                                                  String pendingRequestId,
                                                  String userAnswer,
                                                  boolean approvalResume) {
        AiMessage suspensionRound = null;
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            if (snapshot.get(i) instanceof AiMessage aiMessage && aiMessage.hasToolExecutionRequests()) {
                suspensionRound = aiMessage;
                break;
            }
        }
        if (null == suspensionRound) {
            return null;
        }
        Set<String> pairedIds = new HashSet<>();
        for (ChatMessage message : snapshot) {
            if (message instanceof ToolExecutionResultMessage resultMessage) {
                pairedIds.add(resultMessage.id());
            }
        }
        boolean pendingFound = false;
        List<ChatMessage> resumedMessages = new ArrayList<>(snapshot);
        for (ToolExecutionRequest request : suspensionRound.toolExecutionRequests()) {
            if (pairedIds.contains(request.id())) {
                continue;
            }
            boolean isPendingRequest = !pendingFound
                    && StringUtils.isNotBlank(pendingRequestId)
                    && idMatchesPending(request.id(), pendingRequestId);
            resumedMessages.add(ToolExecutionResultMessage.from(request,
                    isPendingRequest ? resumeAnswerToolResult(userAnswer, approvalResume) : IGNORED_PEER_RESULT_TEXT));
            if (isPendingRequest) {
                pendingFound = true;
            }
        }
        return pendingFound ? resumedMessages : null;
    }

    private String resumeAnswerToolResult(String userAnswer, boolean approvalResume) {
        String answer = truncateResumeAnswer(userAnswer);
        if (!approvalResume || StringUtils.startsWith(userAnswer, ApprovalRequiredDecorator.REJECTION_MARKER_PREFIX)) {
            return answer;
        }
        return "用户对挂起审批的回复（原文）：「" + answer + "」。注意：这只是用户的审批意见，被审批的操作尚未实际执行；若用户同意，请重新调用相应工具完成实际执行，不要凭空声称已执行。";
    }

    private static boolean isApprovalResume(AgentPendingCheckpoint checkpoint) {
        return PendingCheckpointKind.APPROVAL.getCode().equals(checkpoint.getKind())
                || PendingCheckpointKind.MCP_APPROVAL.getCode().equals(checkpoint.getKind());
    }

    private static boolean idMatchesPending(String requestId, String pendingRequestId) {
        return StringUtils.equals(requestId, pendingRequestId)
                || (requestId.length() > pendingRequestId.length()
                        && StringUtils.startsWith(requestId, pendingRequestId));
    }

    private String truncateResumeAnswer(String answer) {
        int maxChars = resolveAgentSettings().getToolResultMaxChars();
        if (null == answer || answer.length() <= maxChars) {
            return answer;
        }
        return answer.substring(0, maxChars) + "\n...[truncated]";
    }

    private Map<String, Object> suspensionPayload(SuspensionSignal signal) {
        Map<String, Object> payload = new LinkedHashMap<>();
        if (PendingCheckpointKind.APPROVAL == signal.getKind()
                || PendingCheckpointKind.MCP_APPROVAL == signal.getKind()) {
            if (StringUtils.isNotBlank(signal.getAction())) {
                payload.put("action", signal.getAction());
            }
            if (StringUtils.isNotBlank(signal.getSummary())) {
                payload.put("summary", signal.getSummary());
            }
            if (StringUtils.isNotBlank(signal.getRiskLevel())) {
                payload.put("risk_level", signal.getRiskLevel());
            }
            return payload;
        }
        payload.put("question", signal.getQuestion());
        if (CollectionUtils.isNotEmpty(signal.getOptions())) {
            payload.put("options", signal.getOptions());
        }
        return payload;
    }

    private ZhiMeshProperties.Agent resolveAgentSettings() {
        return null != adiProperties && null != adiProperties.getAgent()
                ? adiProperties.getAgent() : new ZhiMeshProperties.Agent();
    }
}
