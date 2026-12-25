package com.pppp.zhimesh.common.platform.languagemodel.tool;

import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

/**
 * VerifyGate 两级验证续环的纯函数层（无 Spring、无状态、不发任何请求）：工具循环
 * 「验证」环节的全部判定逻辑与文本资产集中于此——
 * <ul>
 *   <li>Tier0（零成本，随总闸恒启用于 agentic 工具轮）：
 *       {@link #TIER0_SELF_CHECK_INSTRUCTION} 由 {@code ToolRoundExecutor} 追加在
 *       每轮工具结果回喂消息的末尾，让模型收尾前自检结果是否足以作答；</li>
 *   <li>Tier1（可疑信号才触发，每问至多 1 次）：调用侧先用
 *       {@link #isSuspicious} 判可疑，命中才以 {@link #buildVerdictPrompt} 构造
 *       判定 prompt 发起一次独立小判定调用，用 {@link #parseVerdict} 解析结论，
 *       无支撑则把 {@link #VERDICT_REJECT_FEEDBACK} 作为 UserMessage 回喂续环
 *       一轮（计入 depth，受 max-tool-iterations 约束）。</li>
 * </ul>
 * <p>
 * 异常防线（fail-open 契约）：Tier1 判定「调用」本身（发起 LLM 请求）不在本类——
 * 本类只提供纯函数与文本；调用侧必须 try-catch 该调用的全部异常（超时、网络、
 * 反序列化、模型返回垃圾）并一律按「通过」处理。取向：验证器失守只损失一次纠错
 * 机会，误拒则让用户白等一轮 LLM；{@link #parseVerdict} 解析不出时返回 true 是
 * 同一取向。任何情况下验证层不得成为回答链路的新故障点。
 * <p>
 * The pure-function layer of the two-tier VerifyGate closure (no Spring, no
 * state, no requests issued): all decision logic and text assets of the
 * "verify" step of the tool loop live here —
 * <ul>
 *   <li>Tier0 (zero cost, always on for agentic tool rounds under the master
 *       switch): {@link #TIER0_SELF_CHECK_INSTRUCTION} is appended by
 *       {@code ToolRoundExecutor} to the tail of every tool-result feedback
 *       message so the model self-checks sufficiency before answering;</li>
 *   <li>Tier1 (suspicion-triggered, at most once per question): the caller
 *       first tests {@link #isSuspicious}, and only on a hit builds the verdict
 *       prompt via {@link #buildVerdictPrompt}, fires one small standalone
 *       judging call, parses it with {@link #parseVerdict}, and on
 *       "unsupported" feeds {@link #VERDICT_REJECT_FEEDBACK} back as a
 *       UserMessage for one more loop round (counted into depth, bounded by
 *       max-tool-iterations).</li>
 * </ul>
 * <p>
 * Exception defense (fail-open contract): the Tier1 verdict call itself
 * (issuing the LLM request) is NOT in this class — this class offers pure
 * functions and text only; the caller must try-catch every exception of that
 * call (timeout, network, deserialization, garbage model output) and treat it
 * as "pass". Rationale: a missed catch only loses one correction chance, while
 * a false rejection makes the user wait a whole extra LLM round;
 * {@link #parseVerdict} returning true on unparseable output is the same bias.
 * The verification layer must never become a new failure point of the answer
 * path.
 */
public final class VerifyGate {

    /**
     * Tier0 自检指令：追加在每轮最后一条工具结果消息末尾（ToolRoundExecutor 回喂
     * 组装处），零成本引导模型在收尾前检查工具结果是否足以作答。逐字契约：文本
     * 变更需同步更新锁定它的 VerifyGateTest；语义=「足以则答；不足且仍有工具则
     * 继续调；不足且无工具则说明缺口，不要编造」
     * <p>
     * The Tier0 self-check instruction: appended to the tail of the last
     * tool-result message of each round (at the ToolRoundExecutor feedback
     * assembly point), zero-cost guidance for the model to check sufficiency
     * before wrapping up. Verbatim contract: changing the text requires
     * updating VerifyGateTest, which locks it; semantics = "if sufficient,
     * answer; if not and tools remain, keep calling; if not and no tools
     * remain, state the gap — never fabricate".
     */
    public static final String TIER0_SELF_CHECK_INSTRUCTION =
            "回答前自检：以上工具结果是否足以回答用户问题？不足且仍有可用工具则继续调用；"
                    + "不足且无工具可用则明确说明缺口，不要编造";

    /**
     * Tier1 验证不通过时的回喂判词：作为 UserMessage 注入续轮（无支撑 → 打回一次，
     * 让模型基于已有工具结果重答或明确说明缺口）。逐字契约：文本变更需同步更新
     * 锁定它的 VerifyGateTest
     * <p>
     * The reject verdict fed back when Tier1 fails: injected as a UserMessage
     * for one more round (unsupported → bounced once, so the model re-answers
     * from the tool results above or states the gap explicitly). Verbatim
     * contract: changing the text requires updating VerifyGateTest, which
     * locks it.
     */
    public static final String VERDICT_REJECT_FEEDBACK =
            "你的回答未被工具查询结果支撑；请基于上方工具结果重新回答，若信息不足请说明缺口";

    /**
     * 工具上限截断标记行的 toolName 镜像：与
     * {@code AbstractLLMService.TOOL_LIMIT_MARKER_NAME}（"loop_limit_reached"）逐字
     * 同步——该常量是 languagemodel 包的包私有，本类在 tool 子包无法引用，只能按值
     * 镜像；VerifyGateTest 锁定字面量，上游改名/改值时必须同步改这里（该行是告知性
     * 标记：success=false 但不是真实工具失败，见 {@link #isSuspicious} 的排除规则）
     * <p>
     * Value mirror of the tool-limit truncation marker row's toolName: kept
     * verbatim in sync with {@code AbstractLLMService.TOOL_LIMIT_MARKER_NAME}
     * ("loop_limit_reached") — that constant is package-private to the
     * languagemodel package and unreachable from this tool subpackage, so only
     * its value can be mirrored; VerifyGateTest locks the literal, and any
     * upstream rename/revalue must be mirrored here (the row is an informative
     * marker: success=false yet not a real tool failure — see the exclusion
     * rule in {@link #isSuspicious}).
     */
    static final String TOOL_LIMIT_MARKER_NAME = "loop_limit_reached";

    /**
     * resultSummary 视为「空/极短」的字符上限（去首尾空白后 ≤4 即可疑）：正常成功
     * 摘要至少是「值+单位」或一小段 JSON/句子（如「共5条记录」「张三剩余年假5天」），
     * ≤4 字符只能装下零信息形状（null/空串/纯空白/「无」「暂无数据」「null」「[]」；
     * 异常路径 e.getMessage() 为 null 时也落在这里）。误报代价可控——只多花一次
     * Tier1 flash 判定（~1s），漏报则空结果被静默当支撑，宁多查不放过
     * <p>
     * Character cap under which a resultSummary counts as "blank or extremely
     * short" (suspicious when ≤4 after trimming): a normal success summary is
     * at least a "value + unit" or a short JSON/sentence ("5 records in
     * total", "张三 has 5 annual-leave days left"), while ≤4 chars can only
     * hold zero-information shapes (null / empty / whitespace-only / 无 /
     * 暂无数据 / null / []; an exception path whose e.getMessage() is null
     * lands here too). The cost of a false positive is bounded — one extra
     * Tier1 flash verdict (~1s) — whereas a miss lets an empty result pass as
     * support silently; prefer over-checking.
     */
    private static final int SUSPICIOUSLY_SHORT_SUMMARY_MAX_CHARS = 4;

    /**
     * 判定 prompt 里单条工具结果摘要的截断长度（字符）：与 SseManager 的
     * TOOL_CALL_RESULT_SUMMARY_MAX_CHARS 同值（200，同样按值镜像，该常量为
     * private）——判定模型看到的与前端步骤条下发的是同一截断口径，prompt 整体保持
     * 紧凑
     * <p>
     * Truncation length (chars) for one tool-result summary inside the verdict
     * prompt: same value as SseManager's TOOL_CALL_RESULT_SUMMARY_MAX_CHARS
     * (200, mirrored by value as well since that constant is private) — the
     * judge sees exactly what the frontend step bar shipped, and the prompt
     * stays compact.
     */
    private static final int VERDICT_SUMMARY_MAX_CHARS = 200;

    /**
     * 终答缺口措辞词表（保守硬编码，任一命中即视为可疑信号之一）：全部是模型「打
     * 太极」时的典型收尾话术；刻板保守——扩词便宜，误伤会让用户白等一轮判定，v1
     * 只收任务口径明确列出的五条（「以…为准」以「为准」覆盖）
     * <p>
     * Gap-phrase list of the final answer (conservatively hardcoded; any hit
     * fires one of the suspicious signals): all typical hedging closers when
     * the model "deflects"; deliberately conservative — extending is cheap but
     * a false hit costs the user a wasted verdict round, so v1 keeps exactly
     * the five phrases the task named ("以…为准" is covered by 为准).
     */
    private static final List<String> GAP_PHRASES = List.of(
            "无法确认", "为准", "建议咨询", "暂时无法", "没有查询到");

    private VerifyGate() {
    }

    /**
     * Tier1 可疑信号判定（纯函数，任一命中即 true，命中与否决定要不要花那一次判定
     * 调用）：
     * <ol>
     *   <li>轨迹中任一 success=false 的行——但工具上限截断标记行
     *       （toolName={@link #TOOL_LIMIT_MARKER_NAME}）不计：它是告知性标注，
     *       落库时 success 固定 false，并非真实工具失败；</li>
     *   <li>任一已执行工具（同样排除截断标记）resultSummary 为空或极短
     *       （去空白后 ≤{@link #SUSPICIOUSLY_SHORT_SUMMARY_MAX_CHARS} 字符）；</li>
     *   <li>终答非空且含缺口措辞（{@link #GAP_PHRASES} 词表）——仅当 traces 非空
     *       （本轮问询确实用过工具）时成立：零工具轮（纯寒暄/知识问答）没有
     *       「工具结果支撑」可言，不做该检查。</li>
     * </ol>
     * traces 为 null 或空且终答无缺口措辞 → false；全入参 null 安全。
     * <p>
     * Tier1 suspicion test (pure function; any hit → true, deciding whether
     * that one verdict call is worth spending):
     * <ol>
     *   <li>any trace row with success=false — except the tool-limit truncation
     *       marker row (toolName={@link #TOOL_LIMIT_MARKER_NAME}): it is an
     *       informative annotation persisted with a fixed success=false, not a
     *       real tool failure;</li>
     *   <li>any executed tool (marker rows likewise excluded) whose
     *       resultSummary is blank or extremely short (≤
     *       {@link #SUSPICIOUSLY_SHORT_SUMMARY_MAX_CHARS} chars after
     *       trimming);</li>
     *   <li>a non-blank final answer containing gap phrasing
     *       (the {@link #GAP_PHRASES} list) — valid only when traces is
     *       non-empty (the question really used tools this round): a
     *       zero-tool round (pure greeting / knowledge Q&amp;A) has no notion
     *       of "tool support" and skips this check.</li>
     * </ol>
     * traces null/empty with no gap phrasing in the answer → false; all-null
     * inputs are safe.
     */
    public static boolean isSuspicious(List<ToolCallTrace> traces, String finalAnswerText) {
        // 零轨迹：无行级可疑信号，缺口措辞信号也不成立（见上方口径），直接放行
        // Zero traces: no row-level signals and the gap-phrase signal does not
        // apply either (see above) — pass through
        if (null == traces || traces.isEmpty()) {
            return false;
        }
        for (ToolCallTrace trace : traces) {
            // 防御性跳过 null 行与截断标记行：标记行 success=false 但只是告知性标注
            // Defensively skip null rows and the truncation marker row: the
            // marker carries success=false yet is purely informational
            if (null == trace || TOOL_LIMIT_MARKER_NAME.equals(trace.getToolName())) {
                continue;
            }
            if (!trace.isSuccess()) {
                return true;
            }
            if (StringUtils.trimToEmpty(trace.getResultSummary()).length()
                    <= SUSPICIOUSLY_SHORT_SUMMARY_MAX_CHARS) {
                return true;
            }
        }
        return containsAny(finalAnswerText, GAP_PHRASES);
    }

    /**
     * 构造 Tier1 判定调用的 prompt（中文，紧凑）：用户问题 + 工具结果摘要列表
     * （toolName + resultSummary，单条截断到
     * {@link #VERDICT_SUMMARY_MAX_CHARS} 字符；截断标记行按原样列出——它解释了
     * 终答为何可能保守收尾，是判定者需要的上下文）+ 终答全文，末尾以固定问句收口
     * （「上述回答是否有工具查询结果支撑？只答 是/否」，与判定输出的解析口径
     * {@link #parseVerdict} 配对）。全入参 null 安全（缺失段以空串/「（无工具
     * 调用）」占位）
     * <p>
     * Build the prompt of the Tier1 verdict call (Chinese, compact): the user
     * question + a list of tool-result summaries (toolName + resultSummary,
     * each truncated to {@link #VERDICT_SUMMARY_MAX_CHARS} chars; marker rows
     * are listed as-is — they explain why the final answer may hedge, context
     * the judge needs) + the full final answer, closed by a fixed question
     * ("上述回答是否有工具查询结果支撑？只答 是/否", paired with the output
     * parsing convention of {@link #parseVerdict}). All-null inputs are safe
     * (missing sections degrade to empty / a "（无工具调用）" placeholder).
     */
    public static String buildVerdictPrompt(String question, List<ToolCallTrace> traces, String finalAnswer) {
        StringBuilder prompt = new StringBuilder();
        prompt.append("用户问题：").append(StringUtils.trimToEmpty(question)).append('\n');
        prompt.append("工具查询结果：");
        if (null == traces || traces.isEmpty()) {
            prompt.append("（无工具调用）");
        } else {
            // 序号用列表下标展示（与 trace.seq 解耦，纯展示用途）
            // Numbering uses the list index (decoupled from trace.seq; for
            // display only)
            int index = 1;
            for (ToolCallTrace trace : traces) {
                if (null == trace) {
                    continue;
                }
                prompt.append('\n').append(index++).append(". ")
                        .append(StringUtils.trimToEmpty(trace.getToolName()))
                        .append("：")
                        .append(truncate(trace.getResultSummary(), VERDICT_SUMMARY_MAX_CHARS));
            }
        }
        prompt.append("\n模型最终回答：\n").append(StringUtils.trimToEmpty(finalAnswer)).append('\n');
        prompt.append("上述回答是否有工具查询结果支撑？只答 是/否");
        return prompt.toString();
    }

    /**
     * 解析判定模型的输出：含否定标记（否/不是/no，忽略大小写）→ false（无支撑，
     * 回喂 {@link #VERDICT_REJECT_FEEDBACK} 续环）；否则含肯定标记（是/yes）→
     * true；解析不出（空/空白/含糊）→ true。两类取向注释：
     * <ul>
     *   <li>fail-open：解析不出视为通过——验证层宁可不作为，也不让用户的回答
     *       卡在一台说话含糊的判定模型上；</li>
     *   <li>否定优先：输出同时含肯定与否定标记时按否定处理（如模型复述问句里的
     *       「是否」）——误拒的代价是至多一轮有界续环，误放的代价是无支撑答案
     *       静默出门，两害取其轻。</li>
     * </ul>
     * <p>
     * Parse the verdict model's output: containing a negative marker
     * (否 / 不是 / no, case-insensitive) → false (unsupported; feed
     * {@link #VERDICT_REJECT_FEEDBACK} and loop once more); otherwise
     * containing a positive marker (是 / yes) → true; unparseable
     * (blank / ambiguous) → true. The two documented biases:
     * <ul>
     *   <li>fail-open: unparseable counts as pass — the verifier prefers
     *       inaction over stalling the user's answer on a fuzzy judge;</li>
     *   <li>negative-first: an output containing both positive and negative
     *       markers (e.g. the model echoing the 是否 of the question) is
     *       treated as negative — a false rejection costs at most one bounded
     *       extra round, a false pass silently ships an unsupported answer;
     *       the lesser evil wins.</li>
     * </ul>
     */
    public static boolean parseVerdict(String modelOutput) {
        if (StringUtils.isBlank(modelOutput)) {
            // 空/空白输出：判定调用本身失效，fail-open 视为通过（与类注释的调用侧
            // try-catch 契约同一取向）
            // Blank output: the verdict call effectively failed; fail-open
            // treats it as pass (the same bias as the caller-side try-catch
            // contract in the class javadoc)
            return true;
        }
        String normalized = modelOutput.trim().toLowerCase();
        if (normalized.contains("否") || normalized.contains("不是") || normalized.contains("no")) {
            return false;
        }
        // 含肯定标记，或两者皆无（含糊）：true——含糊即 fail-open（见方法注释）
        // A positive marker, or neither (ambiguous): true — ambiguous is
        // fail-open (see the method comment)
        return true;
    }

    /**
     * 词表包含判定（null 安全，照 DataQueryFastPath 私有助手的口径）
     * <p>
     * List-contains test (null-safe, following the convention of the private
     * helper in DataQueryFastPath).
     */
    private static boolean containsAny(String text, List<String> features) {
        if (null == text) {
            return false;
        }
        for (String feature : features) {
            if (text.contains(feature)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 超长截断（null 安全）：超限截到 maxChars 字符并加省略号，未超限原样返回
     * <p>
     * Overlength truncation (null-safe): over the cap, cut to maxChars chars
     * plus an ellipsis; within the cap, returned as-is.
     */
    private static String truncate(String text, int maxChars) {
        String safe = StringUtils.trimToEmpty(text);
        if (safe.length() <= maxChars) {
            return safe;
        }
        return safe.substring(0, maxChars) + "…";
    }
}
