package com.pppp.zhimesh.common.platform.llm;

import com.pppp.zhimesh.common.platform.languagemodel.tool.ApprovalRequiredDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ArgScopeDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.McpToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.model.chat.request.ChatRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 请求级工具装配器：负责 MCP 与内置工具发现、策略装饰器包装（参数域在内层、
 * 审批门在外层）、实际可用工具清单行注入以及 MCP 客户端资源清理。
 * <p>
 * Request-scoped tool assembler: discovers MCP and builtin tools, wraps policy
 * decorators (argument scope inner, approval gate outer), injects the actually
 * available tool manifest line into the request copy's system message, and
 * closes MCP clients.
 */
@Slf4j
final class LlmToolAssembler {

    /**
     * 实际工具清单行模板（%s = 本请求装配工具名中段：单类工具为逗号分隔平铺，
     * 内置与 MCP 并存时按 {@link #toolManifestNames} 分组标注；空装配填
     * {@link #TOOL_MANIFEST_EMPTY}）。逐字契约：文本变更需同步更新
     * AbstractLLMServiceToolManifestTest。
     */
    static final String TOOL_MANIFEST_LINE_TEMPLATE =
            "当前实际可用工具：%s；未列出的工具不可用，不要尝试调用。";

    /**
     * 清单行空装配占位：agentic 生效但本请求装配 0 个工具时仍显式注入「无」，
     * 防止静态角色提示词【能力清单】误导模型幻觉调用。
     */
    static final String TOOL_MANIFEST_EMPTY = "无";

    private final ToolRoundExecutor toolRoundExecutor;

    LlmToolAssembler(ToolRoundExecutor toolRoundExecutor) {
        this.toolRoundExecutor = Objects.requireNonNull(toolRoundExecutor, "toolRoundExecutor");
    }

    /**
     * 发现本次请求可用的全部工具：MCP 来源按参数域（内层）→ 审批门（外层）顺序
     * 包装装饰器，再合并请求级内置工具（重名时内置优先并覆盖策略装饰器）。
     */
    Map<String, ToolExecutor> discoverRequestTools(ChatModelRequest httpRequestParams) {
        List<McpClient> mcpClients = httpRequestParams.getMcpClients();
        Map<String, ToolExecutor> requestTools = new LinkedHashMap<>(getMcpToolExecutors(mcpClients));
        // 装配顺序：参数域在内层、审批在外层（审批凭证 hash 必须基于模型原始参数）
        wrapArgScopeTools(requestTools, httpRequestParams.getArgConstraints());
        wrapApprovalRequiredTools(requestTools, httpRequestParams.getApprovalRequiredTools());
        if (CollectionUtils.isNotEmpty(mcpClients)) {
            log.info("MCP tools available, clientCount:{}, toolCount:{}, toolNames:{}",
                    mcpClients.size(), requestTools.size(), requestTools.keySet());
        }

        List<ToolExecutor> builtinTools = httpRequestParams.getBuiltinTools();
        if (CollectionUtils.isNotEmpty(builtinTools)) {
            for (ToolExecutor builtinTool : builtinTools) {
                if (null == builtinTool || null == builtinTool.spec()) {
                    log.warn("Skipping invalid builtin tool without specification");
                    continue;
                }
                String toolName = builtinTool.spec().name();
                ToolExecutor previous = requestTools.put(toolName, builtinTool);
                if (null != previous) {
                    if (previous instanceof ApprovalRequiredDecorator || previous instanceof ArgScopeDecorator) {
                        log.warn("Builtin tool overrides the policy-decorated MCP tool with the same name; the policy marking (approval gate / argument scope) no longer applies, toolName:{}",
                                toolName);
                    } else {
                        log.warn("Builtin tool overrides MCP tool with the same name, toolName:{}", toolName);
                    }
                }
            }
        }
        return requestTools;
    }

    private Map<String, ToolExecutor> getMcpToolExecutors(List<McpClient> mcpClients) {
        Map<ToolSpecification, McpClient> tools = McpToolRegistry.discover(mcpClients,
                name -> log.warn("Duplicate MCP tool name detected; keeping the first provider, toolName:{}", name));
        Map<String, ToolExecutor> executors = new LinkedHashMap<>();
        tools.forEach((spec, client) -> executors.put(spec.name(), new McpToolExecutor(spec, client)));
        return executors;
    }

    /**
     * 对命中审批标记集合的 MCP 执行器就地包审批装饰器（装配期包装，McpToolExecutor 零改动）。
     */
    static void wrapApprovalRequiredTools(Map<String, ToolExecutor> executors, Set<String> approvalRequiredTools) {
        if (null == approvalRequiredTools || approvalRequiredTools.isEmpty()) {
            return;
        }
        for (String toolName : approvalRequiredTools) {
            ToolExecutor executor = executors.get(toolName);
            if (null == executor || executor.isCollaborative()) {
                continue;
            }
            executors.put(toolName, new ApprovalRequiredDecorator(executor));
        }
    }

    /**
     * 对命中参数域约束的 MCP 执行器就地包参数域装饰器（先于审批装饰器调用）。
     */
    static void wrapArgScopeTools(Map<String, ToolExecutor> executors, Map<String, Map<String, String>> argConstraints) {
        if (null == argConstraints || argConstraints.isEmpty()) {
            return;
        }
        argConstraints.forEach((toolName, params) -> {
            if (null == params || params.isEmpty()) {
                return;
            }
            ToolExecutor executor = executors.get(toolName);
            if (null == executor || executor.isCollaborative() || executor instanceof ArgScopeDecorator) {
                return;
            }
            executors.put(toolName, new ArgScopeDecorator(executor, params));
        });
    }

    List<ToolSpecification> toolSpecifications(Map<String, ToolExecutor> toolExecutorMap) {
        return toolExecutorMap.values().stream().map(ToolExecutor::spec).toList();
    }

    /**
     * agentic 装配信号判定：builtinTools / approvalRequiredTools / argConstraints 任一非空。
     * mcpClients 刻意不作为信号，保持非 agentic MCP 直连路径的字节契约。
     */
    static boolean agenticAssemblyWired(ChatModelRequest httpRequestParams) {
        return CollectionUtils.isNotEmpty(httpRequestParams.getBuiltinTools())
                || CollectionUtils.isNotEmpty(httpRequestParams.getApprovalRequiredTools())
                || null != httpRequestParams.getArgConstraints() && !httpRequestParams.getArgConstraints().isEmpty();
    }

    /**
     * 把「实际装配工具清单」行追加进已装配 ChatRequest 的 system message 副本末尾（不回写 ChatModelRequest）。
     */
    ChatRequest injectToolManifest(ChatModelRequest httpRequestParams,
                                   Map<String, ToolExecutor> requestTools,
                                   ChatRequest chatRequest) {
        if (null != httpRequestParams.getResumedMessages()
                || !toolRoundExecutor.resolveAgentSettings().isToolManifestInjectionEnabled()
                || !agenticAssemblyWired(httpRequestParams)) {
            return chatRequest;
        }
        List<ChatMessage> messages = chatRequest.messages();
        if (messages.isEmpty() || !(messages.get(0) instanceof SystemMessage systemMessage)) {
            return chatRequest;
        }
        String manifest = String.format(TOOL_MANIFEST_LINE_TEMPLATE, requestTools.isEmpty()
                ? TOOL_MANIFEST_EMPTY : toolManifestNames(requestTools));
        List<ChatMessage> injectedMessages = new ArrayList<>(messages);
        injectedMessages.set(0, SystemMessage.from(systemMessage.text() + "\n" + manifest));
        return ChatRequest.builder()
                .messages(injectedMessages)
                .parameters(chatRequest.parameters())
                .build();
    }

    /**
     * 清单行中段分组拼装：内置与 MCP 并存时按 isMcpTool() 分组标注，仅一组时平铺。
     */
    static String toolManifestNames(Map<String, ToolExecutor> requestTools) {
        List<String> builtinNames = new ArrayList<>();
        List<String> mcpNames = new ArrayList<>();
        requestTools.forEach((name, executor) ->
                (executor.isMcpTool() ? mcpNames : builtinNames).add(name));
        if (!builtinNames.isEmpty() && !mcpNames.isEmpty()) {
            return "内置工具 " + String.join("，", builtinNames)
                    + "；MCP 工具 " + String.join("，", mcpNames);
        }
        return String.join("，", !builtinNames.isEmpty() ? builtinNames : mcpNames);
    }

    void closeMcpClients(List<McpClient> mcpClients) {
        if (mcpClients == null) {
            return;
        }
        mcpClients.forEach(item -> {
            try {
                item.close();
            } catch (Exception e) {
                log.error("close mcp client error", e);
            }
        });
    }
}
