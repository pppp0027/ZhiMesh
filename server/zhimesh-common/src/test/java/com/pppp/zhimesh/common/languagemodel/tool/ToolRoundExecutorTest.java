package com.pppp.zhimesh.common.languagemodel.tool;

import com.pppp.zhimesh.common.vo.ToolCallTrace;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 未装配工具（提示词点名但本请求未装配）分支的契约单测：回喂明确的「不存在/不再
 * 调用」指令（逐字锁定 UNKNOWN_TOOL_NOTICE_TEMPLATE）、计入连续失败熔断的
 * toolFailureCounts、toolContext 为 null 时不 NPE；并验证预置失败数达默认阈值
 * （max-tool-failures-per-tool=3，resolveAgentSettings 无容器回退默认值）时既有
 * 熔断分支照常拦截。sseUuid 传 null（blocking 路径口径），SSE 全程短路。
 * <p>
 * Contract tests for the unassembled-tool branch (named in the prompt but not
 * wired for this request): the explicit "does not exist / do not call again"
 * instruction is fed back (locking UNKNOWN_TOOL_NOTICE_TEMPLATE verbatim), the
 * occurrence counts into the consecutive-failure breaker's toolFailureCounts,
 * and a null toolContext does not NPE; also verifies that failures pre-seeded
 * to the default threshold (max-tool-failures-per-tool=3, resolveAgentSettings
 * falls back to defaults with no container) still trip the existing breaker
 * branch. sseUuid is null (blocking-path convention) so SSE short-circuits
 * throughout.
 */
class ToolRoundExecutorTest {

    private final ToolRoundExecutor executor = new ToolRoundExecutor();

    @Test
    void unknownToolFeedsExplicitNoticeAndCountsTowardBreaker() {
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>()).build();

        ToolRoundExecutor.ToolRoundOutcome outcome = executor.executeToolRound(
                aiMessage(toolRequest("ghost_tool")), Map.of(), toolContext, null);

        // 回喂指令逐字等于模板渲染结果，且含关键词——模型看到的是明确指令而非中性报错
        // The fed-back instruction equals the rendered template verbatim and
        // carries the keyword — the model sees an explicit instruction, not a
        // neutral error
        assertThat(outcome.resultMessages()).hasSize(1);
        String fedBack = outcome.resultMessages().get(0).text();
        assertThat(fedBack).isEqualTo(ToolRoundExecutor.UNKNOWN_TOOL_NOTICE_TEMPLATE.formatted("ghost_tool"));
        assertThat(fedBack).contains("do not call it again");
        // 同一出现计入连续失败熔断计数（与真实执行失败共用同一张表）
        // The occurrence counts into the consecutive-failure breaker (the same
        // map real execution failures write to)
        assertThat(toolContext.getToolFailureCounts()).containsEntry("ghost_tool", 1);
        // 轨迹同样记录该指令（刷新后步骤条可见）
        // The trace records the instruction too (visible on the step bar after refresh)
        assertThat(toolContext.getToolTraces()).hasSize(1);
        ToolCallTrace trace = toolContext.getToolTraces().get(0);
        assertThat(trace.getToolName()).isEqualTo("ghost_tool");
        assertThat(trace.isSuccess()).isFalse();
        assertThat(trace.getResultSummary()).contains("does not exist");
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
}
