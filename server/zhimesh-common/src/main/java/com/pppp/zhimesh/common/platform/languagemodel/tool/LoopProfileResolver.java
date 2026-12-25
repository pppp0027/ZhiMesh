package com.pppp.zhimesh.common.platform.languagemodel.tool;

import org.apache.commons.lang3.StringUtils;

/**
 * LoopProfile（轻量计划 + 档案分级）的档位判定纯函数（无 Spring 依赖）：
 * 问题文本 ×（MCP 工具在场， forced-tool-first 开关）→ {@link LoopProfile}
 * 三档。判定序（前者恒优先）：
 * <ol>
 *   <li>无 MCP 工具在场 → FAST（恒）：无工具可查时任何注入都是噪声，逐字节
 *       现状；</li>
 *   <li>{@link ForcedToolFirstPolicy#matchesPersonalDataQuery} 命中且开关开 →
 *       TOOL_FIRST（数据查询优先按工具优先处理：先查再说本身已是最可靠的下一
 *       步，计划指令帮不上忙）；</li>
 *   <li>显式多步编排信号 → DEEP；</li>
 *   <li>否则 FAST。</li>
 * </ol>
 * 宁 FAST 不 DEEP 的保守取向：DEEP 档注入计划指令并放宽轮次，命中即付出
 * 8~15s 量级的深循环延迟；误伤一条普通追问的代价（每条多步形态问题都被强制
 * 付深循环延迟）远高于漏判（漏判时模型仍可在既有循环里多轮迭代，只是缺一份
 * 内部计划）。故多步启发式从简：仅显式编排「先…（再/然后）…」结构（含「先」
 * 且含「再」或「然后」）才升 DEEP，多分句、多动词等弱信号一律不升档——简单
 * 问答路径逐字节零影响（FAST 档即现状）。开关与工具在场均以参数传入，本类
 * 不读配置，便于矩阵测试。
 * <p>
 * The profile-resolution pure function of LoopProfile (lightweight planning +
 * profile tiering; no Spring dependency): question text × (MCP tools present,
 * forced-tool-first switch) → one of the three {@link LoopProfile} tiers.
 * Resolution order (earlier always wins):
 * <ol>
 *   <li>no MCP tools present → FAST (unconditionally): with nothing to query,
 *       any injection is noise — byte-for-byte status quo;</li>
 *   <li>{@link ForcedToolFirstPolicy#matchesPersonalDataQuery} hits with the
 *       switch on → TOOL_FIRST (data queries resolve tool-first: "look it up
 *       first" is already the most reliable next step, and a planning
 *       directive adds nothing);</li>
 *   <li>an explicit multi-step orchestration signal → DEEP;</li>
 *   <li>otherwise FAST.</li>
 * </ol>
 * The "prefer FAST over DEEP" conservative stance: the DEEP tier injects a
 * planning directive and loosens rounds, paying an 8~15s-scale deep-loop delay
 * on every hit; the cost of catching an ordinary follow-up by mistake (every
 * multi-step-shaped question forced into the deep-loop delay) far exceeds
 * the cost of a miss (on a miss the model still iterates within the existing
 * loop, just without an internal plan). Hence the deliberately minimal
 * multi-step heuristic: only the explicit "first… (then/after that)…"
 * orchestration shape (contains 先 AND contains 再 or 然后) escalates to
 * DEEP; weak signals like multiple clauses or multiple verbs never escalate
 * — the simple Q&A path stays byte-for-byte untouched (the FAST tier IS the
 * status quo). Both the switch and tool presence arrive as parameters; this
 * class reads no configuration, keeping it matrix-testable.
 */
public final class LoopProfileResolver {

    /**
     * DEEP 档装配时追加到 system message 末尾的计划指令行（恰一行，受
     * plan-directive-enabled 开关控制，关 = 不注入、其余行为不变）：要求先在内部
     * 拟定至多 3 步的执行计划再逐步执行，计划仅用于组织步骤、不作为回答正文输出
     * （用户看到的是直接作答，不是计划清单）。逐字契约：文本变更需同步更新锁定它的
     * LoopProfileResolverTest 与 AbstractLLMServiceLoopControlTest
     * <p>
     * The plan-directive line appended to the end of the system message at
     * assembly on the DEEP profile (exactly one line, governed by the
     * plan-directive-enabled switch — off skips the injection and changes
     * nothing else): the model must draft an internal execution plan of at
     * most 3 steps before executing step by step, and the plan is for
     * organizing its own steps only, never emitted as body text (the user
     * sees a direct answer, not a plan list). Verbatim contract: changing
     * the text requires updating LoopProfileResolverTest and
     * AbstractLLMServiceLoopControlTest, which lock it.
     */
    public static final String DEEP_PLAN_DIRECTIVE_LINE =
            "执行前先在内部拟定至多3步的计划，再按计划逐步执行；该计划仅用于组织你的步骤，不要在回答正文中输出。";

    /**
     * 循环档案三档（design：LoopProfile 分级）
     * <p>
     * The three loop-profile tiers (design: the LoopProfile tiering).
     */
    public enum LoopProfile {

        /**
         * 现状路径：不注入任何循环控制指令，逐字节零影响（简单问答/无工具场景）
         * <p>
         * The status-quo path: no loop-control instruction injected,
         * byte-for-byte zero impact (simple Q&A / no-tool scenes).
         */
        FAST,

        /**
         * 工具优先档：ForcedToolFirst 命中——动作 a（system 策略行）+ 动作 b
         * （tool_calls=0 收敛时 nudge 打回至多 1 次）+ Tier0 自检指令
         * <p>
         * The tool-first tier: ForcedToolFirst hit — action a (the system
         * policy line) + action b (a nudge bounce-back at most once when the
         * loop converges with tool_calls=0) + the Tier0 self-check
         * instruction.
         */
        TOOL_FIRST,

        /**
         * 深循环档：多步信号命中——注入计划指令（先内部列 ≤3 步计划再执行，
         * 计划不作为正文输出）+ Tier0 自检指令；轮次上限沿用
         * max-tool-iterations 现值
         * <p>
         * The deep-loop tier: multi-step signal hit — a planning directive
         * injected (list an internal plan of at most 3 steps before
         * executing; the plan is never emitted as body text) + the Tier0
         * self-check instruction; the round cap keeps the existing
         * max-tool-iterations value.
         */
        DEEP
    }

    private LoopProfileResolver() {
    }

    /**
     * 档位判定（纯函数）：判定序见类注释——无工具恒 FAST；TOOL_FIRST（数据
     * 查询优先于计划）先于 DEEP；多步信号从简（含「先」且含「再」或「然后」）；
     * 其余 FAST。questionText 为空白时各守卫均不命中，落 FAST
     * <p>
     * Profile resolution (a pure function): the order is on the class doc —
     * no tools means FAST unconditionally; TOOL_FIRST (data queries before
     * plans) wins over DEEP; the multi-step heuristic stays minimal
     * (contains 先 AND contains 再 or 然后); everything else is FAST. A blank
     * questionText hits no guard and lands on FAST.
     */
    public static LoopProfile resolve(String questionText, boolean mcpToolsPresent, boolean forcedToolFirstSwitchOn) {
        if (!mcpToolsPresent) {
            return LoopProfile.FAST;
        }
        if (forcedToolFirstSwitchOn && ForcedToolFirstPolicy.matchesPersonalDataQuery(questionText)) {
            return LoopProfile.TOOL_FIRST;
        }
        if (hasExplicitOrchestration(questionText)) {
            return LoopProfile.DEEP;
        }
        return LoopProfile.FAST;
    }

    /**
     * 显式多步编排信号（启发式从简，宁 FAST 不 DEEP）：含「先」且（含「再」或
     * 含「然后」）即算——「先查工单再汇总」「先列出余额，然后逐条解释」；单独
     * 的「再/然后」或多分句等弱信号不算
     * <p>
     * The explicit multi-step orchestration signal (a deliberately minimal
     * heuristic, prefer FAST over DEEP): contains 先 AND (contains 再 or
     * contains 然后) — "first check the tickets then summarize", "first list
     * the balance, then explain one by one"; a bare 再/然后 or mere multiple
     * clauses does not count.
     */
    private static boolean hasExplicitOrchestration(String questionText) {
        if (StringUtils.isBlank(questionText)) {
            return false;
        }
        String text = questionText.trim();
        return text.contains("先") && (text.contains("再") || text.contains("然后"));
    }
}
