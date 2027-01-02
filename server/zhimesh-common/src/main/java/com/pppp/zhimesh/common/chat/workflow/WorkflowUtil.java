package com.pppp.zhimesh.common.chat.workflow;

import com.pppp.zhimesh.common.platform.entity.LLMCallRecord;
import com.pppp.zhimesh.common.chat.entity.WorkflowNode;
import com.pppp.zhimesh.kernel.enums.LLMCallRecordSourceType;
import com.pppp.zhimesh.kernel.enums.WfIODataTypeEnum;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.service.LLMCallRecordService;
import com.pppp.zhimesh.common.platform.service.UserDayCostService;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.platform.model.ReasoningDecision;
import com.pppp.zhimesh.platform.model.ReasoningPolicyResolver;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.workflow.data.NodeIOData;
import com.pppp.zhimesh.common.chat.workflow.data.NodeIODataContent;
import com.pppp.zhimesh.common.chat.workflow.metrics.LLMMetrics;
import com.pppp.zhimesh.common.chat.workflow.node.humanfeedback.HumanFeedbackNode;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.output.TokenUsage;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.bsc.langgraph4j.langchain4j.generators.StreamingChatGenerator;
import org.bsc.langgraph4j.state.AgentState;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.WorkflowConstant.DEFAULT_OUTPUT_PARAM_NAME;

@Slf4j
public class WorkflowUtil {

    public static String renderTemplate(String template, List<NodeIOData> values) {
        String result = StringUtils.defaultString(template);
        if (values == null || values.isEmpty()) {
            return result;
        }
        for (NodeIOData next : values) {
            if (next == null || StringUtils.isBlank(next.getName()) || next.getContent() == null) {
                continue;
            }
            String name = next.getName();
            NodeIODataContent<?> dataContent = next.getContent();
            if (dataContent.getType().equals(WfIODataTypeEnum.FILES.getValue())) {
                Object rawValue = dataContent.getValue();
                String value = rawValue instanceof List<?> files
                        ? files.stream().filter(Objects::nonNull).map(String::valueOf).collect(java.util.stream.Collectors.joining(","))
                        : StringUtils.defaultString(Objects.toString(rawValue, null));
                result = result.replace("{" + name + "}", value);
            } else if (dataContent.getType().equals(WfIODataTypeEnum.OPTIONS.getValue())) {
                Object rawValue = dataContent.getValue();
                String value = rawValue instanceof Map<?, ?> ? rawValue.toString() : StringUtils.defaultString(Objects.toString(rawValue, null));
                result = result.replace("{" + name + "}", value);
            } else {
                result = result.replace("{" + name + "}", StringUtils.defaultString(Objects.toString(dataContent.getValue(), null)));
            }
        }
        return result;
    }

    public static void streamingInvokeLLM(WfState wfState, WfNodeState state, WorkflowNode node, String modelPlatform, String modelName, List<ChatMessage> msgs) {
        streamingInvokeLLM(wfState, state, node, modelPlatform, modelName, msgs, null);
    }

    public static void streamingInvokeLLM(WfState wfState, WfNodeState state, WorkflowNode node,
                                          String modelPlatform, String modelName, List<ChatMessage> msgs,
                                          Function<String, List<NodeIOData>> additionalOutputFactory) {
        streamingInvokeLLM(wfState, state, node, modelPlatform, modelName, msgs, additionalOutputFactory, null);
    }

    public static void streamingInvokeLLM(WfState wfState, WfNodeState state, WorkflowNode node,
                                          String modelPlatform, String modelName, List<ChatMessage> msgs,
                                          Function<String, List<NodeIOData>> additionalOutputFactory,
                                          String requestedReasoningEffort) {
        log.info("stream invoke");
        AbstractLLMService llmService = LLMContext.getServiceOrDefault(modelPlatform, modelName);
        ReasoningDecision reasoningDecision = ReasoningPolicyResolver.resolve(
                llmService.getAiModel(), requestedReasoningEffort, false);
        var properties = new ChatModelBuilderProperties();
        if (reasoningDecision.sendWireEffort()) {
            properties.setReasoningEffort(reasoningDecision.wireEffort());
            properties.setReturnThinking(reasoningDecision.captureThinking());
        }
        String traceId = TraceContext.current();
        StreamingChatGenerator<AgentState> streamingGenerator = StreamingChatGenerator.builder()
                .mapResult(response -> {
                    String responseTxt = response.aiMessage().text();
                    log.info("Workflow streaming LLM completed, nodeUuid:{},responseChars:{}",
                            node.getUuid(), StringUtils.length(responseTxt));
                    TokenUsage tokenUsage = response.metadata().tokenUsage();
                    LLMTokenUtil.cacheTokenUsage(llmService.getStringRedisTemplate(), wfState.getUuid(), tokenUsage);
                    //记录节点级别的 token 消耗 | Record node-level token usage
                    if (state.getMetrics() instanceof LLMMetrics nodeMetrics) {
                        if (tokenUsage != null) {
                            nodeMetrics.setInputTokens(tokenUsage.inputTokenCount());
                            nodeMetrics.setOutputTokens(tokenUsage.outputTokenCount());
                        }
                        nodeMetrics.setModelName(modelName);
                        nodeMetrics.setModelPlatform(modelPlatform);
                    } else {
                        log.warn("streamingInvokeLLM: metrics is not LLMMetrics, skipping token recording for node {}", node.getUuid());
                    }
                    //Save LLM call record
                    try (var ignored = TraceContext.open(traceId)) {
                        saveLLMCallRecord(wfState, node, llmService, modelPlatform, modelName,
                                reasoningDecision.effectiveEffort(), tokenUsage, properties.getCallId());
                    }
                    //工作流内 LLM 消耗计入发起用户日成本（设计验收标准 4）
                    //Charge the in-workflow LLM consumption to the initiating user's daily cost
                    appendWorkflowLlmCost(wfState, llmService, tokenUsage);
                    NodeIOData output = NodeIOData.createByText(DEFAULT_OUTPUT_PARAM_NAME, "", responseTxt);
                    wfState.getNodeStateByNodeUuid(node.getUuid()).ifPresent(item -> {
                        item.getOutputs().add(output);
                        if (additionalOutputFactory != null) {
                            try {
                                List<NodeIOData> additionalOutputs = additionalOutputFactory.apply(responseTxt);
                                if (additionalOutputs != null && !additionalOutputs.isEmpty()) {
                                    item.getOutputs().addAll(additionalOutputs);
                                }
                            } catch (Exception extractionError) {
                                // Structured extraction is an enhancement of the full answer. A malformed
                                // optional field must not discard an otherwise valid LLM response.
                                log.warn("Unable to extract structured LLM outputs, nodeUuid:{}", node.getUuid(), extractionError);
                            }
                        }
                    });
                    return Map.of("completeResult", response.aiMessage().text());
                })
                .startingNode(node.getUuid())
                .startingState(state)
                .build();
        StreamingChatModel streamingLLM = llmService.buildStreamingChatModel(properties);
        ChatRequest.Builder requestBuilder = ChatRequest.builder().messages(msgs);
        if (reasoningDecision.sendWireEffort()) {
            requestBuilder.parameters(OpenAiChatRequestParameters.builder()
                    .reasoningEffort(reasoningDecision.wireEffort())
                    .build());
        }
        streamingLLM.chat(requestBuilder.build(), streamingGenerator.handler());
        wfState.getNodeToStreamingGenerator().put(node.getUuid(), streamingGenerator);
//LLM returned chunks are stored in blocking queue, not processed here, handled by WorkflowEngine
        //LLM返回的chunk存放在阻塞队列中，此处不做处理，交由WorkflowEngine统一处理
//            for (StreamingOutput<AgentState> r : streamingGenerator) {
//                log.info("chunk:{}", r);
//            }
//            Optional<Object> resultValue = streamingGenerator.resultValue();
//            if (resultValue.isPresent()) {
//                Map<String, String> resultMap = (Map<String, String>) resultValue.get();
//                WfNodeIODataText output = new WfNodeIODataText(DEFAULT_OUTPUT_PARAM_NAME, resultMap.get("completeResult"));
//                return List.of(output);
//            }
    }

    public static NodeIOData invokeLLM(WfState wfState, WfNodeState nodeState, String modelPlatform, String modelName, String prompt) {
        log.info("common invoke");
        AbstractLLMService llmService = LLMContext.getServiceOrDefault(modelPlatform, modelName);
        SseAskParam sseAskParam = new SseAskParam();
        sseAskParam.setUuid(wfState.getUuid());
        sseAskParam.setModelProperties(new ChatModelBuilderProperties());
        sseAskParam.setHttpRequestParams(ChatModelRequest.builder().systemMessage(StringUtils.EMPTY).userMessage(prompt).build());
        sseAskParam.setModelName(llmService.getAiModel().getName());
        sseAskParam.setUser(wfState.getUser());
        ChatResponse response = llmService.chat(sseAskParam);
        log.info("Workflow blocking LLM completed, workflowUuid:{},responseChars:{}",
                wfState.getUuid(), StringUtils.length(response.aiMessage().text()));
        //记录节点级别的 token 消耗 | Record node-level token usage
        if (nodeState != null && nodeState.getMetrics() instanceof LLMMetrics nodeMetrics && response.metadata() != null) {
            TokenUsage tokenUsage = response.metadata().tokenUsage();
            if (tokenUsage != null) {
                nodeMetrics.setInputTokens(tokenUsage.inputTokenCount());
                nodeMetrics.setOutputTokens(tokenUsage.outputTokenCount());
            }
            nodeMetrics.setModelName(modelName);
            nodeMetrics.setModelPlatform(modelPlatform);
            //Save LLM call record
            saveLLMCallRecord(wfState, null, llmService, modelPlatform, modelName, "", tokenUsage,
                    sseAskParam.getModelProperties().getCallId());
            //工作流内 LLM 消耗计入发起用户日成本（设计验收标准 4）
            //Charge the in-workflow LLM consumption to the initiating user's daily cost
            appendWorkflowLlmCost(wfState, llmService, tokenUsage);
        }
        return NodeIOData.createByText(DEFAULT_OUTPUT_PARAM_NAME, "", response.aiMessage().text());
    }

    public static String getHumanFeedbackTip(String nodeUuid, List<WorkflowNode> wfNodes) {
        WorkflowNode wfNode = wfNodes.stream().filter(item -> item.getUuid().equals(nodeUuid)).findFirst().orElse(null);
        if (null == wfNode) {
            return "";
        }
        return HumanFeedbackNode.getTip(wfNode);
    }

    /**
     * 异步保存 LLM 调用记录 | Save LLM call record asynchronously
     */
    private static void saveLLMCallRecord(WfState wfState, WorkflowNode node, AbstractLLMService llmService,
                                          String modelPlatform, String modelName, String reasoningEffort,
                                          TokenUsage tokenUsage, String callId) {
        try {
            Long sourceId = node != null ? node.getId() : 0L;
            Long aiModelId = (llmService != null && llmService.getAiModel() != null
                    && llmService.getAiModel().getId() != null) ? llmService.getAiModel().getId() : 0L;
            LLMCallRecord record = new LLMCallRecord();
            record.setUuid(callId);
            record.setSourceType(LLMCallRecordSourceType.WORKFLOW_NODE.getValue());
            record.setSourceId(sourceId);
            record.setUserId(wfState.getUser().getId());
            record.setAiModelId(aiModelId);
            record.setModelPlatform(modelPlatform);
            record.setModelName(modelName);
            record.setReasoningEffort(StringUtils.defaultString(reasoningEffort));
            if (tokenUsage != null) {
                record.setInputTokens(tokenUsage.inputTokenCount());
                record.setOutputTokens(tokenUsage.outputTokenCount());
                record.setReasoningTokens(LLMTokenUtil.extractReasoningTokens(tokenUsage));
            }
            SpringUtil.getBean(LLMCallRecordService.class).saveRecord(record);
        } catch (Exception e) {
            log.error("Failed to save LLM call record for workflow node", e);
        }
    }

    /**
     * 工作流内 LLM 消耗计入发起用户日成本（设计验收标准 4）：工作流节点跑在 dummy
     * sseUuid 下、token 不经外层聊天入账，这里按解析出的模型 isFree 属性直接入用户
     * 账本；入账失败只记日志，不回滚已生成的节点输出
     * <p>
     * Charge LLM consumption inside a workflow to the initiating user's daily
     * cost (design acceptance criterion 4): workflow nodes run under a dummy
     * sseUuid and their tokens bypass the outer chat accounting, so the user
     * ledger is appended here directly using the resolved model's isFree flag;
     * a ledger failure only logs and never rolls back the generated node output
     */
    private static void appendWorkflowLlmCost(WfState wfState, AbstractLLMService llmService, TokenUsage tokenUsage) {
        if (null == tokenUsage) {
            return;
        }
        // totalTokenCount 个别提供商会缺省，回退 input+output，保证不漏账
        // Some providers omit totalTokenCount; fall back to input+output so the
        // charge is never missed
        Integer totalTokens = tokenUsage.totalTokenCount();
        int tokens = null != totalTokens ? totalTokens
                : (null != tokenUsage.inputTokenCount() ? tokenUsage.inputTokenCount() : 0)
                        + (null != tokenUsage.outputTokenCount() ? tokenUsage.outputTokenCount() : 0);
        try {
            // 与 LLM 记录同一模型解析来源：getServiceOrDefault 兜底时可能换成首个可用
            // 免费模型，isFree 必须取解析后服务携带的 AiModel，而不是请求参数里的名字
            // Same model-resolution source as the call record: getServiceOrDefault
            // may fall back to the first available free model, so isFree must come
            // from the resolved service's AiModel rather than the requested names
            boolean isFree = null != llmService && null != llmService.getAiModel()
                    && Boolean.TRUE.equals(llmService.getAiModel().getIsFree());
            SpringUtil.getBean(UserDayCostService.class).appendCostToUser(wfState.getUser(), tokens, isFree);
        } catch (Exception e) {
            log.error("Failed to append workflow LLM cost, workflowUuid:{}", wfState.getUuid(), e);
        }
    }
}
