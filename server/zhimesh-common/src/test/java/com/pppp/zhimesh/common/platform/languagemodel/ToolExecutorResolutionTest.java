package com.pppp.zhimesh.common.platform.languagemodel;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.platform.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ApprovalRequiredDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ArgScopeDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.McpToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.util.LocalCache;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import org.mockito.ArgumentCaptor;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.service.tool.ToolExecutionResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T2 统一 ToolExecutor 抽象的行为验证：混合注册按名解析、重名时内置优先、
 * 未知工具名兜底、超时/截断保护默认同时作用于内置与 MCP 工具
 * （mcp-guardrails-enabled=false 为回退位：MCP 工具直调不设防）、循环上限走配置。
 * <p>
 * Behavioral verification for the unified ToolExecutor abstraction: by-name
 * resolution across mixed registrations, builtin-wins name conflicts, the
 * unknown-tool fallback, guardrails (timeout/truncation) covering builtin and
 * MCP tools by default (mcp-guardrails-enabled=false is the rollback position:
 * MCP tools run direct and unprotected), and the configuration-driven loop
 * limit.
 */
class ToolExecutorResolutionTest {

    private ApplicationContext context;
    private ApplicationContext previousContext;

    private final TestLLMService llmService = new TestLLMService();

    @BeforeAll
    static void seedTtsConfig() {
        // AbstractLLMService 构造器需要 tts_setting；{} 即可得到非空 TtsSetting
        // The AbstractLLMService constructor needs tts_setting; "{}" yields a non-null TtsSetting
        LocalCache.CONFIGS.put(ZhiMeshConstant.SysConfigKey.TTS_SETTING, "{}");
    }

    @AfterAll
    static void clearTtsConfig() {
        LocalCache.CONFIGS.remove(ZhiMeshConstant.SysConfigKey.TTS_SETTING);
    }

    @BeforeEach
    void setUp() {
        context = mock(ApplicationContext.class);
        // 空 entries 的 SseManager：sendToolCall/errorAndShutdown 对未注册 uuid 直接短路
        // An empty-entries SseManager makes sendToolCall/errorAndShutdown short-circuit
        when(context.getBean(SseManager.class)).thenReturn(new SseManager());
        // 本套件契约 = 执行器解析与守护栏杆（另一层）：T5 的 Tier0 回喂后缀随总闸默认
        // 开启会改变结果消息逐字断言，其矩阵契约归 ToolRoundExecutorTest，这里整体关闸
        // This suite's contract is executor resolution and guardrails (a
        // different layer): with T5's Tier0 feedback suffix default-on the
        // result-message verbatim assertions would change — its matrix
        // contract lives in ToolRoundExecutorTest, so the master is switched
        // off here
        ZhiMeshProperties loopControlProperties = new ZhiMeshProperties();
        loopControlProperties.getAgent().setLoopControlEnabled(false);
        when(context.getBean(ZhiMeshProperties.class)).thenReturn(loopControlProperties);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    @Test
    void mixedMcpAndBuiltinToolsResolveByName() {
        McpClient mcpClient = mock(McpClient.class);
        ToolSpecification weather = toolSpec("weather");
        ToolSpecification maps = toolSpec("maps");
        when(mcpClient.listTools()).thenReturn(List.of(weather, maps));
        ToolExecutor builtin = fixedTool("search_knowledge", "kb answer");
        ChatModelRequest request = ChatModelRequest.builder()
                .mcpClients(List.of(mcpClient))
                .builtinTools(List.of(builtin))
                .build();

        Map<String, ToolExecutor> tools = discoverRequestTools(request);

        assertThat(tools).containsOnlyKeys("weather", "maps", "search_knowledge");
        assertThat(tools.get("weather")).isInstanceOf(McpToolExecutor.class);
        assertThat(tools.get("weather").spec()).isSameAs(weather);
        assertThat(tools.get("maps").spec()).isSameAs(maps);
        assertThat(tools.get("search_knowledge")).isSameAs(builtin);
    }

    @Test
    void builtinToolOverridesMcpToolOnNameConflict() {
        McpClient mcpClient = mock(McpClient.class);
        ToolSpecification conflicting = toolSpec("search");
        ToolSpecification unique = toolSpec("unique_mcp");
        when(mcpClient.listTools()).thenReturn(List.of(conflicting, unique));
        ToolExecutor builtin = fixedTool("search", "builtin answer");
        ChatModelRequest request = ChatModelRequest.builder()
                .mcpClients(List.of(mcpClient))
                .builtinTools(List.of(builtin))
                .build();

        Map<String, ToolExecutor> tools = discoverRequestTools(request);

        assertThat(tools).containsOnlyKeys("search", "unique_mcp");
        assertThat(tools.get("search")).isSameAs(builtin);
        assertThat(tools.get("unique_mcp")).isInstanceOf(McpToolExecutor.class);
    }

    @Test
    void argConstraintToolsAreWrappedWithArgScopeInnerAndApprovalOuter() {
        // 装配矩阵（argConstraints + approvalRequiredTools 同时命中同一 MCP 工具）：
        // 审批装饰器最外层、内层 delegate 为 ArgScopeDecorator（审批凭证 hash 覆盖模型
        // 原始参数，审批通过后仍要过参数域）；仅 argConstraints 命中的工具只包参数域
        // 装饰器；未命中的原样
        // Assembly matrix (argConstraints and approvalRequiredTools both hitting
        // the same MCP tool): the approval decorator outermost with an
        // ArgScopeDecorator as the inner delegate (the approval grant's hash
        // covers the model's original arguments, and an approved call still
        // passes the argument scope); a tool hit by argConstraints alone gets
        // only the argument-scope decorator; misses stay as-is
        McpClient mcpClient = mock(McpClient.class);
        ToolSpecification submit = toolSpec("submit_leave_request");
        ToolSpecification createTicket = toolSpec("create_ticket");
        ToolSpecification weather = toolSpec("weather");
        when(mcpClient.listTools()).thenReturn(List.of(submit, createTicket, weather));
        ChatModelRequest request = ChatModelRequest.builder()
                .mcpClients(List.of(mcpClient))
                .argConstraints(Map.of(
                        "submit_leave_request", Map.of("employee_name", "@caller"),
                        "create_ticket", Map.of("reporter", "@caller")))
                .approvalRequiredTools(Set.of("submit_leave_request"))
                .build();

        Map<String, ToolExecutor> tools = discoverRequestTools(request);

        ToolExecutor bothGated = tools.get("submit_leave_request");
        assertThat(bothGated).isInstanceOf(ApprovalRequiredDecorator.class);
        assertThat(ReflectionTestUtils.getField(bothGated, "delegate")).isInstanceOf(ArgScopeDecorator.class);
        assertThat(bothGated.spec()).isSameAs(submit);

        assertThat(tools.get("create_ticket")).isInstanceOf(ArgScopeDecorator.class);
        assertThat(tools.get("create_ticket").spec()).isSameAs(createTicket);
        assertThat(tools.get("weather")).isInstanceOf(McpToolExecutor.class);
    }

    @Test
    void noArgConstraintsLeavesDiscoveredMcpExecutorsUntouched() {
        // 请求不带 argConstraints（默认态）：装配零参数域门，MCP 执行器原样
        // A request without argConstraints (the default): no argument-scope
        // gate is assembled and the MCP executor stays as-is
        McpClient mcpClient = mock(McpClient.class);
        ToolSpecification submit = toolSpec("submit_leave_request");
        when(mcpClient.listTools()).thenReturn(List.of(submit));
        ChatModelRequest request = ChatModelRequest.builder()
                .mcpClients(List.of(mcpClient))
                .build();

        Map<String, ToolExecutor> tools = discoverRequestTools(request);

        assertThat(tools.get("submit_leave_request")).isInstanceOf(McpToolExecutor.class);
    }

    @Test
    void unknownToolNameYieldsErrorResultMessageWithoutThrowing() {
        ToolExecutor known = fixedTool("known", "ok");
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("known", known));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("ghost"), tools, toolContext);

        assertThat(messages).hasSize(1);
        // 未装配工具回喂明确指令（计入连续失败熔断计数，见 ToolRoundExecutorTest）
        // An unassembled tool feeds back the explicit instruction (and counts
        // into the consecutive-failure breaker, see ToolRoundExecutorTest)
        assertThat(messages.get(0).text())
                .isEqualTo(ToolRoundExecutor.UNKNOWN_TOOL_NOTICE_TEMPLATE.formatted("ghost"));
        assertThat(messages.get(0).toolName()).isEqualTo("ghost");
        assertThat(toolContext.getToolTraces()).hasSize(1);
        assertThat(toolContext.getToolTraces().get(0))
                .extracting(ToolCallTrace::getToolName, ToolCallTrace::isSuccess, ToolCallTrace::getSeq)
                .containsExactly("ghost", false, 0);
    }

    @Test
    void builtinToolResultIsTruncatedToConfiguredMaxChars() {
        stubAgentSettings(agent -> agent.setToolResultMaxChars(10));
        ToolExecutor builtin = fixedTool("search_knowledge", "x".repeat(25));
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("search_knowledge", builtin));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("search_knowledge"), tools, toolContext);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).text()).isEqualTo("x".repeat(10) + "\n...[truncated]");
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isTrue();
        assertThat(toolContext.getToolTraces().get(0).getResultSummary()).isEqualTo("x".repeat(10) + "\n...[truncated]");
    }

    @Test
    void builtinToolFailureBecomesFailureResultMessage() {
        ToolExecutor failing = new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return toolSpec("failing_tool");
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                throw new IllegalStateException("boom");
            }
        };
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("failing_tool", failing));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("failing_tool"), tools, toolContext);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).text()).isEqualTo("boom");
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isFalse();
    }

    @Test
    void builtinToolTimesOutAndReportsFailure() {
        stubAgentSettings(agent -> agent.setToolTimeoutMs(50));
        ToolExecutor slow = new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return toolSpec("slow_tool");
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) throws Exception {
                Thread.sleep(5000);
                return "late";
            }
        };
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("slow_tool", slow));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("slow_tool"), tools, toolContext);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).text())
                .contains("timed out")
                .contains("slow_tool");
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isFalse();
    }

    @Test
    void mcpToolOptsOutOfTruncationAndTimeoutWhenSwitchDisabled() {
        // 截断阈值远小于结果长度且超时极短，开关显式关闭（回退位）：MCP 工具必须
        // 原样返回，证明此时保护只作用于内置工具
        // Truncation threshold far below the result length, a tiny timeout, and
        // the switch explicitly off (rollback position): the MCP tool must return
        // verbatim, proving guardrails apply to builtin tools only there
        stubAgentSettings(agent -> {
            agent.setMcpGuardrailsEnabled(false);
            agent.setToolResultMaxChars(10);
            agent.setToolTimeoutMs(1);
        });
        McpClient client = mock(McpClient.class);
        String longText = "y".repeat(25);
        when(client.executeTool(any(ToolExecutionRequest.class)))
                .thenReturn(ToolExecutionResult.builder().resultText(longText).build());
        Map<String, ToolExecutor> tools =
                new HashMap<>(Map.of("weather", new McpToolExecutor(toolSpec("weather"), client)));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("weather"), tools, toolContext);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).text()).isEqualTo(longText);
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isTrue();
    }

    @Test
    void mcpToolKeepsDirectCallWhenGuardrailsDisabled() throws Exception {
        // 开关显式关闭（回退位）：MCP 工具直调——执行慢于超时阈值也不被打断，
        // 超长结果原样返回
        // Switch explicitly off (rollback position): the MCP tool is invoked
        // directly — an execution slower than the timeout threshold is not
        // interrupted and an oversized result comes back verbatim
        stubAgentSettings(agent -> {
            agent.setMcpGuardrailsEnabled(false);
            agent.setToolTimeoutMs(50);
            agent.setToolResultMaxChars(10);
        });
        String longText = "z".repeat(25);
        ToolExecutor slowMcp = mcpLikeTool("slow_mcp", () -> {
            Thread.sleep(200);
            return longText;
        });
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("slow_mcp", slowMcp));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("slow_mcp"), tools, toolContext);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).text()).isEqualTo(longText);
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isTrue();
    }

    @Test
    void mcpToolTimesOutWhenGuardrailsEnabled() {
        // 开关打开后 MCP 工具纳入超时：超过 tool-timeout-ms 的执行与内置工具同样按
        // 失败结果回给模型继续对话
        // With the switch on, MCP tools join the timeout: an execution exceeding
        // tool-timeout-ms is fed back to the model as a failure result, same as
        // builtin tools
        stubAgentSettings(agent -> {
            agent.setMcpGuardrailsEnabled(true);
            agent.setToolTimeoutMs(50);
        });
        ToolExecutor slowMcp = mcpLikeTool("slow_mcp", () -> {
            Thread.sleep(5000);
            return "late";
        });
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("slow_mcp", slowMcp));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("slow_mcp"), tools, toolContext);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).text())
                .contains("timed out")
                .contains("slow_mcp");
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isFalse();
    }

    @Test
    void mcpToolResultIsTruncatedWhenGuardrailsEnabled() {
        // 开关打开后 MCP 工具结果照内置工具截断到 tool-result-max-chars 并追加标记
        // With the switch on, MCP tool results are truncated to
        // tool-result-max-chars with the marker appended, same as builtin tools
        stubAgentSettings(agent -> {
            agent.setMcpGuardrailsEnabled(true);
            agent.setToolResultMaxChars(10);
        });
        String longText = "z".repeat(25);
        ToolExecutor mcp = mcpLikeTool("bulky_mcp", () -> longText);
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("bulky_mcp", mcp));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("bulky_mcp"), tools, toolContext);

        assertThat(messages).hasSize(1);
        assertThat(messages.get(0).text()).isEqualTo("z".repeat(10) + "\n...[truncated]");
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isTrue();
        assertThat(toolContext.getToolTraces().get(0).getResultSummary())
                .isEqualTo("z".repeat(10) + "\n...[truncated]");
    }

    @Test
    void toolLoopStopsAtConfiguredMaxIterations() throws Exception {
        stubAgentSettings(agent -> agent.setMaxToolIterations(2));
        StreamingChatModel streamingModel = mock(StreamingChatModel.class);
        McpClient mcpClient = mock(McpClient.class);
        ChatRequest withTools = ChatRequest.builder()
                .messages(new ArrayList<>(List.of(UserMessage.from("hi"))))
                .parameters(ChatRequestParameters.builder()
                        .toolSpecifications(ToolSpecification.builder().name("weather").build())
                        .build())
                .build();

        // 达到上限的轮次不再直接 [ERROR]，而是强制一次无工具收尾：模型恰好被调一次，
        // 且请求的工具规格被清空、末尾追加收尾指令
        // A round at the cap no longer errors immediately but forces one tool-less
        // wrap-up: the model is called exactly once, with tool specs cleared and
        // the wrap-up instruction appended
        InnerStreamChatParam exhausted = InnerStreamChatParam.builder()
                .uuid("u1")
                .sseUuid("sse-1")
                .streamingChatModel(streamingModel)
                .mcpClients(List.of(mcpClient))
                .chatRequest(withTools)
                .toolCallDepth(2)
                .build();
        ReflectionTestUtils.invokeMethod(llmService, "innerStreamingChat", exhausted);

        // 未达上限的轮次照常携带原工具规格进入模型
        // A round below the cap enters the model with the original tool specs intact
        InnerStreamChatParam proceeding = InnerStreamChatParam.builder()
                .uuid("u1")
                .sseUuid("sse-1")
                .streamingChatModel(streamingModel)
                .mcpClients(List.of(mcpClient))
                .chatRequest(withTools)
                .toolCallDepth(1)
                .build();
        ReflectionTestUtils.invokeMethod(llmService, "innerStreamingChat", proceeding);

        // 两次调用一起捕获：第 1 次是无工具收尾轮，第 2 次保留原工具规格
        // Both calls captured together: the 1st is the tool-less wrap-up, the
        // 2nd keeps the original tool specs
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(streamingModel, times(2)).chat(captor.capture(), any(StreamingChatResponseHandler.class));
        assertThat(captor.getAllValues().get(0).parameters().toolSpecifications()).isEmpty();
        assertThat(captor.getAllValues().get(0).messages()
                .get(captor.getAllValues().get(0).messages().size() - 1).toString())
                .contains(AbstractLLMService.TOOL_LIMIT_REACHED_INSTRUCTION);
        assertThat(captor.getAllValues().get(1).parameters().toolSpecifications()).hasSize(1);
    }

    @Test
    void runWorkflowRecursionFlagSurvivesExecutorHop() throws Exception {
        // 工作流线程（递归标记已置位）内再起 agent：其工具在 TOOL_EXECUTION_EXECUTOR
        // 池线程上执行，标记必须随提交线程一起传播过去，否则嵌套 run_workflow 被放行
        // An agent started inside a workflow thread (recursion flag set) runs its
        // tools on TOOL_EXECUTION_EXECUTOR pool threads: the flag must propagate
        // from the submitting thread, or a nested run_workflow gets through
        stubAgentSettings(agent -> agent.setToolTimeoutMs(5000));
        java.util.concurrent.atomic.AtomicBoolean flagOnPoolThread = new java.util.concurrent.atomic.AtomicBoolean(false);
        ToolExecutor probe = new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return toolSpec("probe_tool");
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                flagOnPoolThread.set(Boolean.TRUE.equals(
                        com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool.IN_RUN_WORKFLOW.get()));
                return "done";
            }
        };
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("probe_tool", probe));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool.IN_RUN_WORKFLOW.set(Boolean.TRUE);
        try {
            List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                    aiMessageWithRequests("probe_tool"), tools, toolContext);
            assertThat(messages.get(0).text()).isEqualTo("done");
            // 提交线程自身的标记不受池线程清理影响
            // The submitting thread's own flag is untouched by pool-thread cleanup
            assertThat(com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool.IN_RUN_WORKFLOW.get()).isTrue();
        } finally {
            com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool.IN_RUN_WORKFLOW.remove();
        }

        assertThat(flagOnPoolThread.get()).isTrue();
    }

    @Test
    void runWorkflowRecursionFlagNotLeakedOntoPoolThread() throws Exception {
        // 提交线程无标记：池线程（可能复用）绝不能看到脏标记，否则会误拒合法的 run_workflow
        // No flag on the submitting thread: a (possibly reused) pool thread must
        // never observe a stale flag, or legitimate run_workflow calls get rejected
        stubAgentSettings(agent -> agent.setToolTimeoutMs(5000));
        java.util.concurrent.atomic.AtomicBoolean flagOnPoolThread = new java.util.concurrent.atomic.AtomicBoolean(true);
        ToolExecutor probe = new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return toolSpec("probe_tool");
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                flagOnPoolThread.set(Boolean.TRUE.equals(
                        com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool.IN_RUN_WORKFLOW.get()));
                return "done";
            }
        };
        Map<String, ToolExecutor> tools = new HashMap<>(Map.of("probe_tool", probe));
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        List<ToolExecutionResultMessage> messages = createToolExecutionMessages(
                aiMessageWithRequests("probe_tool"), tools, toolContext);

        assertThat(messages.get(0).text()).isEqualTo("done");
        assertThat(flagOnPoolThread.get()).isFalse();
    }

    @Test
    void agentSettingsFallBackToDefaultsAndHonorOverrides() {
        // 未打桩时 mock 返回 null，应回退默认值（与直接 new ZhiMeshProperties() 一致）
        // Without a stub the mock returns null, so defaults must apply (same as new ZhiMeshProperties())
        ZhiMeshProperties.Agent defaults = resolveAgentSettings();
        assertThat(defaults.getMaxToolIterations()).isEqualTo(8);
        assertThat(defaults.getToolTimeoutMs()).isEqualTo(60000);
        assertThat(defaults.getToolResultMaxChars()).isEqualTo(4000);
        assertThat(defaults.isMcpGuardrailsEnabled()).isTrue();
        assertThat(defaults.getMaxToolFailuresPerTool()).isEqualTo(3);

        assertThat(new ZhiMeshProperties().getAgent().getMaxToolIterations()).isEqualTo(8);

        stubAgentSettings(agent -> {
            agent.setMaxToolIterations(3);
            agent.setToolTimeoutMs(1234);
            agent.setToolResultMaxChars(567);
        });
        ZhiMeshProperties.Agent overridden = resolveAgentSettings();
        assertThat(overridden.getMaxToolIterations()).isEqualTo(3);
        assertThat(overridden.getToolTimeoutMs()).isEqualTo(1234);
        assertThat(overridden.getToolResultMaxChars()).isEqualTo(567);
    }

    @SuppressWarnings("unchecked")
    private Map<String, ToolExecutor> discoverRequestTools(ChatModelRequest request) {
        return (Map<String, ToolExecutor>) ReflectionTestUtils.invokeMethod(llmService, "discoverRequestTools", request);
    }

    @SuppressWarnings("unchecked")
    private List<ToolExecutionResultMessage> createToolExecutionMessages(AiMessage aiMessage,
                                                                         Map<String, ToolExecutor> tools,
                                                                         ToolContext toolContext) {
        // 单轮执行层已抽到 ToolRoundExecutor：直接构造实例走公开入口，
        // 不再经由反射触达 AbstractLLMService 的私有方法
        // The per-round execution layer now lives in ToolRoundExecutor: build it
        // directly and use its public entry instead of reflecting into a
        // private AbstractLLMService method
        return new ToolRoundExecutor().executeToolRound(aiMessage, tools, toolContext, "sse-test").resultMessages();
    }

    private ZhiMeshProperties.Agent resolveAgentSettings() {
        return new ToolRoundExecutor().resolveAgentSettings();
    }

    private void stubAgentSettings(Consumer<ZhiMeshProperties.Agent> customizer) {
        ZhiMeshProperties properties = new ZhiMeshProperties();
        customizer.accept(properties.getAgent());
        // 与 setUp 同口径：本套件不看循环控制回喂（Tier0 后缀/策略行），统一关闸
        // Same convention as setUp: this suite ignores the loop-control
        // feedback (the Tier0 suffix / policy line) — the master stays off
        properties.getAgent().setLoopControlEnabled(false);
        when(context.getBean(ZhiMeshProperties.class)).thenReturn(properties);
    }

    private static AiMessage aiMessageWithRequests(String... toolNames) {
        List<ToolExecutionRequest> requests = Arrays.stream(toolNames)
                .map(name -> ToolExecutionRequest.builder()
                        .id("id-" + name)
                        .name(name)
                        .arguments("{\"query\":\"x\"}")
                        .build())
                .toList();
        return AiMessage.aiMessage(requests);
    }

    private static ToolSpecification toolSpec(String name) {
        return ToolSpecification.builder().name(name).description("test tool " + name).build();
    }

    private static ToolExecutor fixedTool(String name, String result) {
        return new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return toolSpec(name);
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                return result;
            }
        };
    }

    /** 可抛异常的工具执行体 / A tool body that may throw */
    @FunctionalInterface
    private interface ToolBody {
        String execute() throws Exception;
    }

    /**
     * isMcpTool=true 的最小 fake MCP 执行器，execute 委托 body——用于在不接真实
     * McpClient 的情况下验证 mcp-guardrails-enabled 两个取值下的循环层行为
     * <p>
     * Minimal fake MCP executor with isMcpTool=true whose execute delegates to
     * body — verifies the loop-level behavior of mcp-guardrails-enabled in both
     * positions without wiring a real McpClient.
     */
    private static ToolExecutor mcpLikeTool(String name, ToolBody body) {
        return new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return toolSpec(name);
            }

            @Override
            public boolean isMcpTool() {
                return true;
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) throws Exception {
                return body.execute();
            }
        };
    }

    /**
     * 最小可实例化的 AbstractLLMService 测试子类
     * Minimal instantiable AbstractLLMService test subclass
     */
    private static final class TestLLMService extends AbstractLLMService {
        private TestLLMService() {
            super(testAiModel(), new ModelPlatform());
        }

        private static AiModel testAiModel() {
            AiModel aiModel = new AiModel();
            aiModel.setMaxInputTokens(8192);
            return aiModel;
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        protected ChatModel doBuildChatModel(ChatModelBuilderProperties properties) {
            return null;
        }

        @Override
        public StreamingChatModel buildStreamingChatModel(ChatModelBuilderProperties properties) {
            return null;
        }

        @Override
        protected LLMException parseError(Object error) {
            return null;
        }

        @Override
        public TokenCountEstimator getTokenEstimator() {
            return null;
        }
    }
}
