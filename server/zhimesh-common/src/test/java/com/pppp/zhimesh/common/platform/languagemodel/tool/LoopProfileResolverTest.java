package com.pppp.zhimesh.common.platform.languagemodel.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * LoopProfileResolver 档位判定矩阵（design：宁 FAST 不 DEEP、TOOL_FIRST 优先于
 * DEEP）：
 * <ul>
 *   <li>无 MCP 工具在场恒 FAST——个人数据问句、多步编排、两者同时命中、空白
 *       一律不升档（无工具可查时注入即噪声，逐字节现状）；</li>
 *   <li>TOOL_FIRST：个人数据守卫命中且开关开；开关关则不触发；</li>
 *   <li>DEEP：显式编排「先…（再/然后）…」命中；弱信号（无「先」的多分句、
 *       单独「再/然后」）不升档；</li>
 *   <li>优先级：TOOL_FIRST 与 DEEP 同句同时命中时 TOOL_FIRST 胜出（数据查询
 *       优先按工具优先处理），开关关时 DEEP 兜住。</li>
 * </ul>
 * <p>
 * The profile-resolution matrix of LoopProfileResolver (design: prefer FAST
 * over DEEP; TOOL_FIRST wins over DEEP):
 * <ul>
 *   <li>no MCP tools present means FAST unconditionally — personal-data
 *       questions, orchestrated multi-step texts, both hitting at once, and
 *       blank input never escalate (with nothing to query, injection is
 *       noise — byte-for-byte status quo);</li>
 *   <li>TOOL_FIRST: the personal-data guard hits with the switch on; switch
 *       off means no trigger;</li>
 *   <li>DEEP: the explicit "first… (then/after that)…" orchestration hits;
 *       weak signals (multi-clause without 先, a bare 再/然后) never
 *       escalate;</li>
 *   <li>priority: when TOOL_FIRST and DEEP hit the same sentence, TOOL_FIRST
 *       wins (data queries resolve tool-first); with the switch off, DEEP
 *       catches it.</li>
 * </ul>
 */
class LoopProfileResolverTest {

    private static final String PERSONAL_QUESTION = "我还有多少天年假";
    private static final String CASUAL_QUESTION = "今天天气怎么样？";

    @Test
    void noMcpToolsAlwaysFastEvenWhenEverySignalHits() {
        // 无工具恒 FAST：个人数据问句（开关开）、显式编排句、两者同句、寒暄、
        // 空白与 null 一律不升档——无工具可查时任何注入都是噪声
        // No tools means FAST unconditionally: a personal-data question
        // (switch on), an orchestrated sentence, both in one sentence, a
        // casual chat, blank and null never escalate — with nothing to query,
        // any injection is noise
        List<String> questions = List.of(
                PERSONAL_QUESTION,
                "先查最新工单状态，再汇总异常",
                "先查一下我的年假余额，再看看考勤",
                CASUAL_QUESTION,
                "  ",
                "");
        for (String question : questions) {
            assertThat(LoopProfileResolver.resolve(question, false, true))
                    .as("no-tools question should stay FAST: %s", question)
                    .isEqualTo(LoopProfileResolver.LoopProfile.FAST);
        }
        assertThat(LoopProfileResolver.resolve(null, false, true))
                .isEqualTo(LoopProfileResolver.LoopProfile.FAST);
        assertThat(LoopProfileResolver.resolve(null, false, false))
                .isEqualTo(LoopProfileResolver.LoopProfile.FAST);
    }

    @Test
    void personalDataWithSwitchOnResolvesToolFirst() {
        // TOOL_FIRST 触发矩阵：个人数据守卫命中（第一人称 × 词表）且开关开
        // TOOL_FIRST trigger matrix: the personal-data guard hits (first
        // person × vocabulary) with the switch on
        for (String question : List.of(
                PERSONAL_QUESTION,
                "帮我查一下报销进度",
                "我的工单处理到哪一步了",
                "我的职级是多少")) {
            assertThat(LoopProfileResolver.resolve(question, true, true))
                    .as("question should resolve TOOL_FIRST: %s", question)
                    .isEqualTo(LoopProfileResolver.LoopProfile.TOOL_FIRST);
        }
    }

    @Test
    void switchOffFallsBackToFast() {
        // 开关关：个人数据问句不升 TOOL_FIRST；无多步信号时回落 FAST（而非 DEEP）
        // Switch off: a personal-data question never escalates to
        // TOOL_FIRST; absent a multi-step signal it falls back to FAST (not
        // DEEP)
        assertThat(LoopProfileResolver.resolve(PERSONAL_QUESTION, true, false))
                .isEqualTo(LoopProfileResolver.LoopProfile.FAST);
    }

    @Test
    void explicitOrchestrationResolvesDeep() {
        // DEEP 信号矩阵：显式编排「先…再…」与「先…然后…」均升档（无第一人称，
        // 不与 TOOL_FIRST 竞争）
        // DEEP signal matrix: both the "first… then…" and "first… after
        // that…" orchestrations escalate (no first person, so no competition
        // with TOOL_FIRST)
        for (String question : List.of(
                "先查最新工单状态，再汇总异常", // 先 + 再
                "先列出余额变动，然后逐条解释", // 先 + 然后
                "先查天气再订会议室")) { // 先 + 再（非个人数据主题）
            assertThat(LoopProfileResolver.resolve(question, true, false))
                    .as("question should resolve DEEP: %s", question)
                    .isEqualTo(LoopProfileResolver.LoopProfile.DEEP);
        }
    }

    @Test
    void weakMultiStepSignalsStayFast() {
        // 宁 FAST 不 DEEP：无「先」的多分句、单独「再」、单独「然后」、寒暄
        // 一律不升档（漏判由既有循环兜住，误判每问都付深循环延迟）
        // Prefer FAST over DEEP: multi-clause without 先, a bare 再, a bare
        // 然后, and casual chat never escalate (a miss is backstopped by the
        // existing loop; a false hit pays the deep-loop delay on every
        // question)
        for (String question : List.of(
                "查一下余额，顺便看看考勤",
                "再帮我看看工单",
                "然后告诉我结果",
                CASUAL_QUESTION)) {
            assertThat(LoopProfileResolver.resolve(question, true, false))
                    .as("weak-signal question should stay FAST: %s", question)
                    .isEqualTo(LoopProfileResolver.LoopProfile.FAST);
        }
    }

    @Test
    void toolFirstWinsOverDeepWhenBothHit() {
        // 优先级：同句同时命中（第一人称+年假余额 ∧ 先…再…）→ TOOL_FIRST 胜出
        //（数据查询优先按工具优先处理）；开关关时 DEEP 兜住同一句
        // Priority: both signals in one sentence (first person + annual
        // leave balance AND first…then…) → TOOL_FIRST wins (data queries
        // resolve tool-first); with the switch off, DEEP catches the same
        // sentence
        String bothSignals = "先查一下我的年假余额，再看看考勤";
        assertThat(LoopProfileResolver.resolve(bothSignals, true, true))
                .isEqualTo(LoopProfileResolver.LoopProfile.TOOL_FIRST);
        assertThat(LoopProfileResolver.resolve(bothSignals, true, false))
                .isEqualTo(LoopProfileResolver.LoopProfile.DEEP);
    }

    @Test
    void blankOrNullQuestionWithToolsStaysFast() {
        // 空白/ null 问句（工具有场、开关开）：各守卫均不命中，落 FAST
        // Blank / null question (tools present, switch on): no guard hits
        // and it lands on FAST
        assertThat(LoopProfileResolver.resolve("  ", true, true))
                .isEqualTo(LoopProfileResolver.LoopProfile.FAST);
        assertThat(LoopProfileResolver.resolve(null, true, true))
                .isEqualTo(LoopProfileResolver.LoopProfile.FAST);
    }

    @Test
    void deepPlanDirectiveLineIsLockedVerbatim() {
        // T4 新契约文本逐字锁定（agent-loop-closure）：DEEP 档在请求副本 system
        // message 末尾追加的正是这一行；语义 = 「先内部拟定至多 3 步计划再按计划执行，
        // 计划只用于组织步骤、不出现在回答正文」。改文本必须先改这里
        // The T4 new contract text locked verbatim (agent-loop-closure): the
        // line appended to the request copy's system message tail on DEEP is
        // exactly this one; semantics = "draft an at-most-3-step plan
        // internally first, then execute by it; the plan only organizes your
        // steps and must not appear in the answer body". Changing the text
        // requires changing this test first.
        assertThat(LoopProfileResolver.DEEP_PLAN_DIRECTIVE_LINE)
                .isEqualTo("执行前先在内部拟定至多3步的计划，再按计划逐步执行；"
                        + "该计划仅用于组织你的步骤，不要在回答正文中输出。");
    }
}
