package com.pppp.zhimesh.common.platform.languagemodel.tool;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.enums.PendingCheckpointKind;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 工具轮回喂组装的契约单测：未装配工具（提示词点名但本请求未装配）分支回喂明确的
 * 「不存在/不再调用」指令（逐字锁定 UNKNOWN_TOOL_NOTICE_TEMPLATE，末尾再追加 Tier0
 * 自检指令——agent-loop-closure T5）、计入连续失败熔断的 toolFailureCounts、
 * toolContext 为 null 时不 NPE；并验证预置失败数达默认阈值
 * （max-tool-failures-per-tool=3，resolveAgentSettings 无容器回退默认值）时既有
 * 熔断分支照常拦截。T5 契约另有三条：Tier0 自检指令只追加在最后一条结果消息末尾
 * （前序消息逐字节原样）、loop-control-enabled 总闸关 = 全部结果消息逐字节原样、
 * 全挂起轮（无结果消息）整块不动。sseUuid 传 null（blocking 路径口径），SSE 全程
 * 短路。
 * <p>
 * Contract tests for the tool-round feedback assembly: the unassembled-tool
 * branch (named in the prompt but not wired for this request) feeds back the
 * explicit "does not exist / do not call again" instruction (locking
 * UNKNOWN_TOOL_NOTICE_TEMPLATE verbatim, with the Tier0 self-check instruction
 * appended at the tail — agent-loop-closure T5), the occurrence counts into
 * the consecutive-failure breaker's toolFailureCounts, and a null toolContext
 * does not NPE; also verifies that failures pre-seeded to the default threshold
 * (max-tool-failures-per-tool=3, resolveAgentSettings falls back to defaults
 * with no container) still trip the existing breaker branch. Three more T5
 * contracts: the Tier0 instruction is appended only to the last result message
 * (earlier ones stay byte-identical), master loop-control off = every result
 * message stays byte-identical, and an all-suspended round (no result
 * messages) is left untouched. sseUuid is null (blocking-path convention) so
 * SSE short-circuits throughout.
 */
class ToolRoundExecutorTest {

    private ApplicationContext context;
    private ApplicationContext previousContext;

    private final ToolRoundExecutor executor = new ToolRoundExecutor();

    @BeforeEach
    void stashSpringContext() {
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
    }

    @AfterEach
    void restoreSpringContext() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
    }

    @Test
    void unknownToolFeedsExplicitNoticeAndCountsTowardBreaker() {
        // 前提钉住：无容器时回退默认 Agent 配置，Tier0 随总闸默认启用（T1 默认全开）
        // Premise pinned: with no container the default Agent config applies,
        // and Tier0 rides the master switch's default-on (T1 all-on defaults)
        assertThat(executor.resolveAgentSettings().isLoopControlEnabled()).isTrue();

        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        ToolRoundExecutor.ToolRoundOutcome outcome = executor.executeToolRound(
                aiMessage(toolRequest("ghost_tool")), Map.of(), toolContext, null);

        // 回喂指令逐字等于「模板渲染结果 + 换行 + Tier0 自检指令」——模型看到的是明确
        // 指令 + 收尾前自检引导，而非中性报错
        // The fed-back instruction equals the rendered template + newline +
        // the Tier0 self-check instruction verbatim — the model sees an
        // explicit instruction plus pre-wrap-up self-check guidance, not a
        // neutral error
        assertThat(outcome.resultMessages()).hasSize(1);
        String fedBack = outcome.resultMessages().get(0).text();
        assertThat(fedBack).isEqualTo(ToolRoundExecutor.UNKNOWN_TOOL_NOTICE_TEMPLATE.formatted("ghost_tool")
                + "\n" + VerifyGate.TIER0_SELF_CHECK_INSTRUCTION);
        assertThat(fedBack).contains("do not call it again");
        // 同一出现计入连续失败熔断计数（与真实执行失败共用同一张表）
        // The occurrence counts into the consecutive-failure breaker (the same
        // map real execution failures write to)
        assertThat(toolContext.getToolFailureCounts()).containsEntry("ghost_tool", 1);
        // 轨迹同样记录该指令，且保留原始结果（Tier0 是回喂侧引导，不污染落库轨迹）
        // The trace records the instruction too, keeping the raw result (Tier0
        // is feedback-side guidance and never pollutes the persisted trace)
        assertThat(toolContext.getToolTraces()).hasSize(1);
        ToolCallTrace trace = toolContext.getToolTraces().get(0);
        assertThat(trace.getToolName()).isEqualTo("ghost_tool");
        assertThat(trace.isSuccess()).isFalse();
        assertThat(trace.getResultSummary()).contains("does not exist");
        assertThat(trace.getResultSummary()).doesNotContain("回答前自检");
    }

    @Test
    void preSeededFailuresAtThresholdTripTheExistingBreaker() {
        // 无容器时 resolveAgentSettings 回退默认值，阈值即默认 3（前置断言钉住前提）
        // With no container resolveAgentSettings falls back to defaults, so the
        // threshold is the default 3 (the upfront assertion pins that premise)
        int defaultThreshold = executor.resolveAgentSettings().getMaxToolFailuresPerTool();
        assertThat(defaultThreshold).isEqualTo(3);

        AtomicInteger realExecutions = new AtomicInteger();
        ToolContext toolContext = ToolContext.builder().build();
        toolContext.getToolFailureCounts().put("fetch", defaultThreshold);

        ToolRoundExecutor.ToolRoundOutcome outcome = executor.executeToolRound(
                aiMessage(toolRequest("fetch")), Map.of("fetch", countingTool("fetch", realExecutions)),
                toolContext, null);

        // 预置失败数达阈值 → 走既有熔断分支：回喂熔断说明，不再真实执行
        // Failures pre-seeded to the threshold → the existing breaker branch:
        // the breaker notice is fed back and the tool never really executes
        assertThat(outcome.resultMessages()).hasSize(1);
        assertThat(outcome.resultMessages().get(0).text()).contains("is now disabled");
        assertThat(realExecutions.get()).isZero();
    }

    @Test
    void nullToolContextStillFeedsNoticeWithoutNpe() {
        ToolRoundExecutor.ToolRoundOutcome outcome = executor.executeToolRound(
                aiMessage(toolRequest("ghost_tool")), Map.of(), null, null);

        // blocking 等路径 toolContext 可为 null：不 NPE，仍回喂新指令
        // toolContext may be null on the blocking path: no NPE, and the new
        // instruction is still fed back
        assertThat(outcome.resultMessages()).hasSize(1);
        assertThat(outcome.resultMessages().get(0).text()).contains("do not call it again");
    }

    @Test
    void tier0SelfCheckAppendedOnlyToLastResultMessageWhenMasterOn() {
        // T5 契约：同轮多条结果消息时，Tier0 自检指令只追加在最后一条末尾——前序消息
        // 逐字节原样（追加非遍历；多工具一轮后模型的自检对象是整轮结果）
        // The T5 contract: with several result messages in one round, the
        // Tier0 instruction is appended only to the last one — earlier ones
        // stay byte-identical (an append, not a sweep; the model's self-check
        // reads the whole round)
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        ToolRoundExecutor.ToolRoundOutcome outcome = executor.executeToolRound(
                aiMessage(toolRequest("fetch"), toolRequest("probe")),
                Map.of("fetch", fixedTool("fetch", "ok"), "probe", fixedTool("probe", "ok2")),
                toolContext, null);

        assertThat(outcome.resultMessages()).hasSize(2);
        assertThat(outcome.resultMessages().get(0).text()).isEqualTo("ok");
        assertThat(outcome.resultMessages().get(1).text())
                .isEqualTo("ok2" + "\n" + VerifyGate.TIER0_SELF_CHECK_INSTRUCTION);
        // 轨迹保留两个工具的原始结果（不被后缀污染）
        // Traces keep both tools' raw results (unpolluted by the suffix)
        assertThat(toolContext.getToolTraces()).hasSize(2);
        assertThat(toolContext.getToolTraces().get(0).getResultSummary()).isEqualTo("ok");
        assertThat(toolContext.getToolTraces().get(1).getResultSummary()).isEqualTo("ok2");
    }

    @Test
    void masterOffKeepsResultMessagesByteIdentical() {
        // T5 契约：loop-control-enabled 总闸关 = 全部结果消息逐字节原样（独立回退
        // 开关的硬契约；Tier0 是循环控制层的组成部分，随总闸一起下线）
        // The T5 contract: master loop-control off = every result message stays
        // byte-identical (the hard contract of the standalone rollback switch;
        // Tier0 belongs to the loop-control layer and goes down with the
        // master)
        ApplicationContext mockContext = mock(ApplicationContext.class);
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getAgent().setLoopControlEnabled(false);
        when(mockContext.getBean(ZhiMeshProperties.class)).thenReturn(properties);
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", mockContext);

        try {
            ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

            ToolRoundExecutor.ToolRoundOutcome outcome = executor.executeToolRound(
                    aiMessage(toolRequest("fetch"), toolRequest("probe")),
                    Map.of("fetch", fixedTool("fetch", "ok"), "probe", fixedTool("probe", "ok2")),
                    toolContext, null);

            assertThat(outcome.resultMessages()).hasSize(2);
            assertThat(outcome.resultMessages().get(0).text()).isEqualTo("ok");
            assertThat(outcome.resultMessages().get(1).text()).isEqualTo("ok2");
            assertThat(outcome.resultMessages().get(1).text()).doesNotContain("回答前自检");
        } finally {
            ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
        }
    }

    @Test
    void allSuspendedRoundYieldsNoResultMessagesAndStaysUntouched() {
        // T5 契约：全挂起轮没有 result messages（挂起请求的结果由恢复轮统一注入）——
        // 追加逻辑无从作用也无须作用，整块跳过；轨迹照常记录（question 文本）
        // The T5 contract: an all-suspended round has no result messages (the
        // suspended request's results are injected by the resume round) — the
        // append has nothing to act on and the whole block is skipped; the
        // trace is recorded as usual (the question text)
        ToolContext toolContext = ToolContext.builder()
                .toolTraces(new ArrayList<>())
                .suspensionSink((signal, snapshot, depth, suspensionCount) -> "ckpt-uuid-1")
                .build();

        ToolRoundExecutor.ToolRoundOutcome outcome = executor.executeToolRound(
                aiMessage(toolRequest("ask_user")), Map.of("ask_user", suspendingTool()), toolContext, null);

        assertThat(outcome.resultMessages()).isEmpty();
        assertThat(toolContext.getToolTraces()).hasSize(1);
        assertThat(toolContext.getToolTraces().get(0).getToolName()).isEqualTo("ask_user");
        assertThat(toolContext.getToolTraces().get(0).isSuccess()).isTrue();
        assertThat(toolContext.getToolTraces().get(0).getResultSummary()).isEqualTo("你负责哪个部门？");
    }

    // ==================== 构造与桩 / Construction and stubs ====================

    private static AiMessage aiMessage(ToolExecutionRequest... requests) {
        return AiMessage.aiMessage(List.of(requests));
    }

    private static ToolExecutionRequest toolRequest(String name) {
        return ToolExecutionRequest.builder()
                .id("id-" + name)
                .name(name)
                .arguments("{\"query\":\"example\"}")
                .build();
    }

    private static ToolExecutor countingTool(String name, AtomicInteger executions) {
        return new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return ToolSpecification.builder().name(name).description("test tool " + name).build();
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                executions.incrementAndGet();
                return "ok";
            }
        };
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
     * 协作类工具桩：execute 置位挂起信号（镜像 AskUserTool 的挂起形态）
     * <p>
     * A collaborative tool stub: execute raises the suspension signal (the
     * AskUserTool suspension shape)
     */
    private static ToolExecutor suspendingTool() {
        return new ToolExecutor() {
            @Override
            public ToolSpecification spec() {
                return ToolSpecification.builder().name("ask_user").description("test tool ask_user").build();
            }

            @Override
            public boolean isCollaborative() {
                return true;
            }

            @Override
            public String execute(ToolExecutionRequest request, ToolContext toolContext) {
                toolContext.setSuspensionSignal(SuspensionSignal.builder()
                        .kind(PendingCheckpointKind.ASK_USER)
                        .toolName("ask_user")
                        .requestId(request.id())
                        .question("你负责哪个部门？")
                        .build());
                return null;
            }
        };
    }
}
