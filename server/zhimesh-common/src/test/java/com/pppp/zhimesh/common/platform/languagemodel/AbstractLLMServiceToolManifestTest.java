package com.pppp.zhimesh.common.platform.languagemodel;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.util.LocalCache;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.ChatResponseMetadata;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B 实际工具清单注入的逐字节契约验证（design 契约：仅 agentic 装配路径）：开关开且
 * agentic 装配信号成立时，system message（messages 首元素）= 现状内容 + 恰一行
 * 「当前实际可用工具：{工具名}；未列出的工具不可用，不要尝试调用。」（工具名集合
 * 精确 = discoverRequestTools 装配序，单类工具平铺、内置与 MCP 并存时按执行器既有
 * isMcpTool() 分组标注；agentic 生效但装配 0 个工具的 229.8s 事故形态显式注入
 * 「无」，不跳过）；开关关、非 agentic 装配（含 MCP-only 存量路径）、挂起恢复轮
 * 三种形态 system message 与注入前逐字节一致（以「原始 systemMessage 串 + 原始
 * userMessage」的字面装配为基线断言等值）。流式（streamingChat）与阻塞（chat）
 * 两条入口同一注入口径。
 * <p>
 * Byte-for-byte contract verification of the B actually-assembled tool
 * manifest injection (design contract: agentic assembly path only): with the
 * switch on and the agentic assembly signal holding, the system message (the
 * first element of messages) = the status-quo content + exactly one line
 * "currently available tools: {names}; tools not listed are unavailable, do
 * not attempt to call them" (the name set is exact, in discoverRequestTools'
 * assembly order — flat with a single kind present, or labeled by the
 * executors' existing isMcpTool() when builtin and MCP tools coexist; the
 * 229.8s incident shape — agentic effective with zero tools wired —
 * explicitly injects "none" instead of skipping); with the switch off, a
 * non-agentic assembly (including the legacy MCP-only path), or a resumed
 * round, the system message stays byte-for-byte identical to pre-injection
 * (asserted by equality against the literal "raw systemMessage string + raw
 * userMessage" assembly baseline). The streaming (streamingChat) and
 * blocking (chat) entries share one injection convention.
 */
class AbstractLLMServiceToolManifestTest {

    private static final String SYSTEM_MESSAGE = "你是人事助手，可办理假期、员工查询等业务。";
    private static final String USER_MESSAGE = "帮我看看还有几天年假？";

    private ApplicationContext context;
    private ApplicationContext previousContext;
    private ZhiMeshProperties properties;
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
    @SuppressWarnings("unchecked")
    void setUp() {
        context = mock(ApplicationContext.class);
        // 空 entries 的 SseManager：sendToolCall 等对 null/未注册 uuid 静默短路
        // An empty-entries SseManager short-circuits sendToolCall etc. for null/unregistered uuids
        when(context.getBean(SseManager.class)).thenReturn(new SseManager());
        // 清单开关经 resolveAgentSettings → SpringUtil 读取，默认 true
        // The manifest switch is read via resolveAgentSettings → SpringUtil, default true
        properties = new ZhiMeshProperties();
        // 本套件契约 = T2 清单注入（另一层）：T4 循环控制默认开启会给金标准问句追加
        // 策略行并打回无工具直答（改变调用次数），其矩阵契约归
        // AbstractLLMServiceLoopControlTest，这里整体关闸
        // This suite's contract is the T2 manifest injection (a different
        // layer): with T4 loop control default-on, the golden question gains
        // the policy line and a toolless direct answer gets bounced (changing
        // call counts) — its matrix contract lives in
        // AbstractLLMServiceLoopControlTest, so the master is switched off here
        properties.getAgent().setLoopControlEnabled(false);
        when(context.getBean(ZhiMeshProperties.class)).thenReturn(properties);

        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ListOperations<String, String> listOperations = mock(ListOperations.class);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        llmService.useRedisTemplate(redisTemplate);

        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    @Test
    void manifestLineAppendedWithExactToolNamesWhenSwitchOnAndAgenticWired() {
        // 开关默认开 + agentic 装配信号（builtinTools 仅 agentic 分支写入）：system
        // message = 原文 + "\n" + 清单行；工具名集合与顺序精确 = 装配序；恰一行；
        // 工具规格原样保留（注入只动 system message，不动工具装配）
        // Switch on by default + the agentic assembly signal (builtinTools are
        // written by the agentic branch only): the system message = the raw
        // text + "\n" + the manifest line; the tool-name set and order are
        // exact (the assembly order); exactly one line; tool specifications
        // stay untouched (the injection only rewrites the system message)
        ChatRequest sent = blockingRequest(agenticWiredRequest());

        SystemMessage systemMessage = (SystemMessage) sent.messages().get(0);
        assertThat(systemMessage.text()).isEqualTo(SYSTEM_MESSAGE + "\n"
                + String.format(AbstractLLMService.TOOL_MANIFEST_LINE_TEMPLATE,
                "search_knowledge，ask_user"));
        // 恰一行：清单标记在 system message 中只出现一次
        // Exactly one line: the manifest marker occurs once in the system message
        assertThat(systemMessage.text().split("当前实际可用工具：", -1)).hasSize(2);
        assertThat(sent.parameters().toolSpecifications())
                .extracting(ToolSpecification::name)
                .containsExactly("search_knowledge", "ask_user");
    }

    @Test
    void manifestGroupsBuiltinAndMcpNamesWhenBothKindsWired() {
        // 内置与 MCP 并存：中段分组标注（内置工具 …；MCP 工具 …），组内顺序 = 装配序
        // （MCP 先装配、内置按列表序，内置组排前）；分组依据是执行器既有
        // isMcpTool()（装饰器透传内层），无新增元数据结构
        // Builtin and MCP tools coexist: the middle segment is group-labeled
        // ("builtin tools …; MCP tools …"), in assembly order within each
        // group (MCP assembled first, builtins in list order, the builtin
        // group leading); the grouping keys on the executors' existing
        // isMcpTool() (decorators pass it through), with no new metadata
        ChatModelRequest request = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(USER_MESSAGE)
                .mcpClients(List.of(mcpClientWithTools("get_leave_balance", "search_employee")))
                .builtinTools(List.of(fixedTool("search_knowledge"), fixedTool("ask_user")))
                .build();

        ChatRequest sent = blockingRequest(request);

        assertThat(((SystemMessage) sent.messages().get(0)).text()).isEqualTo(SYSTEM_MESSAGE + "\n"
                + String.format(AbstractLLMService.TOOL_MANIFEST_LINE_TEMPLATE,
                "内置工具 search_knowledge，ask_user；MCP 工具 get_leave_balance，search_employee"));
        assertThat(sent.parameters().toolSpecifications())
                .extracting(ToolSpecification::name)
                .containsExactly("get_leave_balance", "search_employee", "search_knowledge", "ask_user");
    }

    @Test
    void emptyAssemblyInjectsExplicitNoneWhenAgenticWired() {
        // 229.8s 事故形态：agentic 生效（策略标记 approvalRequiredTools 随 agentic
        // 装配写入）但工具装配为空——清单不跳过，显式注入「无」；请求不带任何工具规格
        // The 229.8s incident shape: agentic effective (the policy marks
        // approvalRequiredTools ride the agentic assembly) yet zero tools
        // wired — the manifest is not skipped but states "none"; the request
        // carries no tool specifications
        ChatModelRequest request = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(USER_MESSAGE)
                .approvalRequiredTools(Set.of("get_leave_balance"))
                .build();

        ChatRequest sent = blockingRequest(request);

        assertThat(((SystemMessage) sent.messages().get(0)).text()).isEqualTo(SYSTEM_MESSAGE + "\n"
                + String.format(AbstractLLMService.TOOL_MANIFEST_LINE_TEMPLATE,
                AbstractLLMService.TOOL_MANIFEST_EMPTY));
        assertThat(sent.parameters().toolSpecifications()).isEmpty();
    }

    @Test
    void switchOffKeepsSystemMessageByteIdentical() {
        // 开关关：即使 agentic 装配信号成立也不追加任何字符——与字面装配基线（原始
        // systemMessage + 原始 userMessage）逐字节相等（独立回退开关的硬契约）
        // Switch off: nothing is appended even with the agentic assembly
        // signal holding — byte-for-byte equal to the literal assembly
        // baseline (raw systemMessage + raw userMessage); the hard contract
        // of the standalone rollback switch
        properties.getAgent().setToolManifestInjectionEnabled(false);

        ChatRequest sent = blockingRequest(agenticWiredRequest());

        assertLiteralPreInjectionAssembly(sent);
    }

    @Test
    void nonAgenticAssembliesKeepSystemMessageByteIdenticalEvenWithMcpTools() {
        // 非 agentic 两形态恒不注入（开关开也不注入）：①无任何 agentic 装配信号的
        // 裸请求；②MCP-only 存量路径（非 agentic 角色的 mcpClients 直连——工具确实
        // 装配并随请求下发，但 mcpClients 不是 agentic 信号，注入会破坏非 agentic
        // 路径的字节契约）
        // Two non-agentic shapes never inject (even with the switch on):
        // (1) a bare request carrying no agentic assembly signal; (2) the
        // legacy MCP-only path (mcpClients direct wiring of a non-agentic
        // character — the tools really are assembled and sent with the
        // request, but mcpClients is not an agentic signal; injecting would
        // break the byte contract of the non-agentic paths)
        ChatModelRequest bareRequest = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(USER_MESSAGE)
                .build();
        assertLiteralPreInjectionAssembly(blockingRequest(bareRequest));

        ChatModelRequest mcpOnlyRequest = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(USER_MESSAGE)
                .mcpClients(List.of(mcpClientWithTools("get_leave_balance", "search_employee")))
                .build();
        ChatRequest sent = blockingRequest(mcpOnlyRequest);
        assertLiteralPreInjectionAssembly(sent);
        // MCP-only 形态工具确实装配（证明上面走的是「有工具但不注入」而非「无工具」）
        // The MCP-only shape really has tools assembled (proving the case
        // above is "tools present yet not injected", not "no tools")
        assertThat(sent.parameters().toolSpecifications())
                .extracting(ToolSpecification::name)
                .containsExactly("get_leave_balance", "search_employee");
    }

    @Test
    void resumedRoundKeepsCheckpointChainVerbatim() {
        // 挂起恢复轮：消息链来自检查点快照（其 system message 已含原轮清单行），
        // 不再追加——否则同一请求清单行重复；快照链逐字节透传
        // A resumed round: the message chain comes from the checkpoint
        // snapshot (whose system message already carries the original round's
        // manifest line), so nothing is appended — otherwise the manifest
        // line would duplicate within one request; the snapshot chain passes
        // through verbatim
        ChatModelRequest request = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(USER_MESSAGE)
                .builtinTools(List.of(fixedTool("search_knowledge")))
                .resumedMessages(List.of(SystemMessage.from(SYSTEM_MESSAGE), UserMessage.from(USER_MESSAGE)))
                .resumedToolCallDepth(1)
                .build();

        ChatRequest sent = blockingRequest(request);

        assertThat(sent.messages()).hasSize(2);
        assertThat(((SystemMessage) sent.messages().get(0)).text()).isEqualTo(SYSTEM_MESSAGE);
        assertThat(((UserMessage) sent.messages().get(1)).singleText()).isEqualTo(USER_MESSAGE);
    }

    @Test
    void streamingEntryInjectsManifestBeforeFirstModelCall() {
        // 流式入口（streamingChat）与阻塞入口同一注入口径：首轮模型调用收到的
        // ChatRequest 已带清单行（注入发生在工具发现之后、请求消费之前）
        // The streaming entry (streamingChat) shares the blocking entry's
        // injection convention: the ChatRequest of the first model call
        // already carries the manifest line (injected after tool discovery,
        // before the request is consumed)
        StreamingChatModel streamingModel = mock(StreamingChatModel.class);
        llmService.streamingChatModel = streamingModel;

        SseAskParam params = new SseAskParam();
        params.setUuid("manifest-streaming-uuid");
        params.setUser(new User());
        params.setHttpRequestParams(agenticWiredRequest());
        params.setModelProperties(ChatModelBuilderProperties.builder().temperature(0.7).build());
        llmService.streamingChat(params, (LLMResponseContent content, PromptMeta promptMeta, AnswerMeta answerMeta) -> {
        });

        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(streamingModel, times(1)).chat(captor.capture(), any(StreamingChatResponseHandler.class));
        assertThat(((SystemMessage) captor.getValue().messages().get(0)).text()).isEqualTo(SYSTEM_MESSAGE + "\n"
                + String.format(AbstractLLMService.TOOL_MANIFEST_LINE_TEMPLATE,
                "search_knowledge，ask_user"));
    }

    /**
     * 逐字节基线断言：注入前的字面装配 = 恰两条消息（SystemMessage 文本逐字节等于
     * 原始 systemMessage 串、UserMessage 文本等于原始 userMessage 串），且全链无
     * 清单标记——这正是注入改造前 createChatMessages 的产物
     * <p>
     * The byte-for-byte baseline assertion: the pre-injection literal
     * assembly = exactly two messages (the SystemMessage text byte-equal to
     * the raw systemMessage string, the UserMessage text equal to the raw
     * userMessage string) with no manifest marker anywhere — exactly what
     * createChatMessages produced before the injection change
     */
    private void assertLiteralPreInjectionAssembly(ChatRequest sent) {
        assertThat(sent.messages()).hasSize(2);
        assertThat(sent.messages().get(0)).isInstanceOf(SystemMessage.class);
        assertThat(((SystemMessage) sent.messages().get(0)).text()).isEqualTo(SYSTEM_MESSAGE);
        assertThat(sent.messages().get(1)).isInstanceOf(UserMessage.class);
        assertThat(((UserMessage) sent.messages().get(1)).singleText()).isEqualTo(USER_MESSAGE);
        for (ChatMessage message : sent.messages()) {
            assertThat(message.toString()).doesNotContain("当前实际可用工具");
        }
    }

    /**
     * agentic 装配信号请求：内置工具两件（discoverRequestTools 的装配序即清单序）
     * <p>
     * An agentic-signal request: two builtin tools (discoverRequestTools'
     * assembly order is the manifest order)
     */
    private ChatModelRequest agenticWiredRequest() {
        return ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(USER_MESSAGE)
                .builtinTools(List.of(fixedTool("search_knowledge"), fixedTool("ask_user")))
                .build();
    }

    /**
     * 阻塞入口（chat）：捕获首次提交给模型的 ChatRequest——经 discoverRequestTools →
     * createChatRequest → injectToolManifest 的完整真实装配
     * <p>
     * The blocking entry (chat): captures the ChatRequest first submitted to
     * the model — through the full real assembly of discoverRequestTools →
     * createChatRequest → injectToolManifest
     */
    private ChatRequest blockingRequest(ChatModelRequest request) {
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder()
                .aiMessage(AiMessage.aiMessage("好的"))
                .metadata(ChatResponseMetadata.builder().tokenUsage(new TokenUsage(10, 5)).build())
                .build());
        llmService.chatModel = chatModel;

        SseAskParam params = new SseAskParam();
        params.setUuid("manifest-blocking-uuid");
        params.setUser(new User());
        params.setHttpRequestParams(request);
        params.setModelProperties(ChatModelBuilderProperties.builder().temperature(0.7).build());
        llmService.chat(params);

        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(chatModel, times(1)).chat(captor.capture());
        return captor.getValue();
    }

    private static McpClient mcpClientWithTools(String... names) {
        McpClient client = mock(McpClient.class);
        when(client.listTools()).thenReturn(Arrays.stream(names)
                .map(name -> ToolSpecification.builder().name(name).description("mcp tool " + name).build())
                .toList());
        return client;
    }

    private static ToolExecutor fixedTool(String name) {
        return new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return ToolSpecification.builder().name(name).description("test tool " + name).build();
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                return "result of " + name;
            }
        };
    }

    /**
     * 最小可实例化的 AbstractLLMService 测试子类（模型桩可替换）
     * Minimal instantiable AbstractLLMService test subclass (swappable model stubs)
     */
    private static final class TestLLMService extends AbstractLLMService {
        private ChatModel chatModel;
        private StreamingChatModel streamingChatModel;

        private TestLLMService() {
            super(testAiModel(), new ModelPlatform());
        }

        private static AiModel testAiModel() {
            AiModel aiModel = new AiModel();
            aiModel.setMaxInputTokens(8192);
            return aiModel;
        }

        void useRedisTemplate(StringRedisTemplate template) {
            this.stringRedisTemplate = template;
        }

        @Override
        public boolean isEnabled() {
            return true;
        }

        @Override
        protected ChatModel doBuildChatModel(ChatModelBuilderProperties properties) {
            return chatModel;
        }

        @Override
        public StreamingChatModel buildStreamingChatModel(ChatModelBuilderProperties properties) {
            return streamingChatModel;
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
