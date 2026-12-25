package com.pppp.zhimesh.common.platform.languagemodel;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.DataQueryFastPath;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.util.LocalCache;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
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
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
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

import java.util.ArrayList;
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
 * C data_query 快路径 v1 的契约验证（design：宁可不触发不误触发、未命中逐字节
 * 回退）：
 * <ul>
 *   <li>命中直通：金标准样本（"帮我看看还有几天年假？"与"我还有几天年假"）在
 *       流式入口合成 AiMessage+结果消息注入消息链——首轮模型调用即作答轮（恰一次
 *       模型调用），工具轨迹恰 1 次 get_leave_balance（employee_name=@caller 解析
 *       为生效 ToolContext.user.name，与 ArgScopeDecorator 同源口径），工具规格
 *       原样保留；</li>
 *   <li>匹配对象是用户原话（shortTermMemoryUserMessage），不是检索增强后的
 *       userMessage；</li>
 *   <li>回退矩阵逐字节现状：未命中、写意图复合句、工具未装配、执行失败、恢复轮、
 *       开关关——消息链与注入前字面装配等值、工具零执行（执行失败/恢复轮的既有
 *       SSE/轨迹留痕除外）；</li>
 *   <li>纯规则层：守卫矩阵（写关键词/第三人称/超长/多问句/节假日日期问法不命中，
 *       余额类问法命中）、只读白名单硬编码（写入类永不进）、@caller 不可解析无参。
 * </ul>
 * <p>
 * Contract verification of the C data_query fast path v1 (design: prefer not
 * triggering over mis-triggering; byte-for-byte fallback on any miss):
 * <ul>
 *   <li>direct execution on a hit: the golden samples ("帮我看看还有几天年假？"
 *       and "我还有几天年假") get a synthesized AiMessage plus result message
 *       injected into the chain at the streaming entry — the first model call is
 *       already the answer round (exactly one model call), the trace holds
 *       exactly one get_leave_balance (employee_name resolved from the
 *       effective ToolContext.user.name, the same convention as
 *       ArgScopeDecorator), tool specifications untouched;</li>
 *   <li>matching targets the user's raw words (shortTermMemoryUserMessage), not
 *       the retrieval-augmented userMessage;</li>
 *   <li>the fallback matrix stays byte-for-byte: no hit, write-intent compound,
 *       tool not wired, execution failure, resumed round, switch off — the
 *       message chain equals the literal pre-injection assembly and no tool
 *       runs (except the honest SSE/trace residue of a failed attempt);</li>
 *   <li>pure rule layer: the guard matrix (write keywords / third person /
 *       overlong / multiple questions / holiday-date phrasings never match;
 *       balance phrasings do), the hardcoded read-only whitelist (write-shaped
 *       tools never enter), and no arguments without a resolvable @caller.
 * </ul>
 */
class DataQueryFastPathTest {

    private static final String SYSTEM_MESSAGE = "你是人事助手，可办理假期、员工查询等业务。";
    private static final String GOLDEN_QUESTION = "帮我看看还有几天年假？";
    private static final String GOLDEN_QUESTION_VARIANT = "我还有几天年假";
    private static final String LEAVE_BALANCE = DataQueryFastPath.LEAVE_BALANCE_TOOL;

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
        // 两个开关（快路径/清单注入）经 resolveAgentSettings → SpringUtil 读取，均默认 true
        // Both switches (fast path / manifest injection) are read via
        // resolveAgentSettings → SpringUtil, defaulting to true
        properties = new ZhiMeshProperties();
        // 本套件契约 = T3 快路径分流（另一层）：T4/T5 循环控制默认开启会给 fallback
        // 链追加策略行、给快路径结果消息追加 Tier0 后缀（改变逐字断言），其矩阵契约
        // 归 AbstractLLMServiceLoopControlTest / ToolRoundExecutorTest，这里整体关闸
        // This suite's contract is the T3 fast-path diversion (a different
        // layer): with T4/T5 loop control default-on, the fallback chain gains
        // the policy line and the fast-path result message gains the Tier0
        // suffix (changing verbatim assertions) — their matrix contracts live
        // in AbstractLLMServiceLoopControlTest / ToolRoundExecutorTest, so the
        // master is switched off here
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

    // ---------- 纯规则层 / pure rule layer ----------

    @Test
    void goldenSamplesMatchLeaveBalancePlan() {
        // 两个金标准样本必须命中同一注册条目：get_leave_balance + employee_name=@caller
        // Both golden samples must hit the same registry entry:
        // get_leave_balance + employee_name=@caller
        // v1 审查收紧后命中面=两个金标准样本（须含第一人称且不含领格「的」）；
        // 无第一人称或含「的」的变体转回退（见下方守卫矩阵）
        // After the v1 review tightening the hit surface = the two golden
        // samples (first-person marker present, no possessive 的); variants
        // lacking either fall back (see the guard matrix below)
        for (String question : List.of(GOLDEN_QUESTION, GOLDEN_QUESTION_VARIANT)) {
            DataQueryFastPath.FastPathPlan plan = DataQueryFastPath.match(question);
            assertThat(plan).as("question should hit: %s", question).isNotNull();
            assertThat(plan.toolName()).isEqualTo(LEAVE_BALANCE);
            assertThat(plan.argumentTemplates()).containsEntry("employee_name", DataQueryFastPath.CALLER_EXPRESSION);
        }
        // @caller 解析为当前对话用户名的参数 JSON（ArgScopeDecorator 同源口径的取值形态）
        // The @caller resolves into the arguments JSON naming the current chat user
        DataQueryFastPath.FastPathPlan plan = DataQueryFastPath.match(GOLDEN_QUESTION);
        assertThat(DataQueryFastPath.resolveArguments(plan, "张三")).isEqualTo("{\"employee_name\":\"张三\"}");
    }

    @Test
    void matcherGuardMatrixKeepsSingleIntentOnly() {
        // 守卫矩阵：写意图/第三人称（代词与人名）/无第一人称/含领格「的」/超长/
        // 多问句/节假日日期问法/无关问句一律不命中——人名与政策类是 v1 审查
        // 收紧新增（快路径会以提问者身份直通而静默答错对象）
        // Guard matrix: write intent / third person (pronouns AND names) /
        // missing first-person marker / the possessive 的 / overlong /
        // multiple questions / holiday-date phrasing / unrelated questions
        // never match — names and policy questions were added by the v1
        // review tightening (the fast lane would run as the asker and
        // silently answer for the wrong person)
        String overlong = "我的年假还剩几天" + "以及一些和年假无关的补充说明内容".repeat(4);
        assertThat(overlong.length()).isGreaterThan(DataQueryFastPath.MAX_QUERY_CHARS);
        List<String> neverHit = List.of(
                "查一下我的年假余额，顺便帮我提交请假申请",
                "帮我请假三天",
                "帮我查下余额顺便帮我销假",
                "帮他看看还有几天年假？",
                "她还有几天年假",
                "帮我查一下张三的年假余额",
                "张三还有几天年假？",
                "公司年假一般有多少天",
                "年假余额还有多少",
                "假期还剩多少",
                "查一下我的假期余额",
                "我的年假还剩几天",
                "在吗？我年假还有几天？",
                "国庆假期还有几天？",
                "今天天气怎么样？",
                "帮我看看公司的报销流程",
                overlong,
                "  ",
                "");
        for (String question : neverHit) {
            assertThat(DataQueryFastPath.match(question)).as("question should not hit: %s", question).isNull();
        }
        assertThat(DataQueryFastPath.match(null)).isNull();
        // 注册表不变量：凡命中必在只读白名单内（写入类永不进入）
        // Registry invariant: every hit is on the read-only whitelist
        // (write-shaped tools never enter)
        for (String question : List.of(GOLDEN_QUESTION, GOLDEN_QUESTION_VARIANT)) {
            DataQueryFastPath.FastPathPlan plan = DataQueryFastPath.match(question);
            assertThat(plan).isNotNull();
            assertThat(DataQueryFastPath.isWhitelistedTool(plan.toolName())).isTrue();
        }
    }

    @Test
    void whitelistIsHardcodedReadOnly() {
        // 白名单硬编码：v1 恰含假期余额查询一件，内置协作/写入形态一概拒绝
        // The hardcoded whitelist: v1 holds exactly the leave-balance lookup;
        // collaborative / write-shaped names are all rejected
        assertThat(DataQueryFastPath.isWhitelistedTool(LEAVE_BALANCE)).isTrue();
        assertThat(DataQueryFastPath.isWhitelistedTool("submit_leave")).isFalse();
        assertThat(DataQueryFastPath.isWhitelistedTool("ask_user")).isFalse();
        assertThat(DataQueryFastPath.isWhitelistedTool("run_workflow")).isFalse();
        assertThat(DataQueryFastPath.isWhitelistedTool("get_leave_balance'; drop table")).isFalse();
        assertThat(DataQueryFastPath.isWhitelistedTool(null)).isFalse();
    }

    @Test
    void unresolvableCallerYieldsNoArguments() {
        // @caller 不可解析（上下文无用户/姓名空白）→ 无参数 JSON → 分流点回退
        // An unresolvable @caller (no user on the context / blank name) yields
        // no arguments JSON, so the diversion point falls back
        DataQueryFastPath.FastPathPlan plan = DataQueryFastPath.match(GOLDEN_QUESTION);
        assertThat(plan).isNotNull();
        assertThat(DataQueryFastPath.resolveArguments(plan, null)).isNull();
        assertThat(DataQueryFastPath.resolveArguments(plan, "  ")).isNull();
        assertThat(DataQueryFastPath.resolveArguments(null, "张三")).isNull();
    }

    // ---------- 流式入口分流 / streaming-entry diversion ----------

    @Test
    void hitInjectsDirectToolRoundAndKeepsSingleModelCall() {
        ToolContext toolContext = toolContextOf("张三");
        List<String> executedArguments = new ArrayList<>();

        ChatRequest sent = streamingRequest(agenticRequest(recordingTool(LEAVE_BALANCE, executedArguments),
                GOLDEN_QUESTION, GOLDEN_QUESTION), toolContext);

        // 消息链形态：system（含 T2 清单行，作答轮与决策轮同一产物）+ 原始 user +
        // 合成 AiMessage（恰 1 个请求）+ 工具结果消息——首轮模型调用即作答轮
        // Message-chain shape: system (with the T2 manifest line, the answer
        // round shares the decision round's product) + raw user + the
        // synthesized AiMessage (exactly one request) + the tool result — the
        // first model call is already the answer round
        assertThat(sent.messages()).hasSize(4);
        assertThat(((SystemMessage) sent.messages().get(0)).text()).isEqualTo(manifestSystemMessage(LEAVE_BALANCE));
        assertThat(((UserMessage) sent.messages().get(1)).singleText()).isEqualTo(GOLDEN_QUESTION);
        AiMessage toolRoundMessage = (AiMessage) sent.messages().get(2);
        assertThat(toolRoundMessage.toolExecutionRequests()).hasSize(1);
        ToolExecutionRequest synthesized = toolRoundMessage.toolExecutionRequests().get(0);
        assertThat(synthesized.name()).isEqualTo(LEAVE_BALANCE);
        assertThat(synthesized.arguments()).isEqualTo("{\"employee_name\":\"张三\"}");
        ToolExecutionResultMessage resultMessage = (ToolExecutionResultMessage) sent.messages().get(3);
        assertThat(resultMessage.id()).isEqualTo(synthesized.id());
        assertThat(resultMessage.toolName()).isEqualTo(LEAVE_BALANCE);
        assertThat(resultMessage.text()).isEqualTo("result of " + LEAVE_BALANCE);
        // 工具真实执行恰一次，参数与 @caller 同源口径（ToolContext.user.name）
        // The tool really executed exactly once with the @caller convention's
        // arguments (ToolContext.user.name)
        assertThat(executedArguments).containsExactly("{\"employee_name\":\"张三\"}");
        // 轨迹恰 1 次 get_leave_balance 且成功（护栏/轨迹/SSE 步骤条全复用）
        // Exactly one successful get_leave_balance trace (guardrails / traces /
        // SSE step bar all reused)
        assertThat(toolContext.getToolTraces()).hasSize(1);
        ToolCallTrace trace = toolContext.getToolTraces().get(0);
        assertThat(trace.getToolName()).isEqualTo(LEAVE_BALANCE);
        assertThat(trace.isSuccess()).isTrue();
        assertThat(trace.getArgs()).isEqualTo("{\"employee_name\":\"张三\"}");
        // 工具规格原样保留：模型若仍发起工具请求由正常循环续跑
        // Tool specifications untouched: should the model still issue tool
        // requests, the normal loop continues
        assertThat(sent.parameters().toolSpecifications())
                .extracting(ToolSpecification::name)
                .containsExactly(LEAVE_BALANCE);
    }

    @Test
    void variantGoldenQuestionAlsoHits() {
        // 第二个验收样本（无问号形态）同样命中直通
        // The second acceptance sample (no question mark) hits too
        ToolContext toolContext = toolContextOf("李四");
        List<String> executedArguments = new ArrayList<>();

        ChatRequest sent = streamingRequest(agenticRequest(recordingTool(LEAVE_BALANCE, executedArguments),
                GOLDEN_QUESTION_VARIANT, GOLDEN_QUESTION_VARIANT), toolContext);

        assertThat(sent.messages()).hasSize(4);
        assertThat(executedArguments).containsExactly("{\"employee_name\":\"李四\"}");
        assertThat(toolContext.getToolTraces()).hasSize(1);
    }

    @Test
    void matchingUsesRawQuestionWhileModelSeesAugmentedMessage() {
        // 检索/记忆增强只改写 userMessage：匹配必须落在用户原话
        // (shortTermMemoryUserMessage) 上——增强文本超长也不影响命中；模型看到的
        // 仍是增强后的 userMessage（原行为）
        // Retrieval/memory augmentation rewrites only userMessage: matching
        // must land on the user's raw words (shortTermMemoryUserMessage) — an
        // overlong augmented text does not break the hit; the model still sees
        // the augmented userMessage (unchanged behavior)
        String augmented = GOLDEN_QUESTION + "\n【知识库检索结果】智聘人事系统年假管理制度规定，员工入职满一年享有带薪年假五天……（检索增强内容，长度超过快路径上限）";
        assertThat(augmented.length()).isGreaterThan(DataQueryFastPath.MAX_QUERY_CHARS);

        ChatRequest sent = streamingRequest(agenticRequest(recordingTool(LEAVE_BALANCE, new ArrayList<>()),
                augmented, GOLDEN_QUESTION), toolContextOf("张三"));

        assertThat(sent.messages()).hasSize(4);
        assertThat(((UserMessage) sent.messages().get(1)).singleText()).isEqualTo(augmented);
        assertThat(sent.messages().get(2)).isInstanceOf(AiMessage.class);
    }

    @Test
    void callerValueComesFromEffectiveToolContextUser() {
        // @caller 取值链：生效的是 params.toolContext.user（与 ArgScopeDecorator
        // 读到的同一对象），不是 params.user——两者不一致时以 ToolContext 为准；
        // SseAskParam.user 无姓名而上下文有姓名仍命中
        // The @caller chain: the effective source is params.toolContext.user
        // (the very object ArgScopeDecorator reads), not params.user — on a
        // mismatch the ToolContext wins; a nameless SseAskParam.user with a
        // named context user still hits
        List<String> executedArguments = new ArrayList<>();

        ChatRequest sent = streamingRequest(agenticRequest(recordingTool(LEAVE_BALANCE, executedArguments),
                GOLDEN_QUESTION, GOLDEN_QUESTION), toolContextOf("王五"));

        assertThat(sent.messages()).hasSize(4);
        assertThat(executedArguments).containsExactly("{\"employee_name\":\"王五\"}");
    }

    @Test
    void nonHitFallsBackWithByteIdenticalChain() {
        // 未命中：消息链与注入前字面装配逐字节等值（含 T2 清单行——那才是现状），
        // 工具零执行、零轨迹
        // No hit: the message chain equals the literal assembly byte for byte
        // (manifest line included — that IS the status quo), with zero tool
        // executions and zero traces
        List<String> executedArguments = new ArrayList<>();
        ToolContext toolContext = toolContextOf("张三");

        ChatRequest sent = streamingRequest(agenticRequest(recordingTool(LEAVE_BALANCE, executedArguments),
                "今天天气怎么样？", "今天天气怎么样？"), toolContext);

        assertLiteralFallbackChain(sent, "今天天气怎么样？");
        assertThat(executedArguments).isEmpty();
        assertThat(toolContext.getToolTraces()).isEmpty();
    }

    @Test
    void writeIntentCompoundFallsBack() {
        // 单意图守卫：写操作关键词复合句不命中，回完整决策/审批链
        // Single-intent guard: a write-intent compound never hits and takes
        // the full decision / approval chain
        String compound = "查一下我的年假余额，顺便帮我提交请假申请";
        List<String> executedArguments = new ArrayList<>();

        ChatRequest sent = streamingRequest(agenticRequest(recordingTool(LEAVE_BALANCE, executedArguments),
                compound, compound), toolContextOf("张三"));

        assertLiteralFallbackChain(sent, compound);
        assertThat(executedArguments).isEmpty();
    }

    @Test
    void toolNotAssembledFallsBack() {
        // 命中前提：目标工具确实已装配——未装配=未命中，不产生任何直通或
        // unknown-tool 回喂（T2 清单行此时已如实告知模型无此工具）
        // Hit precondition: the target tool must actually be wired — not wired
        // means no hit, no direct execution and no unknown-tool feedback (the
        // T2 manifest line has already told the model the truth by now)
        ToolContext toolContext = toolContextOf("张三");

        ChatRequest sent = streamingRequest(agenticRequest(recordingTool("search_knowledge", new ArrayList<>()),
                GOLDEN_QUESTION, GOLDEN_QUESTION), toolContext);

        // 清单行如实列出实际装配的 search_knowledge（目标工具未装配），基线按场景传名
        // The manifest line truthfully lists the actually-assembled
        // search_knowledge (the target tool is not wired); the baseline takes
        // the scenario's tool name
        assertLiteralFallbackChain(sent, GOLDEN_QUESTION, "search_knowledge");
        assertThat(toolContext.getToolTraces()).isEmpty();
    }

    @Test
    void toolExecutionFailureFallsBackToNormalLoop() {
        // 工具执行失败：消息链回到字面装配（不注入失败结果），模型照常单轮被调用；
        // 已发出的轨迹行/失败计数是真实尝试的留痕（SSE 步骤事件同口径），保留
        // Tool execution failure: the chain returns to the literal assembly
        // (no failure result injected) and the model is still called once; the
        // trace row / failure count already emitted record a real attempt (the
        // SSE step events follow the same convention) and are kept
        ToolContext toolContext = toolContextOf("张三");

        ChatRequest sent = streamingRequest(agenticRequest(failingTool(LEAVE_BALANCE),
                GOLDEN_QUESTION, GOLDEN_QUESTION), toolContext);

        assertLiteralFallbackChain(sent, GOLDEN_QUESTION);
        assertThat(toolContext.getToolTraces()).hasSize(1);
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isFalse();
        assertThat(toolContext.getToolFailureCounts()).containsEntry(LEAVE_BALANCE, 1);
    }

    @Test
    void approvalGatedToolNeverTakesFastPath() {
        // 白名单口径=无审批门只读工具：执行器被 ApprovalRequiredDecorator 包装
        // （isCollaborative=true）时不直通——审批挂起语义必须走完整循环
        // Whitelist convention = approval-free read-only tools: an executor
        // wrapped by ApprovalRequiredDecorator (isCollaborative=true) never
        // takes the fast path — approval-suspension semantics must run the
        // full loop
        ToolContext toolContext = toolContextOf("张三");
        ChatModelRequest request = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(GOLDEN_QUESTION)
                .shortTermMemoryUserMessage(GOLDEN_QUESTION)
                .mcpClients(List.of(mcpClientWithTools(LEAVE_BALANCE)))
                .approvalRequiredTools(Set.of(LEAVE_BALANCE))
                .build();

        ChatRequest sent = streamingRequest(request, toolContext);

        assertThat(sent.messages()).hasSize(2);
        assertThat(((SystemMessage) sent.messages().get(0)).text())
                .isEqualTo(SYSTEM_MESSAGE + "\n" + String.format(AbstractLLMService.TOOL_MANIFEST_LINE_TEMPLATE,
                        LEAVE_BALANCE));
        assertThat(((UserMessage) sent.messages().get(1)).singleText()).isEqualTo(GOLDEN_QUESTION);
        assertThat(toolContext.getToolTraces()).isEmpty();
    }

    @Test
    void resumedRoundNeverTriggersFastPath() {
        // 恢复轮（resumedMessages 非空且 resumedToolCallDepth>0）不触发：消息链是
        // 检查点快照的逐字节透传
        // A resumed round (resumedMessages non-null and resumedToolCallDepth>0)
        // never triggers: the message chain is the checkpoint snapshot passed
        // through verbatim
        List<String> executedArguments = new ArrayList<>();
        ChatModelRequest request = ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(GOLDEN_QUESTION)
                .shortTermMemoryUserMessage(GOLDEN_QUESTION)
                .builtinTools(List.of(recordingTool(LEAVE_BALANCE, executedArguments)))
                .resumedMessages(List.of(SystemMessage.from(SYSTEM_MESSAGE), UserMessage.from(GOLDEN_QUESTION)))
                .resumedToolCallDepth(1)
                .build();
        ToolContext toolContext = toolContextOf("张三");

        ChatRequest sent = streamingRequest(request, toolContext);

        assertThat(sent.messages()).hasSize(2);
        assertThat(((SystemMessage) sent.messages().get(0)).text()).isEqualTo(SYSTEM_MESSAGE);
        assertThat(((UserMessage) sent.messages().get(1)).singleText()).isEqualTo(GOLDEN_QUESTION);
        assertThat(executedArguments).isEmpty();
        assertThat(toolContext.getToolTraces()).isEmpty();
    }

    @Test
    void switchOffKeepsByteIdenticalFallback() {
        // 开关关（zhimesh.agent.data-query-fastpath-enabled=false）：金标准样本也
        // 不直通，消息链逐字节回到现状（T2 清单行照旧——独立回退开关）
        // Switch off (zhimesh.agent.data-query-fastpath-enabled=false): even
        // the golden sample skips the fast lane and the chain stays
        // byte-for-byte at the status quo (the T2 manifest line remains — a
        // standalone rollback switch)
        properties.getAgent().setDataQueryFastpathEnabled(false);
        List<String> executedArguments = new ArrayList<>();
        ToolContext toolContext = toolContextOf("张三");

        ChatRequest sent = streamingRequest(agenticRequest(recordingTool(LEAVE_BALANCE, executedArguments),
                GOLDEN_QUESTION, GOLDEN_QUESTION), toolContext);

        assertLiteralFallbackChain(sent, GOLDEN_QUESTION);
        assertThat(executedArguments).isEmpty();
        assertThat(toolContext.getToolTraces()).isEmpty();
    }

    // ---------- 测试工具 / test utilities ----------

    /**
     * 逐字节回退基线：恰两条消息（system = 原文 + T2 清单行、user = 原文），其后
     * 无任何合成 AiMessage / 工具结果消息——正是快路径分流前的现状装配
     * <p>
     * The byte-for-byte fallback baseline: exactly two messages (system = the
     * raw text + the T2 manifest line, user = the raw text) with no synthetic
     * AiMessage / tool result after them — exactly the pre-diversion assembly.
     */
    private static void assertLiteralFallbackChain(ChatRequest sent, String question) {
        assertLiteralFallbackChain(sent, question, LEAVE_BALANCE);
    }

    private static void assertLiteralFallbackChain(ChatRequest sent, String question, String assembledToolName) {
        assertThat(sent.messages()).hasSize(2);
        assertThat(((SystemMessage) sent.messages().get(0)).text()).isEqualTo(manifestSystemMessage(assembledToolName));
        assertThat(((UserMessage) sent.messages().get(1)).singleText()).isEqualTo(question);
        for (ChatMessage message : sent.messages()) {
            assertThat(message).isNotInstanceOf(AiMessage.class);
            assertThat(message).isNotInstanceOf(ToolExecutionResultMessage.class);
        }
    }

    /**
     * 现状 system message 基线：原文 + T2 清单行（单工具装配，工具名按场景传入——
     * 清单行如实反映实际装配集合，如未装配目标工具的场景列的是其他已装配工具）
     * <p>
     * The status-quo system-message baseline: raw text + the T2 manifest line
     * (single-tool assembly; the tool name is passed per scenario — the
     * manifest line truthfully reflects the actual assembly, e.g. a scenario
     * whose target tool is not wired lists the other assembled tool instead).
     */
    private static String manifestSystemMessage(String assembledToolName) {
        return SYSTEM_MESSAGE + "\n" + String.format(AbstractLLMService.TOOL_MANIFEST_LINE_TEMPLATE, assembledToolName);
    }

    /**
     * agentic 装配请求（内置工具按名注册，discovery 的装配序即清单序）
     * <p>
     * An agentic request (builtin tools registered by name; discovery's
     * assembly order is the manifest order).
     */
    private static ChatModelRequest agenticRequest(ToolExecutor tool, String userMessage, String rawUserMessage) {
        return ChatModelRequest.builder()
                .systemMessage(SYSTEM_MESSAGE)
                .userMessage(userMessage)
                .shortTermMemoryUserMessage(rawUserMessage)
                .builtinTools(List.of(tool))
                .build();
    }

    /**
     * 生效工具上下文（带姓名用户 + 轨迹收集器），镜像 CharacterChatService 的
     * agentic 装配形态
     * <p>
     * The effective tool context (a named user plus a trace collector),
     * mirroring CharacterChatService's agentic assembly.
     */
    private static ToolContext toolContextOf(String userName) {
        User user = new User();
        user.setName(userName);
        return ToolContext.builder().user(user).toolTraces(new ArrayList<>()).build();
    }

    /**
     * 流式入口（streamingChat）：捕获首轮提交给模型的 ChatRequest——经
     * discoverRequestTools → injectToolManifest → 快路径分流 → innerStreamingChat
     * 的完整真实装配；恰一次模型调用由 verify 锁定
     * <p>
     * The streaming entry (streamingChat): captures the ChatRequest first
     * submitted to the model — through the full real assembly of
     * discoverRequestTools → injectToolManifest → the fast-path diversion →
     * innerStreamingChat; exactly one model call is pinned by the verify.
     */
    private ChatRequest streamingRequest(ChatModelRequest request, ToolContext toolContext) {
        StreamingChatModel streamingModel = mock(StreamingChatModel.class);
        llmService.streamingChatModel = streamingModel;

        SseAskParam params = new SseAskParam();
        params.setUuid("fastpath-test-uuid");
        params.setUser(new User());
        params.setHttpRequestParams(request);
        params.setModelProperties(ChatModelBuilderProperties.builder().temperature(0.7).build());
        if (null != toolContext) {
            params.setToolContext(toolContext);
        }
        llmService.streamingChat(params, (LLMResponseContent content, PromptMeta promptMeta, AnswerMeta answerMeta) -> {
        });

        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(streamingModel, times(1)).chat(captor.capture(), any(StreamingChatResponseHandler.class));
        return captor.getValue();
    }

    private static McpClient mcpClientWithTools(String... names) {
        McpClient client = mock(McpClient.class);
        when(client.listTools()).thenReturn(Arrays.stream(names)
                .map(name -> ToolSpecification.builder().name(name).description("mcp tool " + name).build())
                .toList());
        return client;
    }

    private static ToolExecutor recordingTool(String name, List<String> argumentsSink) {
        return new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return ToolSpecification.builder().name(name).description("test tool " + name).build();
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                argumentsSink.add(request.arguments());
                return "result of " + name;
            }
        };
    }

    private static ToolExecutor failingTool(String name) {
        return new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return ToolSpecification.builder().name(name).description("test tool " + name).build();
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                throw new IllegalStateException("mcp down");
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
