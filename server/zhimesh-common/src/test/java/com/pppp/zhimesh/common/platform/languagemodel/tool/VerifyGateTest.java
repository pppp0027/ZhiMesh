package com.pppp.zhimesh.common.platform.languagemodel.tool;

import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * VerifyGate 两级验证续环纯函数层的契约单测（矩阵）：Tier0 自检指令与 Tier1 回喂
 * 判词的逐字锁定；可疑信号矩阵（success=false 触发 / 截断标记行不触发 / 空或极短
 * 结果触发（含 4/5 字符阈值边界）/ 缺口措辞×有轨迹触发 / 缺口措辞×零轨迹不触发 /
 * 全 null 安全）；判定结论解析（是/否/含糊/空）；判定 prompt 的要素断言（问题、
 * 工具名、摘要、终答、固定问句、超长截断、零轨迹占位）。截断标记行按
 * AbstractLLMService 落库时的真实形状构造（success=false + 长摘要），以证明
 * isSuspicious 的排除规则挡住的是那一行而非漏放真实失败。
 * <p>
 * Contract tests (matrix) of the VerifyGate pure-function layer: verbatim
 * locks of the Tier0 self-check instruction and the Tier1 reject feedback;
 * the suspicion matrix (success=false triggers / the truncation-marker row
 * does not / blank or extremely short results trigger, including the 4/5-char
 * threshold boundary / gap phrasing with traces triggers / gap phrasing with
 * zero traces does not / all-null safety); verdict parsing (yes / no /
 * ambiguous / blank); and element assertions on the verdict prompt (question,
 * tool name, summary, final answer, the fixed closing question, overlength
 * truncation, zero-trace placeholder). Marker rows are built in the exact
 * shape AbstractLLMService persists (success=false + a long summary) so the
 * proof is that isSuspicious's exclusion blocks that very row while real
 * failures still get through.
 */
class VerifyGateTest {

    /**
     * 与类内 GAP_PHRASES 同口径的五条缺口措辞（测试侧自带一份，锁定行为而非引用）
     * <p>
     * The five gap phrases mirroring the in-class GAP_PHRASES (the test keeps
     * its own copy, locking behavior rather than referencing the private
     * list).
     */
    private static final List<String> GAP_PHRASES = List.of(
            "无法确认", "为准", "建议咨询", "暂时无法", "没有查询到");

    private static final String HEALTHY_SUMMARY = "张三当前剩余年假5天，其中法定年假3天、公司福利年假2天";
    private static final String HEALTHY_ANSWER = "您当前还剩5天年假，其中法定年假3天、公司福利年假2天。";

    /**
     * 工具上限截断标记行：按 AbstractLLMService 落库时的真实形状构造
     * （toolName=loop_limit_reached，success=false，长告知性摘要）
     * <p>
     * The tool-limit truncation marker row, built in the exact shape
     * AbstractLLMService persists (toolName=loop_limit_reached,
     * success=false, a long informative summary).
     */
    private static ToolCallTrace markerTrace() {
        return ToolCallTrace.builder()
                .seq(0)
                .toolName("loop_limit_reached")
                .resultSummary("已达到工具调用上限，基于已获取的信息直接作答")
                .durationMs(0L)
                .success(false)
                .build();
    }

    private static ToolCallTrace trace(String toolName, String resultSummary, boolean success) {
        return ToolCallTrace.builder()
                .seq(0)
                .toolName(toolName)
                .resultSummary(resultSummary)
                .durationMs(10L)
                .success(success)
                .build();
    }

    @Test
    void tier0SelfCheckInstructionIsVerbatimContract() {
        // 逐字契约：一字不差锁定（含句末「不要编造」），改文本必须同步改这里
        // Verbatim contract: locked character for character (including the
        // closing 不要编造); changing the text must update this lock too
        assertThat(VerifyGate.TIER0_SELF_CHECK_INSTRUCTION).isEqualTo(
                "回答前自检：以上工具结果是否足以回答用户问题？不足且仍有可用工具则继续调用；"
                        + "不足且无工具可用则明确说明缺口，不要编造");
        // 语义锚点：自检 / 足以回答 / 继续调用 / 说明缺口 / 不要编造五个要件齐全
        // Semantic anchors: all five elements present — self-check, sufficiency,
        // keep calling, state the gap, never fabricate
        assertThat(VerifyGate.TIER0_SELF_CHECK_INSTRUCTION)
                .contains("回答前自检", "足以回答用户问题", "继续调用", "明确说明缺口", "不要编造");
    }

    @Test
    void verdictRejectFeedbackIsVerbatimContract() {
        // 逐字契约：回喂判词一字不差锁定
        // Verbatim contract: the reject feedback locked character for character
        assertThat(VerifyGate.VERDICT_REJECT_FEEDBACK).isEqualTo(
                "你的回答未被工具查询结果支撑；请基于上方工具结果重新回答，若信息不足请说明缺口");
        assertThat(VerifyGate.VERDICT_REJECT_FEEDBACK)
                .contains("未被工具查询结果支撑", "重新回答", "说明缺口");
    }

    @Test
    void toolLimitMarkerMirrorsAbstractLlmServiceConstant() {
        // 镜像锁定：上游 AbstractLLMService.TOOL_LIMIT_MARKER_NAME（包私有）若改名/
        // 改值，本字面量与 VerifyGate 的镜像常量必须同步更新
        // Mirror lock: if the upstream AbstractLLMService.TOOL_LIMIT_MARKER_NAME
        // (package-private) is renamed/revalued, this literal and VerifyGate's
        // mirrored constant must be updated in sync
        assertThat(VerifyGate.TOOL_LIMIT_MARKER_NAME).isEqualTo("loop_limit_reached");
    }

    @Test
    void failedTraceIsSuspicious() {
        // 任一真实工具失败行即触发（哪怕终答看起来正常、摘要不短）
        // Any genuine tool-failure row triggers (even with a normal-looking
        // answer and a non-short summary)
        List<ToolCallTrace> traces = List.of(
                trace("get_leave_balance", HEALTHY_SUMMARY, true),
                trace("search_knowledge", "工具执行超时，请稍后重试", false));
        assertThat(VerifyGate.isSuspicious(traces, HEALTHY_ANSWER)).isTrue();
    }

    @Test
    void toolLimitMarkerRowAloneIsNotSuspicious() {
        // 截断标记行不触发：success=false 只是告知性标注，唯一一行是标记时整单放行
        // （摘要刻意用落库原句，证明排除的是这一行本身）
        // The truncation-marker row does not trigger: its success=false is an
        // informative annotation only; with the marker as the sole row the
        // verdict passes (the summary is the exact persisted sentence,
        // proving it is this very row that gets excluded)
        assertThat(VerifyGate.isSuspicious(List.of(markerTrace()), HEALTHY_ANSWER)).isFalse();
    }

    @Test
    void markerRowDoesNotMaskGenuineFailure() {
        // 标记行不遮蔽真实失败：标记 + 失败行并存仍触发（排除规则只放行标记本身）
        // The marker does not mask genuine failures: marker plus a real failed
        // row still triggers (the exclusion admits the marker row only)
        List<ToolCallTrace> traces = List.of(
                markerTrace(),
                trace("get_leave_balance", "connect timed out", false));
        assertThat(VerifyGate.isSuspicious(traces, HEALTHY_ANSWER)).isTrue();
    }

    @Test
    void markerRowShortSummaryStillExcluded() {
        // 额外证据：即使标记行摘要被改成极短文本，排除仍生效（排除键是 toolName，
        // 不是摘要长度）——防止「排除规则只是碰巧因长摘要而未触短摘要信号」的误证
        // Extra evidence: even with the marker's summary shrunk to near-empty
        // the exclusion holds (the exclusion key is the toolName, not the
        // summary length) — ruling out the false proof that the marker row
        // merely dodged the short-summary signal by its long summary
        ToolCallTrace shortMarker = ToolCallTrace.builder()
                .seq(0)
                .toolName("loop_limit_reached")
                .resultSummary("无")
                .durationMs(0L)
                .success(false)
                .build();
        assertThat(VerifyGate.isSuspicious(List.of(shortMarker), HEALTHY_ANSWER)).isFalse();
    }

    @Test
    void blankOrTooShortSummaryIsSuspicious() {
        // 成功但零信息的摘要触发：null / 空串 / 纯空白 / 「无」/「暂无数据」（4字符）
        // A successful yet zero-information summary triggers: null / empty /
        // whitespace-only / 无 / 暂无数据 (4 chars)
        assertThat(VerifyGate.isSuspicious(
                List.of(trace("get_leave_balance", null, true)), HEALTHY_ANSWER)).isTrue();
        assertThat(VerifyGate.isSuspicious(
                List.of(trace("get_leave_balance", "", true)), HEALTHY_ANSWER)).isTrue();
        assertThat(VerifyGate.isSuspicious(
                List.of(trace("get_leave_balance", "   ", true)), HEALTHY_ANSWER)).isTrue();
        assertThat(VerifyGate.isSuspicious(
                List.of(trace("get_leave_balance", "无", true)), HEALTHY_ANSWER)).isTrue();
        // 4 字符边界：在阈值内（≤4），可疑
        // The 4-char boundary: within the cap (≤4), suspicious
        assertThat(VerifyGate.isSuspicious(
                List.of(trace("get_leave_balance", "暂无数据", true)), HEALTHY_ANSWER)).isTrue();
        // 5 字符边界：越过阈值，不因摘要长度触发
        // The 5-char boundary: beyond the cap, no length-based trigger
        assertThat(VerifyGate.isSuspicious(
                List.of(trace("get_leave_balance", "共5条记录", true)), HEALTHY_ANSWER)).isFalse();
    }

    @Test
    void gapPhraseWithTracesIsSuspicious() {
        // 五条缺口措辞 × 有轨迹：全部触发（工具全成功、摘要健康也不豁免——缺口措辞
        // 本身就是独立可疑信号）
        // All five gap phrases × traces present: every one triggers (even with
        // all tools successful and healthy summaries — gap phrasing is a
        // standalone suspicious signal)
        List<ToolCallTrace> traces = List.of(trace("get_leave_balance", HEALTHY_SUMMARY, true));
        for (String phrase : GAP_PHRASES) {
            String hedgingAnswer = "抱歉，" + phrase + "，" + HEALTHY_ANSWER;
            assertThat(VerifyGate.isSuspicious(traces, hedgingAnswer))
                    .as("gap phrase '%s' with traces should be suspicious", phrase)
                    .isTrue();
        }
    }

    @Test
    void gapPhraseWithZeroTracesIsNotSuspicious() {
        // 缺口措辞 × 零轨迹（null 与空表）：不触发——零工具轮没有「工具支撑」可言
        // Gap phrasing × zero traces (null and empty list): no trigger — a
        // zero-tool round has no notion of "tool support" to check
        String hedgingAnswer = "抱歉，无法确认您的年假余额，建议咨询HR。";
        assertThat(VerifyGate.isSuspicious(null, hedgingAnswer)).isFalse();
        assertThat(VerifyGate.isSuspicious(List.of(), hedgingAnswer)).isFalse();
    }

    @Test
    void nullInputsAreSafe() {
        // 全 null 安全：null 轨迹 + null 终答 → false；健康轨迹 + null 终答 → false
        // All-null safety: null traces + null answer → false; healthy traces +
        // null answer → false
        assertThat(VerifyGate.isSuspicious(null, null)).isFalse();
        assertThat(VerifyGate.isSuspicious(List.of(), null)).isFalse();
        assertThat(VerifyGate.isSuspicious(
                List.of(trace("get_leave_balance", HEALTHY_SUMMARY, true)), null)).isFalse();
        // 防御性：列表中的 null 行被跳过，不影响其余健康行
        // Defensive: a null row inside the list is skipped and does not affect
        // the remaining healthy rows
        assertThat(VerifyGate.isSuspicious(
                Arrays.asList(null, trace("get_leave_balance", HEALTHY_SUMMARY, true)),
                HEALTHY_ANSWER)).isFalse();
        // 健康轨迹 + 正常终答：三种信号都不命中 → false（基准反例）
        // Healthy traces + a normal answer: none of the three signals fires →
        // false (the baseline counter-example)
        assertThat(VerifyGate.isSuspicious(
                List.of(trace("get_leave_balance", HEALTHY_SUMMARY, true)), HEALTHY_ANSWER)).isFalse();
    }

    @Test
    void parseVerdictAcceptsPositiveOutputs() {
        // 肯定输出 → true（有支撑）：纯「是」、带句号的「是。」、含说理的长句、
        // 英文 yes（大小写）
        // Positive outputs → true (supported): a bare 是, 是。 with a period, a
        // reasoned long sentence, English yes (any case)
        assertThat(VerifyGate.parseVerdict("是")).isTrue();
        assertThat(VerifyGate.parseVerdict("是。")).isTrue();
        assertThat(VerifyGate.parseVerdict("是的，回答中的天数来自工具查询结果")).isTrue();
        assertThat(VerifyGate.parseVerdict("yes")).isTrue();
        assertThat(VerifyGate.parseVerdict("Yes.")).isTrue();
    }

    @Test
    void parseVerdictRejectsNegativeOutputs() {
        // 否定输出 → false（无支撑）：纯「否」、「不是」、英文 no（大小写）
        // Negative outputs → false (unsupported): a bare 否, 不是, English no
        // (any case)
        assertThat(VerifyGate.parseVerdict("否")).isFalse();
        assertThat(VerifyGate.parseVerdict("否。")).isFalse();
        assertThat(VerifyGate.parseVerdict("不是")).isFalse();
        assertThat(VerifyGate.parseVerdict("no")).isFalse();
        assertThat(VerifyGate.parseVerdict("No.")).isFalse();
    }

    @Test
    void parseVerdictFailsOpenOnAmbiguousOrBlank() {
        // 含糊 / 空 → true（fail-open）：判定模型说话不清时宁可放行，不阻塞回答链路
        // Ambiguous / blank → true (fail-open): with a fuzzy judge the verdict
        // prefers passing over stalling the answer path
        assertThat(VerifyGate.parseVerdict("无法判断")).isTrue();
        assertThat(VerifyGate.parseVerdict("maybe")).isTrue();
        assertThat(VerifyGate.parseVerdict("")).isTrue();
        assertThat(VerifyGate.parseVerdict("   ")).isTrue();
        assertThat(VerifyGate.parseVerdict(null)).isTrue();
        // 否定优先：同时含肯定与否定的输出按否定处理（如复述问句的「是否」）
        // Negative-first: an output holding both markers counts as negative
        // (e.g. echoing the 是否 of the question)
        assertThat(VerifyGate.parseVerdict("是否")).isFalse();
    }

    @Test
    void buildVerdictPromptContainsAllElements() {
        List<ToolCallTrace> traces = List.of(
                trace("get_leave_balance", HEALTHY_SUMMARY, true),
                markerTrace());

        String prompt = VerifyGate.buildVerdictPrompt("我还有多少天年假", traces, HEALTHY_ANSWER);

        // 要素齐全：用户问题、工具名、结果摘要、终答、固定问句（与 parseVerdict 的
        // 「是/否」输出口径配对）；标记行按原样列出（给判定者解释终答为何保守）
        // All elements present: the user question, the tool name, the result
        // summary, the final answer, and the fixed closing question (paired
        // with the 是/否 output convention parseVerdict expects); the marker
        // row is listed as-is (telling the judge why the answer may hedge)
        assertThat(prompt).contains("我还有多少天年假");
        assertThat(prompt).contains("get_leave_balance");
        assertThat(prompt).contains(HEALTHY_SUMMARY);
        assertThat(prompt).contains(HEALTHY_ANSWER);
        assertThat(prompt).contains("loop_limit_reached");
        assertThat(prompt).endsWith("上述回答是否有工具查询结果支撑？只答 是/否");
    }

    @Test
    void buildVerdictPromptTruncatesLongSummary() {
        // 超长摘要截断到 200 字符 + 省略号：头部保留、尾部不出现，prompt 保持紧凑
        // An overlong summary is truncated to 200 chars + ellipsis: the head
        // survives, the tail does not, keeping the prompt compact
        String head = "x".repeat(200);
        String longSummary = head + "TAIL_SHOULD_BE_CUT";

        String prompt = VerifyGate.buildVerdictPrompt(
                "问题", List.of(trace("get_leave_balance", longSummary, true)), "回答");

        assertThat(prompt).contains(head + "…");
        assertThat(prompt).doesNotContain("TAIL_SHOULD_BE_CUT");
    }

    @Test
    void buildVerdictPromptIsNullSafe() {
        // 全 null 安全：不抛异常，零轨迹以占位符呈现，固定问句仍在末尾
        // All-null safety: no exception, zero traces render as the
        // placeholder, and the fixed closing question still ends the prompt
        String prompt = VerifyGate.buildVerdictPrompt(null, null, null);
        assertThat(prompt).contains("（无工具调用）");
        assertThat(prompt).endsWith("上述回答是否有工具查询结果支撑？只答 是/否");

        String emptyTracesPrompt = VerifyGate.buildVerdictPrompt("问题", List.of(), "回答");
        assertThat(emptyTracesPrompt).contains("（无工具调用）");
    }
}
