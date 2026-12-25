package com.pppp.zhimesh.common.platform.languagemodel.tool;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;

/**
 * Agentic 循环控制层的请求级状态（agent-loop-closure T4 接线持有）：请求装配处由
 * {@link LoopProfileResolver} 判档一次后创建，随请求贯穿整条工具循环（流式经
 * InnerStreamChatParam 携带、阻塞经 innerChatWithDepth 递归参数传递），承载两类
 * 信息：
 * <ol>
 *   <li>判档结果与用户原始问句快照——Tier1 判定 prompt（{@link VerifyGate}
 *       构造时要用户原话）与 nudge 守卫的口径依据；必须是原始问句而非检索/记忆
 *       增强后的拼接文本（与 data_query 快路径同一取值口径）；</li>
 *   <li>「每问至多一次」的两个封顶标记（ForcedToolFirst 动作 b 的 nudge、VerifyGate
 *       Tier1 的判定）与 Tier1 结论（AGENTIC_LOOP_STATS 观测行用）。标记可变——
 *       循环内的收敛点置位；档位与问句不可变。</li>
 * </ol>
 * 状态为 null = 本请求循环控制未生效（总闸关/非 agentic 装配/挂起恢复轮/无 MCP
 * 工具/data_query 快路径已命中），一切循环控制动作与观测行都不发生，路径与改造前
 * 逐字节一致。
 * <p>
 * The request-scoped state of the agentic loop-control layer (held by the
 * agent-loop-closure T4 wiring): created once at request assembly after
 * {@link LoopProfileResolver} resolves the profile, it rides the whole tool
 * loop (carried by InnerStreamChatParam on the streaming path and passed as
 * an innerChatWithDepth recursion parameter on the blocking path) and holds
 * two kinds of information:
 * <ol>
 *   <li>the resolved profile and a snapshot of the user's raw question — the
 *       basis for the Tier1 verdict prompt ({@link VerifyGate} needs the
 *       user's original words) and the nudge guard's convention; it must be
 *       the raw question, not the retrieval/memory-augmented composite text
 *       (the same value convention as the data_query fast path);</li>
 *   <li>the two at-most-once-per-question caps (the ForcedToolFirst action-b
 *       nudge and the VerifyGate Tier1 verdict) plus the Tier1 outcome (for
 *       the AGENTIC_LOOP_STATS observability line). The flags are mutable —
 *       set by the convergence points inside the loop; the profile and the
 *       question are immutable.</li>
 * </ol>
 * A null state means loop control is not engaged for this request (master
 * switch off / non-agentic assembly / a suspension-resumed round / no MCP
 * tools / the data_query fast path already hit): no loop-control action and
 * no observability line happen, and the path stays byte-for-byte as before
 * the change.
 */
@Getter
@RequiredArgsConstructor
public final class LoopControlState {

    /**
     * 判档结果（装配处一次判定，循环内不再重判）：TOOL_FIRST 携带动作 a 的策略行
     * 与动作 b 的 nudge 资格；DEEP 携带计划指令行资格；FAST 什么都不注入
     * <p>
     * The resolved profile (judged once at assembly, never re-judged inside
     * the loop): TOOL_FIRST carries the action-a policy line and the action-b
     * nudge eligibility; DEEP carries the plan-directive eligibility; FAST
     * injects nothing.
     */
    private final LoopProfileResolver.LoopProfile profile;

    /**
     * 用户原始问句快照（shortTermMemoryUserMessage 优先、缺省回退 userMessage，
     * 与 data_query 快路径同口径）：Tier1 判定 prompt 与守卫判定都用它
     * <p>
     * Snapshot of the user's raw question (shortTermMemoryUserMessage first,
     * falling back to userMessage — the same convention as the data_query
     * fast path): both the Tier1 verdict prompt and the guard checks use it.
     */
    private final String rawQuestion;

    /**
     * ForcedToolFirst 动作 b（nudge 打回）是否已用：每问封顶 1 次，置位后不再打回
     * （防打回循环：模型被 nudge 后仍不调工具则按终答接受）
     * <p>
     * Whether the ForcedToolFirst action-b nudge bounce-back has been used:
     * capped at once per question; once set, no further bounce (loop guard —
     * if the model still refuses tools after the nudge, its answer is
     * accepted as final).
     */
    @Setter
    private boolean nudgeUsed;

    /**
     * VerifyGate Tier1 判定是否已发起：每问封顶 1 次（判定通过或 fail-open 同样
     * 置位——一次问询至多花一次判定调用）
     * <p>
     * Whether the VerifyGate Tier1 verdict has been issued: capped at once
     * per question (a pass or a fail-open also sets it — at most one verdict
     * call per question).
     */
    @Setter
    private boolean tier1Used;

    /**
     * Tier1 结论（AGENTIC_LOOP_STATS 观测行用）：null = 未发起；"pass" = 判定通过
     * （含判定调用异常的 fail-open）；"reject" = 判定不通过、判词已回喂续环
     * <p>
     * The Tier1 outcome (for the AGENTIC_LOOP_STATS observability line):
     * null = never issued; "pass" = verdict passed (fail-open on a failed
     * verdict call included); "reject" = verdict failed and the reject
     * feedback has been fed back for one more round.
     */
    @Setter
    private String tier1Outcome;
}
