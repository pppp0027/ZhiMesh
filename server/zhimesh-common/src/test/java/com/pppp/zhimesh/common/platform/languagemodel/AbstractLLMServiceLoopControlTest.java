package com.pppp.zhimesh.common.platform.languagemodel;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.platform.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.DataQueryFastPath;
import com.pppp.zhimesh.common.platform.languagemodel.tool.LoopControlState;
import com.pppp.zhimesh.common.platform.languagemodel.tool.LoopProfileResolver;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.VerifyGate;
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
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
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
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.pppp.zhimesh.common.platform.languagemodel.tool.ForcedToolFirstPolicy.NUDGE_MESSAGE;
import static com.pppp.zhimesh.common.platform.languagemodel.tool.ForcedToolFirstPolicy.SYSTEM_POLICY_LINE;
import static com.pppp.zhimesh.common.platform.languagemodel.tool.LoopProfileResolver.DEEP_PLAN_DIRECTIVE_LINE;
import static com.pppp.zhimesh.common.platform.languagemodel.tool.VerifyGate.TIER0_SELF_CHECK_INSTRUCTION;
import static com.pppp.zhimesh.common.platform.languagemodel.tool.VerifyGate.VERDICT_REJECT_FEEDBACK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T4 循环控制接线（agent-loop-closure）的矩阵测试，夹具照
 * AbstractLLMServiceToolManifestTest / ToolLoopTokenAccountingTest / DataQueryFastPathTest。
 * 覆盖：
 * <ul>
 *   <li>装配注入（流式 + 阻塞双入口，经完整真实装配链路）：TOOL_FIRST 策略行、DEEP
 *       计划行（planDirectiveEnabled=false 不注入）、FAST 零注入；总闸关/非 agentic/
 *       无 MCP 工具/挂起恢复轮 → 逐字节现状（清单行除外——那是既有行为）；快路径命中
 *       优先于注入；</li>
 *   <li>终答收敛（nudge/Tier1）：nudge 打回一次、封顶一次、保留工具规格；Tier1 可疑
 *       → 判定拒绝 → 判词回喂续环；判定异常 fail-open；depth 打满的强制收尾轮跳过
 *       全部控制动作（含 Tier1）；</li>
 *   <li>T1 四开关默认值全 true；</li>
 *   <li>fix1 评审修复（F1/F2/F4）：TOOL_FIRST depth==0 流式正文缓冲——打回丢弃
 *       （SSE 只含最终答案一份）、接受 flush、工具轮 flush 先于工具事件、FAST/depth&gt;0/
 *       收尾轮逐字节直发；Tier1 判定模型构建异常 fail-open 不逃逸；nudge 续环序列的
 *       token 恰好一次记账（删掉 recurseWithLoopFeedback 的 cacheTokenUsage 必红）。</li>
 * </ul>
 * <p>
 * Matrix tests of the T4 loop-control wiring (agent-loop-closure), with
 * fixtures following AbstractLLMServiceToolManifestTest /
 * ToolLoopTokenAccountingTest / DataQueryFastPathTest. Coverage:
 * <ul>
 *   <li>assembly injection (both entries through the full real assembly
 *       chain): the TOOL_FIRST policy line, the DEEP plan line (not injected
 *       with planDirectiveEnabled=false), zero injection on FAST; master off /
 *       non-agentic / no MCP tools / a resumed round → byte-for-byte the
 *       status quo (the manifest line excepted — that is pre-existing
 *       behavior); the fast path hit takes priority over injection;</li>
 *   <li>final-answer convergence (nudge / Tier1): the nudge bounces once, is
 *       capped at once, keeps tool specifications; Tier1 suspicious → verdict
 *       reject → verdict feedback loops another round; a failed verdict call
 *       fails open; a cap-forced toolless wrap-up round skips every control
 *       action (Tier1 included);</li>
 *   <li>the T1 four switches all default to true;</li>
 *   <li>fix1 review fixes (F1/F2/F4): TOOL_FIRST depth==0 streaming text
 *       buffering — bounce discards (the SSE holds exactly one copy of the
 *       final answer), acceptance flushes, tool rounds flush before tool
 *       events, FAST / depth&gt;0 / wrap-up rounds stream byte-for-byte; a
 *       Tier1 verdict-model build failure fails open without escaping; the
 *       nudge loop sequence records tokens exactly once per round (removing
 *       recurseWithLoopFeedback's cacheTokenUsage must turn it red).</li>
 * </ul>
 */
class AbstractLLMServiceLoopControlTest {

    private static final String SYSTEM_MESSAGE = "你是人事助手，可办理假期、员工查询等业务。";
    /** TOOL_FIRST 金标准问句（第一人称 + 数据域词表），且其 MCP 工具不在快路径白名单 */
    private static final String TOOL_FIRST_QUESTION = "我还有多少天年假";
    /** DEEP 金标准问句（显式「先…再…」编排，无第一人称避免被 TOOL_FIRST 抢档） */
    private static final String DEEP_QUESTION = "先查询北京天气，再查询上海天气";
    /** FAST 金标准问句（第一人称但无数据域词表、无编排信号） */
    private static final String FAST_QUESTION = "你好，帮我看看天气";
    /** Tier1 判定问句（无第一人称、无编排 → FAST） */
    private static final String VERDICT_QUESTION = "帮我看看最近天气怎么样";
    /** streamingLoop 夹具请求 uuid 的 redis 记账 key（LLMTokenUtil 的 TOKEN_USAGE_KEY 口径） */
    private static final String EXPECTED_TOKEN_REDIS_KEY = "token:usage:loop-control-stream-loop-uuid";

    private ApplicationContext context;
    private ApplicationContext previousContext;
    private ZhiMeshProperties properties;
    /** LLMTokenUtil.rightPushAll 顺序追加的全部 token 键/数值（每轮 input、output 各一） */
    private List<String> recordedValues;
    private List<String> recordedKeys;
    private ListOperations<String, String> listOperations;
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
        // 循环控制开关经 resolveAgentSettings → SpringUtil 读取，默认全 true
        // The loop-control switches are read via resolveAgentSettings → SpringUtil, all true by default
        properties = new ZhiMeshProperties();
        when(context.getBean(ZhiMeshProperties.class)).thenReturn(properties);

        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        listOperations = mock(ListOperations.class);
        when(redisTemplate.opsForList()).thenReturn(listOperations);
        // SseManager.calculateToken 走 SpringUtil 获取 StringRedisTemplate
        // SseManager.calculateToken fetches StringRedisTemplate via SpringUtil
        when(context.getBean(StringRedisTemplate.class)).thenReturn(redisTemplate);
        llmService.useRedisTemplate(redisTemplate);
        // F4 token 记账断言的记录口径（照 ToolLoopTokenAccountingTest）
        // The recording convention of the F4 token-accounting assertions
        // (following ToolLoopTokenAccountingTest)
        recordedValues = new ArrayList<>();
        recordedKeys = new ArrayList<>();
        doAnswer(this::recordRightPushAll).when(listOperations).rightPushAll(anyString(), any(String[].class));

        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    // ----------------------------------------------------------------------------------
    // T1 开关默认值
    // The T1 switch defaults
    // ----------------------------------------------------------------------------------

    @Test
    void t1LoopControlSwitchesAllDefaultTrue() {
        // 灰度决策（2026-11-02 拍板）：默认全开；关 = 逐字节现状
        // The rollout decision (the 2026-11-02 call): all on by default;
        // off = byte-for-byte status quo
        ZhiMeshProperties.Agent agent = new ZhiMeshProperties().getAgent();
        assertThat(agent.isLoopControlEnabled()).isTrue();
        assertThat(agent.isForcedToolFirstEnabled()).isTrue();
        assertThat(agent.isVerifyEscalationEnabled()).isTrue();
        assertThat(agent.isPlanDirectiveEnabled()).isTrue();
    }

    // ----------------------------------------------------------------------------------
    // 装配注入：阻塞入口（chat → createBlockingChatRequest 完整真实装配）
    // Assembly injection: blocking entry (chat → createBlockingChatRequest, full real assembly)
    // ----------------------------------------------------------------------------------

    @Test
    void toolFirstPolicyLineInjectedOnBlockingEntry() {
        // TOOL_FIRST：请求副本 system message 末尾追加恰一行策略行（动作 a），工具规格
        // 原样保留；终答以 tool_calls=0 收敛时 nudge 动作 b 生效——打回恰一次（封顶），
        // 打回轮请求尾部恰一条 NUDGE UserMessage、工具规格保留（与 wrap-up 剥离相反）
        // TOOL_FIRST: exactly one policy line appended to the request copy's
        // system message tail (action a), tool specifications kept; when the
        // answer converges with tool_calls=0 the nudge (action b) fires —
        // bounced exactly once (capped), the bounced request ends with exactly
        // one NUDGE UserMessage and keeps its tool specifications (opposite of
        // wrap-up's stripping)
        List<ChatRequest> requests = blockingEntry(TOOL_FIRST_QUESTION, textAnswers("直答", "经查询后直答"));

        assertThat(((SystemMessage) requests.get(0).messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + manifest("内置工具 search_knowledge；MCP 工具 search_employee")
                        + "\n" + SYSTEM_POLICY_LINE);
        assertThat(requests.get(0).parameters().toolSpecifications()).isNotEmpty();
        assertThat(requests).hasSize(2);
        assertLastMessageIsFeedback(requests.get(1), NUDGE_MESSAGE);
        assertThat(requests.get(1).parameters().toolSpecifications()).isNotEmpty();
        long nudgeCount = requests.stream()
                .flatMap(request -> request.messages().stream())
                .filter(message -> message.toString().contains(NUDGE_MESSAGE)).count();
        assertThat(nudgeCount).isEqualTo(1);
    }

    @Test
    void deepPlanLineInjectedAndGatedBySwitch() {
        // DEEP：追加恰一行计划指令（新契约文本），不追加策略行；planDirectiveEnabled=false
        // → 不注入计划行，其余行为不变（仍 1 次模型调用，无打回）
        // DEEP: exactly one plan-directive line appended (the new contract
        // text), no policy line; with planDirectiveEnabled=false the plan line
        // is skipped and nothing else changes (still 1 model call, no bounce)
        List<ChatRequest> requests = blockingEntry(DEEP_QUESTION, textAnswers("直答"));

        assertThat(((SystemMessage) requests.get(0).messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + manifest("内置工具 search_knowledge；MCP 工具 search_employee")
                        + "\n" + DEEP_PLAN_DIRECTIVE_LINE);
        assertThat(requests.get(0).messages().get(0).toString()).doesNotContain(SYSTEM_POLICY_LINE);
        assertThat(requests).hasSize(1);

        properties.getAgent().setPlanDirectiveEnabled(false);
        List<ChatRequest> withoutPlanLine = blockingEntry(DEEP_QUESTION, textAnswers("直答"));
        assertThat(((SystemMessage) withoutPlanLine.get(0).messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + manifest("内置工具 search_knowledge；MCP 工具 search_employee"));
        assertThat(withoutPlanLine).hasSize(1);
    }

    @Test
    void fastProfileInjectsNothing() {
        // FAST：现状路径零注入——只有既有清单行（既有行为保留）
        // FAST: the status-quo path injects nothing — only the pre-existing
        // manifest line (which stays)
        List<ChatRequest> requests = blockingEntry(FAST_QUESTION, textAnswers("直答"));

        assertThat(((SystemMessage) requests.get(0).messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + manifest("内置工具 search_knowledge；MCP 工具 search_employee"));
        assertThat(requests).hasSize(1);
    }

    @Test
    void masterSwitchOffKeepsLoopControlByteIdentical() {
        // 总闸关：策略行/计划行都不追加（清单行是改造前既有行为，仍在）——循环控制层
        // 一键回退的硬契约；即使 TOOL_FIRST 金标准问句 + 个人数据特征全命中
        // Master off: neither the policy line nor the plan line is appended
        // (the manifest line is pre-existing behavior and stays) — the hard
        // contract of the loop-control layer's one-shot rollback; holds even
        // with the TOOL_FIRST golden question and its personal-data signature
        properties.getAgent().setLoopControlEnabled(false);
        List<ChatRequest> requests = blockingEntry(TOOL_FIRST_QUESTION, textAnswers("直答"));

        assertThat(((SystemMessage) requests.get(0).messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + manifest("内置工具 search_knowledge；MCP 工具 search_employee"));
        assertThat(requests).hasSize(1);
    }

    @Test
    void nonAgenticAssemblyStaysUntouchedEvenWithMcpTools() {
        // 非 agentic 装配（无任何 agentic 信号、仅 mcpClients 的存量直连路径）：
        // 清单与循环控制都不注入，system message 逐字节 = 原文（仅 1 次模型调用）
        // Non-agentic assembly (no agentic signal at all, the legacy
        // mcpClients-only direct path): neither manifest nor loop control
        // injects, the system message stays byte-for-byte the raw text (just
        // 1 model call)
        ChatModelRequest request = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(TOOL_FIRST_QUESTION)
                .mcpClients(List.of(mcpClientWithTools("search_employee")))
                .build();
        List<ChatRequest> requests = blockingEntry(request, textAnswers("直答"));

        assertThat(requests).hasSize(1);
        assertThat(((SystemMessage) requests.get(0).messages().get(0)).text()).isEqualTo(SYSTEM_MESSAGE);
    }

    @Test
    void noMcpToolsInjectsNothingEvenOnPersonalDataQuestion() {
        // 无 MCP 工具（仅内置工具的 agentic 装配）：即使问句命中个人数据特征也零注入
        // ——无工具可查时任何注入都是噪声
        // No MCP tools (an agentic assembly with builtin tools only): zero
        // injection even though the question hits the personal-data signature
        // — with nothing to query any injection is noise
        ChatModelRequest request = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(TOOL_FIRST_QUESTION)
                .builtinTools(List.of(fixedTool("search_knowledge", "result of search_knowledge")))
                .build();
        List<ChatRequest> requests = blockingEntry(request, textAnswers("直答"));

        assertThat(requests).hasSize(1);
        assertThat(((SystemMessage) requests.get(0).messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + manifest("search_knowledge"));
    }

    @Test
    void resumedRoundStaysCheckpointChainVerbatim() {
        // 挂起恢复轮：消息链来自检查点快照，清单与循环控制都不注入（快照逐字节透传）
        // A suspension-resumed round: the message chain comes from the
        // checkpoint snapshot; neither manifest nor loop control injects (the
        // snapshot passes through verbatim)
        ChatModelRequest request = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(TOOL_FIRST_QUESTION)
                .mcpClients(List.of(mcpClientWithTools("search_employee")))
                .builtinTools(List.of(fixedTool("search_knowledge", "result of search_knowledge")))
                .resumedMessages(List.of(SystemMessage.from(SYSTEM_MESSAGE), UserMessage.from(TOOL_FIRST_QUESTION)))
                .resumedToolCallDepth(1)
                .build();
        List<ChatRequest> requests = blockingEntry(request, textAnswers("直答"));

        assertThat(requests).hasSize(1);
        assertThat(requests.get(0).messages()).hasSize(2);
        assertThat(((SystemMessage) requests.get(0).messages().get(0)).text()).isEqualTo(SYSTEM_MESSAGE);
        assertThat(((UserMessage) requests.get(0).messages().get(1)).singleText()).isEqualTo(TOOL_FIRST_QUESTION);
    }

    // ----------------------------------------------------------------------------------
    // 装配注入：流式入口（streamingChat 完整真实装配）
    // Assembly injection: streaming entry (streamingChat, full real assembly)
    // ----------------------------------------------------------------------------------

    @Test
    void toolFirstPolicyLineInjectedOnStreamingEntry() {
        // 流式入口与阻塞入口同一注入口径：首轮模型调用收到的 ChatRequest 已带策略行
        // The streaming entry shares the blocking entry's injection convention:
        // the ChatRequest of the first model call already carries the policy line
        StreamingChatModel streamingModel = mock(StreamingChatModel.class);
        llmService.streamingChatModel = streamingModel;

        SseAskParam params = new SseAskParam();
        params.setUuid("loop-control-streaming-uuid");
        params.setUser(new User());
        params.setHttpRequestParams(agenticMcpRequest(TOOL_FIRST_QUESTION));
        params.setModelProperties(ChatModelBuilderProperties.builder().temperature(0.7).build());
        llmService.streamingChat(params,
                (LLMResponseContent content, PromptMeta promptMeta, AnswerMeta answerMeta) -> {
                });

        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(streamingModel, times(1)).chat(captor.capture(), any(StreamingChatResponseHandler.class));
        assertThat(((SystemMessage) captor.getValue().messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + manifest("内置工具 search_knowledge；MCP 工具 search_employee")
                        + "\n" + SYSTEM_POLICY_LINE);
    }

    @Test
    void fastPathHitSkipsLoopControlInjection() {
        // 快路径命中优先（保持顺序：快路径分流先于注入，深度 +1 即哨兵）：策略行不注入，
        // 消息链 = 装配链 + 合成 AiMessage + 结果消息；结果消息尾部已带 T5 的 Tier0
        // 自检指令（工具回喂侧接线，与装配侧注入正交）
        // The fast-path hit wins (order kept: the diversion runs before the
        // injection, the depth +1 being the sentinel): no policy line; the
        // chain = assembly chain + synthesized AiMessage + the result message,
        // whose tail carries T5's Tier0 self-check instruction (the
        // tool-feedback-side wiring, orthogonal to the assembly-side injection)
        StreamingChatModel streamingModel = mock(StreamingChatModel.class);
        llmService.streamingChatModel = streamingModel;

        SseAskParam params = new SseAskParam();
        params.setUuid("loop-control-fastpath-uuid");
        params.setUser(new User());
        params.setHttpRequestParams(ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(FASTPATH_GOLDEN_QUESTION)
                .shortTermMemoryUserMessage(FASTPATH_GOLDEN_QUESTION)
                .builtinTools(List.of(fixedTool(DataQueryFastPath.LEAVE_BALANCE_TOOL,
                        "result of " + DataQueryFastPath.LEAVE_BALANCE_TOOL)))
                .build());
        params.setToolContext(toolContextOf("张三"));
        params.setModelProperties(ChatModelBuilderProperties.builder().temperature(0.7).build());
        llmService.streamingChat(params,
                (LLMResponseContent content, PromptMeta promptMeta, AnswerMeta answerMeta) -> {
                });

        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(streamingModel, times(1)).chat(captor.capture(), any(StreamingChatResponseHandler.class));
        ChatRequest sent = captor.getValue();
        assertThat(((SystemMessage) sent.messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + manifest(DataQueryFastPath.LEAVE_BALANCE_TOOL));
        assertThat(sent.messages()).hasSize(4);
        assertThat(sent.messages().get(2)).isInstanceOf(AiMessage.class);
        ToolExecutionResultMessage resultMessage =
                (ToolExecutionResultMessage) sent.messages().get(3);
        assertThat(resultMessage.text()).endsWith(TIER0_SELF_CHECK_INSTRUCTION);
    }

    // ----------------------------------------------------------------------------------
    // 终答收敛：流式循环（innerStreamingChat + 预置 LoopControlState）
    // Final-answer convergence: streaming loop (innerStreamingChat + a preset LoopControlState)
    // ----------------------------------------------------------------------------------

    @Test
    void streamingNudgeBouncesToollessAnswerOnceAndKeepsTools() {
        // nudge（动作 b）：TOOL_FIRST 档 tool_calls=0 收敛 → 恰一次打回（封顶），打回
        // 轮请求保留工具规格（与 wrap-up 剥离工具相反）；模型重答后接受终答
        // The nudge (action b): the TOOL_FIRST profile converging with
        // tool_calls=0 → bounced exactly once (capped), the bounced request
        // keeps tool specifications (opposite of wrap-up's stripping); the
        // model's re-answer is accepted as final
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.TOOL_FIRST, TOOL_FIRST_QUESTION);
        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            if (currentRound.round.incrementAndGet() == 1) {
                handler.onCompleteResponse(textResponse("您还有5天年假", new TokenUsage(10, 5)));
            } else {
                handler.onCompleteResponse(textResponse("经查询，您还有5天年假", new TokenUsage(15, 8)));
            }
            return null;
        });

        assertThat(round.requests).hasSize(2);
        assertThat(round.requests.get(0).messages().get(0).toString()).doesNotContain(NUDGE_MESSAGE);
        assertLastMessageIsFeedback(round.requests.get(1), NUDGE_MESSAGE);
        assertThat(round.requests.get(1).parameters().toolSpecifications()).isNotEmpty();
        assertThat(state.isNudgeUsed()).isTrue();
        assertThat(round.answer.get()).isEqualTo("经查询，您还有5天年假");
    }

    @Test
    void streamingToolFirstProfileDoesNotNudgeAfterAToolRound() {
        // nudge 的 depth 守卫：TOOL_FIRST 档只要本轮真的用过工具（depth>0），纯文本终答
        // 直接受理——nudge 只针对「零工具直答」，不针对用过工具后的回答
        // The nudge depth guard: on the TOOL_FIRST profile, once the round
        // really used tools (depth > 0), a plain-text final answer is accepted
        // as-is — the nudge targets only zero-tool direct answers, not
        // answers that follow tool use
        properties.getAgent().setVerifyEscalationEnabled(false);
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.TOOL_FIRST, TOOL_FIRST_QUESTION);
        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            if (currentRound.round.incrementAndGet() == 1) {
                handler.onCompleteResponse(toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6)));
            } else {
                handler.onCompleteResponse(textResponse("经查询，您还有5天年假", new TokenUsage(40, 12)));
            }
            return null;
        }, Map.of("query_weather", fixedTool("query_weather", "ok")));

        assertThat(round.requests).hasSize(2);
        assertThat(round.requests.get(1).messages().get(round.requests.get(1).messages().size() - 1).toString())
                .doesNotContain(NUDGE_MESSAGE);
        assertThat(state.isNudgeUsed()).isFalse();
        assertThat(round.answer.get()).isEqualTo("经查询，您还有5天年假");
    }

    @Test
    void streamingTier1RejectFeedsVerdictBackAndLoopsOnce() {
        // Tier1：可疑信号（极短工具结果 + 缺口措辞）→ 独立判定调用返回「否」→ 判词回喂
        // 续环一轮（计入 depth），续环轮保留工具规格；每问恰好一次判定调用
        // Tier1: a suspicious signal (an extremely short tool result plus gap
        // phrasing) → the standalone verdict call answers 否 → the verdict is
        // fed back for one more loop round (counted into depth), the continued
        // round keeps tools; exactly one verdict call per question
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.FAST, VERDICT_QUESTION);
        ChatModel verdictModel = mock(ChatModel.class);
        List<ChatRequest> verdictRequests = new ArrayList<>();
        when(verdictModel.chat(any(ChatRequest.class))).thenAnswer(invocation -> {
            verdictRequests.add(invocation.getArgument(0));
            return textResponse("否", new TokenUsage(5, 2));
        });
        llmService.chatModel = verdictModel;

        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            int current = currentRound.round.incrementAndGet();
            if (1 == current) {
                handler.onCompleteResponse(toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6)));
            } else if (2 == current) {
                handler.onCompleteResponse(textResponse("暂时无法确认", new TokenUsage(40, 12)));
            } else {
                handler.onCompleteResponse(textResponse("经查询，您那边今天晴", new TokenUsage(60, 18)));
            }
            return null;
        }, Map.of("query_weather", fixedTool("query_weather", "ok")));

        assertThat(round.requests).hasSize(3);
        assertThat(verdictRequests).hasSize(1);
        // 判定 prompt 要素：原始问句 + 工具名 + 极短结果 + 终答全文 + 固定收口问句
        // Verdict prompt elements: the raw question + tool name + the short
        // result + the full answer + the fixed closing question
        assertThat(verdictRequests.get(0).messages().get(0).toString())
                .contains(VERDICT_QUESTION).contains("query_weather").contains("ok")
                .contains("暂时无法确认").contains("上述回答是否有工具查询结果支撑");
        assertLastMessageIsFeedback(round.requests.get(2), VERDICT_REJECT_FEEDBACK);
        assertThat(round.requests.get(2).parameters().toolSpecifications()).isNotEmpty();
        assertThat(state.isTier1Used()).isTrue();
        assertThat(state.getTier1Outcome()).isEqualTo("reject");
        assertThat(round.answer.get()).isEqualTo("经查询，您那边今天晴");
    }

    @Test
    void streamingTier1VerdictFailureFailsOpen() {
        // fail-open 契约：判定调用抛出任意异常 → 按通过处理，原终答直接接受（不续环、
        // 不向调用方传播异常）
        // The fail-open contract: any exception of the verdict call → treated
        // as a pass, the original answer accepted as final (no loop, no
        // exception propagated to the caller)
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.FAST, VERDICT_QUESTION);
        ChatModel verdictModel = mock(ChatModel.class);
        when(verdictModel.chat(any(ChatRequest.class))).thenThrow(new RuntimeException("verdict provider down"));
        llmService.chatModel = verdictModel;

        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            if (currentRound.round.incrementAndGet() == 1) {
                handler.onCompleteResponse(toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6)));
            } else {
                handler.onCompleteResponse(textResponse("暂时无法确认", new TokenUsage(40, 12)));
            }
            return null;
        }, Map.of("query_weather", fixedTool("query_weather", "ok")));

        assertThat(round.requests).hasSize(2);
        assertThat(state.getTier1Outcome()).isEqualTo("pass");
        assertThat(round.answer.get()).isEqualTo("暂时无法确认");
    }

    @Test
    void streamingCapForcedWrapUpRoundSkipsAllControlActions() {
        // depth 打满的强制收尾轮（toollessFinalRound）：一切循环控制动作跳过——即使
        // 轨迹可疑且 verify 开关开，也不发起判定调用（硬性守卫：续轮真能发生才判定）
        // The cap-forced wrap-up round (toollessFinalRound): every loop-control
        // action skipped — even with suspicious traces and the verify switch
        // on, no verdict call is issued (the hard guard: judge only when the
        // continued round can really happen)
        properties.getAgent().setMaxToolIterations(1);
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.FAST, VERDICT_QUESTION);
        ChatModel verdictModel = mock(ChatModel.class);
        llmService.chatModel = verdictModel;

        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            if (currentRound.round.incrementAndGet() == 1) {
                handler.onCompleteResponse(toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6)));
            } else {
                handler.onCompleteResponse(textResponse("您那边天气不错", new TokenUsage(40, 12)));
            }
            return null;
        }, Map.of("query_weather", fixedTool("query_weather", "ok")));

        // 第 2 次调用是收尾轮（无工具规格），控制动作全跳过，原终答直接接受
        // The 2nd call is the wrap-up round (no tool specs); all control
        // actions skipped, the original answer accepted as final
        assertThat(round.requests).hasSize(2);
        assertThat(round.requests.get(1).parameters().toolSpecifications()).isEmpty();
        verify(verdictModel, never()).chat(any(ChatRequest.class));
        assertThat(round.answer.get()).isEqualTo("您那边天气不错");
    }

    // ----------------------------------------------------------------------------------
    // fix1 评审修复：F1 正文缓冲 / F2 构建异常 fail-open / F4-① token 记账
    // fix1 review fixes: F1 text buffering / F2 build-failure fail-open / F4-(1) token accounting
    // ----------------------------------------------------------------------------------

    @Test
    void streamingNudgeLoopRecordsTokensExactlyOncePerRound() {
        // F4-①token 记账：TOOL_FIRST depth==0 直答被 nudge 打回 → 调工具 → 收敛的序列中，
        // 被回喂轮（recurseWithLoopFeedback）、工具轮（工具分支）、最终轮（calculateToken）
        // 各入账恰好一次。红性已实跑验证：删掉 recurseWithLoopFeedback 里的 cacheTokenUsage
        // 本测试必红——被打回轮的 usage 无任何其他入账点
        // F4-(1) token accounting: in the sequence where the TOOL_FIRST depth==0
        // direct answer is bounced by the nudge → a tool is called → convergence,
        // the fed-back round (recurseWithLoopFeedback), the tool round (the tool
        // branch) and the final round (calculateToken) each record exactly once.
        // Red check run for real: removing cacheTokenUsage inside
        // recurseWithLoopFeedback turns this test red — the bounced round's
        // usage has no other recorder
        properties.getAgent().setVerifyEscalationEnabled(false);
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.TOOL_FIRST, TOOL_FIRST_QUESTION);
        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            int current = currentRound.round.incrementAndGet();
            if (1 == current) {
                handler.onCompleteResponse(textResponse("您还有5天年假", new TokenUsage(10, 5)));
            } else if (2 == current) {
                handler.onCompleteResponse(toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6)));
            } else {
                handler.onCompleteResponse(textResponse("经查询，您还有5天年假", new TokenUsage(30, 8)));
            }
            return null;
        }, Map.of("query_weather", fixedTool("query_weather", "张三剩余年假5天")));

        assertThat(round.requests).hasSize(3);
        assertLastMessageIsFeedback(round.requests.get(1), NUDGE_MESSAGE);
        verify(listOperations, times(3)).rightPushAll(anyString(), any(String[].class));
        assertThat(recordedKeys).containsOnly(EXPECTED_TOKEN_REDIS_KEY);
        assertThat(recordedValues).containsExactly("10", "5", "20", "6", "30", "8");
        assertThat(round.answer.get()).isEqualTo("经查询，您还有5天年假");
    }

    @Test
    void streamingTier1VerdictModelBuildFailureFailsOpen() {
        // F2/F4-②fail-open 闭合：Tier1 判定模型的「构建」异常（此前 buildChatLLM 实参
        // 在 try 外求值会逃逸 onCompleteResponse——SSE 无 DONE/ERROR 挂死 + MCP 不关）
        // 现与调用异常同一处按通过处理：终答正常接受、无异常逃逸（invokeMethod 正常
        // 返回本身就是无逃逸的证明）
        // The F2 / F4-(2) fail-open closure: a "build" exception of the Tier1
        // verdict model (previously the buildChatLLM argument was evaluated
        // outside the try and escaped onCompleteResponse — SSE hung with no
        // DONE/ERROR and MCP clients never closed) is now treated as a pass at
        // the same spot as call failures: the answer is accepted and nothing
        // escapes (invokeMethod returning normally is itself the no-escape
        // proof)
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.FAST, VERDICT_QUESTION);
        llmService.buildChatLLMFailure = new RuntimeException("verdict model build exploded");

        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            if (currentRound.round.incrementAndGet() == 1) {
                handler.onCompleteResponse(toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6)));
            } else {
                handler.onCompleteResponse(textResponse("暂时无法确认", new TokenUsage(40, 12)));
            }
            return null;
        }, Map.of("query_weather", fixedTool("query_weather", "ok")));

        assertThat(round.requests).hasSize(2);
        assertThat(state.isTier1Used()).isTrue();
        assertThat(state.getTier1Outcome()).isEqualTo("pass");
        assertThat(round.answer.get()).isEqualTo("暂时无法确认");
    }

    @Test
    void streamingNudgeBounceNeverStreamsBouncedTextAndFlushesOnlyTheAcceptedAnswer() {
        // F1 缓冲（打回丢弃 + 接受 flush 的线级断言，MockedStatic 拦截静态 SseManager
        // ——仓库已有先例）：TOOL_FIRST depth==0 被打回轮的 partial 全程不出门；递归轮
        // 自行重新缓冲（nudge 不计深度，depth 仍 0）；接受时缓冲一次性 flush——SSE 流文本
        // 恰含最终答案一份，与落库恒等。缓冲态/缓冲区作为状态观测面随行断言
        // F1 buffering (wire-level assertion of bounce-discard + accept-flush,
        // intercepting the static SseManager with MockedStatic — precedent
        // exists in this repo): no partial of the bounced TOOL_FIRST depth==0
        // round ever leaves; the recursive round re-buffers on its own (the
        // nudge counts no depth, still 0); on acceptance the buffer is flushed
        // in one shot — the SSE stream holds exactly one copy of the final
        // answer, identical to the persisted one. Buffer state / buffer content
        // ride along as the state-side observation face
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.TOOL_FIRST, TOOL_FIRST_QUESTION);
        try (MockedStatic<SseManager> sse = mockStatic(SseManager.class, CALLS_REAL_METHODS)) {
            List<String> sent = new ArrayList<>();
            sse.when(() -> SseManager.parseAndSendPartialMsg(anyString(), anyString()))
                    .thenAnswer(invocation -> {
                        sent.add(invocation.getArgument(1));
                        return null;
                    });
            StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
                StreamingChatResponseHandler handler = invocation.getArgument(1);
                int current = currentRound.round.incrementAndGet();
                if (1 == current) {
                    handler.onPartialResponse("您还有5天");
                    // 缓冲态命中：chunk 进缓冲、缓冲态置位（直发被抑制的状态面）
                    // Buffering hit: the chunk lands in the buffer with the flag
                    // set (the state-side face of the suppressed direct send)
                    assertThat(currentRound.param.isPartialTextBuffered()).isTrue();
                    assertThat(currentRound.param.getPartialTextBuffer().toString()).isEqualTo("您还有5天");
                    handler.onCompleteResponse(textResponse("您还有5天年假", new TokenUsage(10, 5)));
                } else {
                    handler.onPartialResponse("经查询，您还有5天年假");
                    assertThat(currentRound.param.isPartialTextBuffered()).isTrue();
                    handler.onCompleteResponse(textResponse("经查询，您还有5天年假", new TokenUsage(15, 8)));
                }
                return null;
            });

            assertThat(round.requests).hasSize(2);
            assertLastMessageIsFeedback(round.requests.get(1), NUDGE_MESSAGE);
            // 打回裁决：缓冲丢弃 + 缓冲态退出；SSE 恰含接受轮 flush 的那一次
            // Bounce ruling: buffer discarded + buffering exited; the SSE holds
            // exactly the accepted round's single flush
            assertThat(round.param.getPartialTextBuffer().length()).isZero();
            assertThat(round.param.isPartialTextBuffered()).isFalse();
            assertThat(sent).containsExactly("经查询，您还有5天年假");
            assertThat(round.answer.get()).isEqualTo("经查询，您还有5天年假");
        }
    }

    @Test
    void streamingAcceptedDirectAnswerFlushesBufferBeforeCompletion() {
        // F1 缓冲（接受 flush 面，纯状态观测）：强制工具优先关闭后 depth==0 直答直接
        // 接受——缓冲先 flush（文本先于 DONE/meta）再 completeStreamingResponse：终答
        // 照常到 consumer、缓冲清空、缓冲态退出
        // F1 buffering (the accept-flush face, state observation only): with
        // forced-tool-first off, the depth==0 direct answer is accepted
        // outright — the buffer is flushed first (text before DONE / meta),
        // then completeStreamingResponse: the answer still reaches the
        // consumer, the buffer is emptied and the buffering state exits
        properties.getAgent().setForcedToolFirstEnabled(false);
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.TOOL_FIRST, TOOL_FIRST_QUESTION);
        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            if (currentRound.round.incrementAndGet() == 1) {
                handler.onPartialResponse("您还有5天");
                assertThat(currentRound.param.isPartialTextBuffered()).isTrue();
                handler.onCompleteResponse(textResponse("您还有5天年假", new TokenUsage(10, 5)));
            }
            return null;
        });

        assertThat(round.requests).hasSize(1);
        assertThat(round.param.getPartialTextBuffer().length()).isZero();
        assertThat(round.param.isPartialTextBuffered()).isFalse();
        assertThat(round.answer.get()).isEqualTo("您还有5天年假");
    }

    @Test
    void streamingToolRoundFlushesBufferBeforeToolEventsAndDepthRoundsNeverBuffer() {
        // F1 缓冲（工具轮 flush 顺序 + depth&gt;0 不缓冲）：depth==0 轮正文已缓冲后仍发出
        // 工具请求 → 工具分支先 flush 再执行工具——在工具执行器内观测「缓冲已清空且缓冲态
        // 退出」即顺序证明（flush 先于工具事件）；随后的递归轮 depth&gt;0 不缓冲
        // F1 buffering (tool-round flush order + depth&gt;0 never buffers): the
        // buffered depth==0 round still issues a tool request → the tool branch
        // flushes before executing the tool — observing "buffer emptied and
        // buffering exited" inside the tool executor proves the order (flush
        // before tool events); the following recursive round at depth&gt;0 never
        // buffers
        properties.getAgent().setVerifyEscalationEnabled(false);
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.TOOL_FIRST, TOOL_FIRST_QUESTION);
        AtomicReference<InnerStreamChatParam> paramBox = new AtomicReference<>();
        AtomicBoolean executorSawFlushedBuffer = new AtomicBoolean(false);
        AtomicBoolean depthRoundBuffered = new AtomicBoolean(true);
        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            int current = currentRound.round.incrementAndGet();
            if (1 == current) {
                handler.onPartialResponse("我先查一下");
                paramBox.set(currentRound.param);
                handler.onCompleteResponse(toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6)));
            } else {
                handler.onPartialResponse("递归轮直发");
                depthRoundBuffered.set(currentRound.param.isPartialTextBuffered());
                handler.onCompleteResponse(textResponse("经查询，天气晴", new TokenUsage(40, 12)));
            }
            return null;
        }, Map.of("query_weather", new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return ToolSpecification.builder().name("query_weather").description("test tool query_weather").build();
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                // 顺序证明：flush 先于工具事件——执行器运行时缓冲必须已清空、缓冲态已退出
                // Order proof: flush happens before tool events — at executor
                // time the buffer must be empty and the buffering state exited
                InnerStreamChatParam param = paramBox.get();
                executorSawFlushedBuffer.set(null != param && !param.isPartialTextBuffered()
                        && param.getPartialTextBuffer().length() == 0);
                return "广州今天晴，26度";
            }
        }));

        assertThat(executorSawFlushedBuffer).isTrue();
        assertThat(depthRoundBuffered).isFalse();
        assertThat(round.requests).hasSize(2);
        assertThat(round.param.getPartialTextBuffer().length()).isZero();
        assertThat(round.param.isPartialTextBuffered()).isFalse();
        assertThat(round.answer.get()).isEqualTo("经查询，天气晴");
    }

    @Test
    void capForcedWrapUpRoundNeverBuffers() {
        // F1 零改动面（收尾轮）：depth 打满的强制收尾轮（toollessFinalRound）不缓冲
        // ——partial 直发、缓冲态恒 false；收敛点跳过全部控制动作后接受路径的 flush 对
        // 空缓冲是无害 no-op
        // F1 zero-change face (the wrap-up round): the cap-forced toolless
        // wrap-up round never buffers — partials stream directly and the
        // buffering state stays false; after the convergence point skips all
        // control actions, the accept path's flush is a harmless no-op on the
        // empty buffer
        properties.getAgent().setMaxToolIterations(1);
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.FAST, VERDICT_QUESTION);
        StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
            StreamingChatResponseHandler handler = invocation.getArgument(1);
            int current = currentRound.round.incrementAndGet();
            if (1 == current) {
                handler.onCompleteResponse(toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6)));
            } else {
                handler.onPartialResponse("收尾轮直发");
                assertThat(currentRound.param.isPartialTextBuffered()).isFalse();
                assertThat(currentRound.param.getPartialTextBuffer().length()).isZero();
                handler.onCompleteResponse(textResponse("您那边天气不错", new TokenUsage(40, 12)));
            }
            return null;
        }, Map.of("query_weather", fixedTool("query_weather", "广州今天天气晴朗")));

        assertThat(round.requests).hasSize(2);
        assertThat(round.requests.get(1).parameters().toolSpecifications()).isEmpty();
        assertThat(round.param.isPartialTextBuffered()).isFalse();
        assertThat(round.param.getPartialTextBuffer().length()).isZero();
        assertThat(round.answer.get()).isEqualTo("您那边天气不错");
    }

    @Test
    void nonBufferedFastRoundStreamsPartialsDirectlyByteForByte() {
        // F1 零改动面（FAST，线级）：FAST 档 depth==0 的 partial 逐条直发（缓冲态恒
        // false、缓冲恒空、parseAndSendPartialMsg 逐 chunk 调用）——onPartialResponse
        // 路径与改造前逐字节一致
        // F1 zero-change face (FAST, wire-level): a FAST depth==0 round streams
        // every partial directly (buffering state always false, buffer always
        // empty, parseAndSendPartialMsg called per chunk) — the
        // onPartialResponse path stays byte-for-byte as before
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.FAST, FAST_QUESTION);
        try (MockedStatic<SseManager> sse = mockStatic(SseManager.class, CALLS_REAL_METHODS)) {
            List<String> sent = new ArrayList<>();
            sse.when(() -> SseManager.parseAndSendPartialMsg(anyString(), anyString()))
                    .thenAnswer(invocation -> {
                        sent.add(invocation.getArgument(1));
                        return null;
                    });
            StreamingRound round = streamingLoop(state, (currentRound, invocation) -> {
                StreamingChatResponseHandler handler = invocation.getArgument(1);
                if (currentRound.round.incrementAndGet() == 1) {
                    handler.onPartialResponse("今天");
                    // FAST 档不缓冲：缓冲态恒 false、缓冲恒空
                    // FAST never buffers: the buffering state stays false, the
                    // buffer stays empty
                    assertThat(currentRound.param.isPartialTextBuffered()).isFalse();
                    assertThat(currentRound.param.getPartialTextBuffer().length()).isZero();
                    handler.onPartialResponse("天气晴");
                    handler.onCompleteResponse(textResponse("今天天气晴", new TokenUsage(10, 5)));
                }
                return null;
            });

            assertThat(round.requests).hasSize(1);
            assertThat(sent).containsExactly("今天", "天气晴");
            assertThat(round.param.isPartialTextBuffered()).isFalse();
            assertThat(round.answer.get()).isEqualTo("今天天气晴");
        }
    }

    // ----------------------------------------------------------------------------------
    // 终答收敛：阻塞路径镜像（innerChatWithDepth 终答分支）
    // Final-answer convergence: the blocking-path mirror (innerChatWithDepth's final branch)
    // ----------------------------------------------------------------------------------

    @Test
    void blockingTier1RejectLoopsViaFinalAnswerMirror() {
        // 阻塞终答收敛镜像：工具轮后可疑 → 判定拒绝 → 判词回喂 + 计入 depth 续环一轮；
        // 判定调用用传入的阻塞 ChatModel；续环轮保留工具规格。sseUuid=null 的
        // sendToolCall 静默短路（阻塞路径无 SSE 通道），工具照常执行
        // The blocking final-answer convergence mirror: suspicious after the
        // tool round → verdict reject → the verdict fed back, looping one more
        // round counted into depth; the verdict call uses the given blocking
        // ChatModel; the continued round keeps tools. sendToolCall with a null
        // sseUuid short-circuits silently (the blocking path has no SSE
        // channel) while the tool still executes
        LoopControlState state = new LoopControlState(LoopProfileResolver.LoopProfile.FAST, VERDICT_QUESTION);
        ChatModel chatModel = mock(ChatModel.class);
        List<ChatRequest> requests = new ArrayList<>();
        AtomicInteger round = new AtomicInteger();
        when(chatModel.chat(any(ChatRequest.class))).thenAnswer(invocation -> {
            ChatRequest sent = invocation.getArgument(0);
            requests.add(sent);
            int current = round.incrementAndGet();
            if (1 == current) {
                return toolResponse(toolRequest("query_weather"), new TokenUsage(20, 6));
            }
            if (2 == current) {
                return textResponse("无法确认，建议咨询HR", new TokenUsage(40, 12));
            }
            if (3 == current) {
                // 第 3 次是 Tier1 判定调用：单条 UserMessage 承载判定 prompt
                // The 3rd is the Tier1 verdict call: one UserMessage carrying
                // the verdict prompt
                assertThat(sent.messages()).hasSize(1);
                return textResponse("否", new TokenUsage(5, 2));
            }
            return textResponse("经查询，您那边今天晴", new TokenUsage(60, 18));
        });

        ChatRequest chatRequest = ChatRequest.builder()
                .messages(new ArrayList<>(List.of(
                        SystemMessage.from(SYSTEM_MESSAGE), UserMessage.from(VERDICT_QUESTION))))
                .parameters(toolParameters())
                .build();

        ChatResponse finalResponse = ReflectionTestUtils.invokeMethod(llmService, "innerChatWithDepth",
                "loop-control-blocking-tier1-uuid", chatModel,
                // 执行器经 discoverRequestTools(chatModelRequest) 重新发现：内置
                // query_weather 随请求装配，工具轮真实执行
                // Executors are re-discovered via
                // discoverRequestTools(chatModelRequest): the builtin
                // query_weather rides the request assembly and the tool round
                // really executes
                ChatModelRequest.builder()
                        .builtinTools(List.of(fixedTool("query_weather", "ok")))
                        .build(),
                chatRequest,
                ToolContext.builder().toolTraces(new ArrayList<>()).build(), 0, state);

        assertThat(requests).hasSize(4);
        assertThat(requests.get(2).messages().get(0).toString())
                .contains(VERDICT_QUESTION).contains("query_weather").contains("ok")
                .contains("无法确认，建议咨询HR").contains("上述回答是否有工具查询结果支撑");
        assertLastMessageIsFeedback(requests.get(3), VERDICT_REJECT_FEEDBACK);
        assertThat(requests.get(3).parameters().toolSpecifications()).isNotEmpty();
        assertThat(state.isTier1Used()).isTrue();
        assertThat(state.getTier1Outcome()).isEqualTo("reject");
        assertThat(finalResponse.aiMessage().text()).isEqualTo("经查询，您那边今天晴");
    }

    // ----------------------------------------------------------------------------------
    // 测试工具 / test utilities
    // ----------------------------------------------------------------------------------

    /**
     * 快路径金标准问句（与工具白名单 {@link DataQueryFastPath#LEAVE_BALANCE_TOOL} 配对）
     * <p>
     * The fast-path golden question (paired with the whitelist tool
     * {@link DataQueryFastPath#LEAVE_BALANCE_TOOL})
     */
    private static final String FASTPATH_GOLDEN_QUESTION = "帮我看看还有几天年假？";

    /**
     * agentic + MCP 装配信号请求：内置与 MCP 各一件工具（两者皆非快路径白名单工具，
     * 避免分流干扰装配断言）
     * <p>
     * An agentic + MCP assembly-signal request: one builtin and one MCP tool
     * (neither on the fast-path whitelist, keeping the diversion out of the
     * assembly assertions)
     */
    private ChatModelRequest agenticMcpRequest(String question) {
        return ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(question)
                .mcpClients(List.of(mcpClientWithTools("search_employee")))
                .builtinTools(List.of(fixedTool("search_knowledge", "result of search_knowledge")))
                .build();
    }

    /**
     * 阻塞入口（chat）：捕获全部模型请求——经完整真实装配与循环控制接线
     * <p>
     * The blocking entry (chat): captures every model request — through the
     * full real assembly and the loop-control wiring
     */
    private List<ChatRequest> blockingEntry(String question, ChatModel scriptedAnswer) {
        return blockingEntry(agenticMcpRequest(question), scriptedAnswer);
    }

    private List<ChatRequest> blockingEntry(ChatModelRequest request, ChatModel scriptedAnswer) {
        ChatModel chatModel = mock(ChatModel.class);
        List<ChatRequest> requests = new ArrayList<>();
        when(chatModel.chat(any(ChatRequest.class))).thenAnswer(invocation -> {
            requests.add(invocation.getArgument(0));
            return scriptedAnswer.chat((ChatRequest) invocation.getArgument(0));
        });
        llmService.chatModel = chatModel;

        SseAskParam params = new SseAskParam();
        params.setUuid("loop-control-blocking-uuid");
        params.setUser(new User());
        params.setHttpRequestParams(request);
        params.setModelProperties(ChatModelBuilderProperties.builder().temperature(0.7).build());
        llmService.chat(params);
        return requests;
    }

    /**
     * 按轮次应答的阻塞模型桩（第 n 轮返回 textAnswers[n-1] 的纯文本终答）
     * <p>
     * A round-scripted blocking model stub (round n returns the plain-text
     * final answer of textAnswers[n-1])
     */
    private static ChatModel textAnswers(String... answers) {
        AtomicInteger round = new AtomicInteger();
        ChatModel chatModel = mock(ChatModel.class);
        when(chatModel.chat(any(ChatRequest.class))).thenAnswer(invocation -> {
            int index = Math.min(round.incrementAndGet() - 1, answers.length - 1);
            return textResponse(answers[index], new TokenUsage(10, 5));
        });
        return chatModel;
    }

    /**
     * 流式循环驱动（照 ToolLoopTokenAccountingTest 的夹具）：预置 LoopControlState 与
     * 工具执行器，按脚本应答并捕获全部请求；终答文本经 consumer 捕获
     * <p>
     * Streaming-loop driver (the ToolLoopTokenAccountingTest fixture): presets
     * the LoopControlState and the tool executors, answers per the script and
     * captures every request; the final answer text is captured via the consumer
     */
    private StreamingRound streamingLoop(LoopControlState state,
                                         java.util.function.BiFunction<StreamingRound, org.mockito.invocation.InvocationOnMock, Object> script) {
        return streamingLoop(state, script, Map.of());
    }

    private StreamingRound streamingLoop(LoopControlState state,
                                         java.util.function.BiFunction<StreamingRound, org.mockito.invocation.InvocationOnMock, Object> script,
                                         Map<String, ToolExecutor> toolExecutorMap) {
        StreamingChatModel streamingModel = mock(StreamingChatModel.class);
        StreamingRound round = new StreamingRound();
        doAnswer(invocation -> {
            round.requests.add(invocation.getArgument(0));
            return script.apply(round, invocation);
        }).when(streamingModel).chat(any(ChatRequest.class), any(StreamingChatResponseHandler.class));
        llmService.streamingChatModel = streamingModel;

        InnerStreamChatParam params = InnerStreamChatParam.builder()
                .uuid("loop-control-stream-loop-uuid")
                .user(new User())
                .streamingChatModel(streamingModel)
                .chatRequest(ChatRequest.builder()
                        .messages(new ArrayList<>(List.of(
                                SystemMessage.from(SYSTEM_MESSAGE), UserMessage.from(TOOL_FIRST_QUESTION))))
                        .parameters(toolParameters())
                        .build())
                .sseUuid("sse-loop-control-test")
                .toolExecutorMap(toolExecutorMap)
                .toolContext(ToolContext.builder().toolTraces(new ArrayList<>()).build())
                .loopControlState(state)
                .modelProperties(ChatModelBuilderProperties.builder().temperature(0.7).build())
                .consumer((LLMResponseContent content, PromptMeta promptMeta, AnswerMeta answerMeta) ->
                        round.answer.set(content.getContent()))
                .build();
        round.param = params;

        ReflectionTestUtils.invokeMethod(llmService, "innerStreamingChat", params);
        return round;
    }

    /**
     * 记录 LLMTokenUtil 发起的 rightPushAll 调用（key + 每轮 input/output 数值，
     * 照 ToolLoopTokenAccountingTest 的口径）
     * <p>
     * Records rightPushAll invocations issued by LLMTokenUtil (key + per-round
     * input/output values, the ToolLoopTokenAccountingTest convention)
     */
    private Object recordRightPushAll(org.mockito.invocation.InvocationOnMock invocation) {
        recordedKeys.add(invocation.getArgument(0));
        Object[] args = invocation.getArguments();
        for (int i = 1; i < args.length; i++) {
            if (args[i] instanceof String[] values) {
                recordedValues.addAll(Arrays.asList(values));
            } else {
                recordedValues.add((String) args[i]);
            }
        }
        return 1L;
    }

    private static final class StreamingRound {
        private final AtomicInteger round = new AtomicInteger();
        private final List<ChatRequest> requests = new ArrayList<>();
        private final AtomicReference<String> answer = new AtomicReference<>();
        /**
         * 循环参数引用：F1 缓冲行为断言的状态观测面（缓冲态/缓冲区在脚本内与收尾处读取）
         * <p>
         * Reference to the loop params: the state-side observation face of the
         * F1 buffering assertions (flag / buffer read inside scripts and at the
         * end of the loop)
         */
        private InnerStreamChatParam param;
    }

    /**
     * 生效工具上下文（带姓名用户 + 轨迹收集器），镜像 DataQueryFastPathTest 的形态
     * <p>
     * The effective tool context (a named user plus a trace collector), the
     * DataQueryFastPathTest shape
     */
    private static ToolContext toolContextOf(String userName) {
        User user = new User();
        user.setName(userName);
        return ToolContext.builder().user(user).toolTraces(new ArrayList<>()).build();
    }

    /**
     * 断言请求消息链尾部恰为一条指定文本的 UserMessage 反馈（nudge / Tier1 判词的
     * 注入形态）
     * <p>
     * Asserts the request's message chain ends with exactly one UserMessage
     * feedback of the given text (the injection shape of the nudge / Tier1
     * verdict)
     */
    private static void assertLastMessageIsFeedback(ChatRequest request, String feedbackText) {
        ChatMessage last = request.messages().get(request.messages().size() - 1);
        assertThat(last).isInstanceOf(UserMessage.class);
        assertThat(((UserMessage) last).singleText()).isEqualTo(feedbackText);
    }

    /**
     * 既有清单行中段（阻塞/流式装配断言用）
     * <p>
     * The pre-existing manifest line's middle segment (for the blocking /
     * streaming assembly assertions)
     */
    private static String manifest(String names) {
        return String.format(AbstractLLMService.TOOL_MANIFEST_LINE_TEMPLATE, names);
    }

    private static ChatRequestParameters toolParameters() {
        return ChatRequestParameters.builder()
                .toolSpecifications(List.of(ToolSpecification.builder()
                        .name("query_weather").description("test tool query_weather").build()))
                .build();
    }

    private static ChatResponse textResponse(String text, TokenUsage tokenUsage) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.aiMessage(text))
                .metadata(ChatResponseMetadata.builder().tokenUsage(tokenUsage).build())
                .build();
    }

    private static ChatResponse toolResponse(ToolExecutionRequest request, TokenUsage tokenUsage) {
        return ChatResponse.builder()
                .aiMessage(AiMessage.aiMessage(List.of(request)))
                .metadata(ChatResponseMetadata.builder().tokenUsage(tokenUsage).build())
                .build();
    }

    private static ToolExecutionRequest toolRequest(String name) {
        return ToolExecutionRequest.builder()
                .id("id-" + name)
                .name(name)
                .arguments("{\"city\":\"guangzhou\"}")
                .build();
    }

    private static McpClient mcpClientWithTools(String... names) {
        McpClient client = mock(McpClient.class);
        when(client.listTools()).thenReturn(Arrays.stream(names)
                .map(name -> ToolSpecification.builder().name(name).description("mcp tool " + name).build())
                .toList());
        return client;
    }

    private static ToolExecutor fixedTool(String name, String result) {
        return new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return ToolSpecification.builder().name(name).description("test tool " + name).build();
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                return result;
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
        /**
         * F2 fail-open 夹具：非空时 buildChatLLM 抛出该异常（模拟 Tier1 判定模型构建失败）
         * <p>
         * F2 fail-open fixture: when non-null, buildChatLLM throws it (simulating
         * a Tier1 verdict-model build failure)
         */
        private RuntimeException buildChatLLMFailure;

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
        public ChatModel buildChatLLM(ChatModelBuilderProperties properties) {
            if (null != buildChatLLMFailure) {
                throw buildChatLLMFailure;
            }
            return super.buildChatLLM(properties);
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
