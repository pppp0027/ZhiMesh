package com.pppp.zhimesh.common.platform.languagemodel.tool;

import org.apache.commons.lang3.StringUtils;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * ForcedToolFirst（通用强制工具优先）策略的纯逻辑部件（守卫式纯函数，无 Spring
 * 依赖）：「涉及当前用户个人数据且工具可查」的问题禁止模型凭记忆或常识直出——
 * 生产实测 deepseek-flash 无工具直出并打太极（工单 13310）。本类提供两件东西：
 * ①个人数据特征守卫 {@link #matchesPersonalDataQuery}；②两个逐字契约文本
 * （{@link #SYSTEM_POLICY_LINE} 动作 a：装配时追加到 system message 末尾；
 * {@link #NUDGE_MESSAGE} 动作 b：循环以 tool_calls=0 收敛且守卫命中时作为
 * UserMessage 回喂打回，至多 1 次，计数由调用方持有）。开关
 * （forced-tool-first-enabled）不在本类读取，由调用方以 boolean 传入后决定
 * 是否采用；快路径（{@link DataQueryFastPath}）命中优先于此机制——快路径本身
 * 就是工具调用，天然满足。
 * <p>
 * 触发口径与 {@link DataQueryFastPath} 同源但刻意比它宽：快路径跳过模型决策轮，
 * 必须「零误触发」；本策略只强制「先查再说」（最坏多一轮工具调用，无害），故
 * 数据域词面覆盖全部个人数据主题而不止假期余额，也不排除领格「的」（「我的职级
 * 是多少」正是要兜住的个人数据问法）。守卫矩阵（全部满足才命中，宁缺勿滥）：
 * <ul>
 *   <li>第一人称必要：含「我/本人」任一（帮我/我的均含「我」，与
 *       DataQueryFastPath 第一人称判定同口径）——政策类「公司年假一般有多少天」
 *       不命中，回正常循环由 ArgScope 链路作答；</li>
 *   <li>命中保守数据域词表（{@link #PERSONAL_DATA_DOMAIN_KEYWORDS} 硬编码，
 *       非配置）；</li>
 *   <li>排除：第三人称（替他人查询回正常循环，由参数域拒绝）、超长（阈值同
 *       {@link DataQueryFastPath#MAX_QUERY_CHARS}）、多句疑问（句末标点超过
 *       1 个即视为复合意图，保守不触发）。</li>
 * </ul>
 * <p>
 * The pure-logic piece of the ForcedToolFirst (universal tool-first) policy
 * (a guard-style pure function, no Spring dependency): questions about the
 * current user's personal data that a tool can answer must never be answered
 * from the model's memory or common sense — production observation:
 * deepseek-flash answered tool-free and deflected (ticket 13310). This class
 * provides two things: ① the personal-data feature guard
 * {@link #matchesPersonalDataQuery}; ② two verbatim-contract texts
 * ({@link #SYSTEM_POLICY_LINE}, action a: appended to the system message at
 * assembly; {@link #NUDGE_MESSAGE}, action b: fed back as a UserMessage when
 * the loop converges with tool_calls=0 and the guard hits — at most once,
 * the counter held by the caller). The switch (forced-tool-first-enabled) is
 * not read here: the caller passes it as a boolean before adopting either
 * action. A fast-path ({@link DataQueryFastPath}) hit takes priority over
 * this mechanism — the fast path itself is a tool call and satisfies it
 * natively.
 * <p>
 * The trigger convention is the same family as {@link DataQueryFastPath}
 * but deliberately wider: the fast path skips the model's decision round and
 * must never mis-trigger; this policy only forces "look it up first" (at
 * worst one extra tool round, harmless), so the domain vocabulary covers all
 * personal-data subjects rather than leave balance alone, and the possessive
 * particle 的 is NOT excluded ("what is my job level" is exactly the kind of
 * personal-data question to catch). Guard matrix (all required, prefer
 * missing over mis-hitting):
 * <ul>
 *   <li>first person required: contains 我 or 本人 (帮我 / 我的 both carry
 *       我 — the same first-person convention as DataQueryFastPath) — the
 *       policy question "how many days of annual leave does the company give
 *       in general" never hits and goes back to the normal loop where the
 *       ArgScope chain answers;</li>
 *   <li>hits the conservative personal-data domain vocabulary
 *       ({@link #PERSONAL_DATA_DOMAIN_KEYWORDS}, hardcoded, not
 *       configuration);</li>
 *   <li>exclusions: third person (queries for someone else return to the
 *       normal loop and get rejected by the argument-scope gate), overlong
 *       (threshold shared with {@link DataQueryFastPath#MAX_QUERY_CHARS}),
 *       and multiple questions (more than one sentence terminator reads as a
 *       compound intent — conservatively never triggers).</li>
 * </ul>
 */
public final class ForcedToolFirstPolicy {

    /**
     * 动作 a 的策略指令行（TOOL_FIRST 档装配时追加到 system message 末尾，恰
     * 一行）：要求涉及当前用户个人数据且可用工具可查的问题必须先调用工具查询。
     * 逐字契约：文本变更需同步更新锁定它的 ForcedToolFirstPolicyTest
     * <p>
     * The policy instruction line of action a (appended to the end of the
     * system message at assembly on the TOOL_FIRST profile, exactly one
     * line): questions about the current user's personal data that an
     * available tool can answer must query the tool first. Verbatim
     * contract: changing the text requires updating ForcedToolFirstPolicyTest,
     * which locks it.
     */
    public static final String SYSTEM_POLICY_LINE =
            "凡涉及当前用户个人数据且可用工具可查的，必须先调用工具查询，禁止凭记忆或常识直接作答。";

    /**
     * 动作 b 的打回消息（循环以 tool_calls=0 收敛且守卫命中时作为 UserMessage
     * 注入回喂模型，至多 1 次）：指出未调用工具即作答个人数据问题，要求先查
     * 再答。逐字契约：文本变更需同步更新锁定它的 ForcedToolFirstPolicyTest
     * <p>
     * The nudge message of action b (injected back into the model as a
     * UserMessage when the loop converges with tool_calls=0 and the guard
     * hits, at most once): points out that a personal-data question was
     * answered without any tool call and demands querying before answering.
     * Verbatim contract: changing the text requires updating
     * ForcedToolFirstPolicyTest, which locks it.
     */
    public static final String NUDGE_MESSAGE =
            "你未调用任何工具就回答了涉及用户个人数据的问题；请先调用可用工具查询，再基于查询结果作答。";

    /**
     * 参与匹配的最大问题长度（字符）：与 {@link DataQueryFastPath#MAX_QUERY_CHARS}
     * 同源同值（快路径与本守卫共用同一超长口径，改动即同步）——超长问题几乎必然
     * 携带额外上下文/复合意图，保守不触发
     * <p>
     * Maximum question length (chars) eligible for matching: the same value
     * from the same source as {@link DataQueryFastPath#MAX_QUERY_CHARS} (the
     * fast path and this guard share one overlong convention — changing it
     * changes both) — an overlong question almost surely carries extra
     * context or compound intents and conservatively never triggers.
     */
    private static final int MAX_QUERY_CHARS = DataQueryFastPath.MAX_QUERY_CHARS;

    /**
     * 允许的句末标点个数上限：与 {@link DataQueryFastPath#MAX_SENTENCE_TERMINATORS}
     * 同源同值——超过 1 个（。！？；等任意组合）视为多句疑问/复合意图，保守不触发
     * <p>
     * Cap on sentence terminators allowed: the same value from the same
     * source as {@link DataQueryFastPath#MAX_SENTENCE_TERMINATORS} — more
     * than one (any mix of 。！？； etc.) reads as multiple questions or a
     * compound intent and conservatively never triggers.
     */
    private static final int MAX_SENTENCE_TERMINATORS = DataQueryFastPath.MAX_SENTENCE_TERMINATORS;

    /**
     * 第一人称标记：命中的必要条件（与 DataQueryFastPath 同口径；帮我/我的均含
     * 「我」，无需单列）——无第一人称的问法（含政策类「公司年假一般有多少天」）
     * 不触发，回正常循环由 ArgScope 链路给出正确的作答或拒绝
     * <p>
     * First-person markers: a required condition to hit (the same convention
     * as DataQueryFastPath; 帮我 / 我的 both carry 我, no separate entries
     * needed) — phrasings without a first-person marker (including the policy
     * question "how many days of annual leave does the company give in
     * general") never trigger and return to the normal loop where the ArgScope
     * chain yields the correct answer or rejection.
     */
    private static final List<String> FIRST_PERSON_MARKERS = List.of("我", "本人");

    /**
     * 第三人称标记：出现即视为可能替他人查询，不触发回正常循环——正常循环里模型
     * 会以他人姓名调用并被参数域拒绝（与 DataQueryFastPath 同口径）
     * <p>
     * Third-person markers: any occurrence reads as a possible query for
     * someone else, so no trigger and back to the normal loop — where the
     * model would call with the other person's name and get rejected by the
     * argument-scope gate (the same convention as DataQueryFastPath).
     */
    private static final List<String> THIRD_PERSON_MARKERS = List.of("他", "她", "它");

    /**
     * 保守个人数据域词表（硬编码，非配置，宁缺勿滥）：命中任一即视为个人数据
     * 主题。v1 覆盖假期/年假/余额/工单/报销/薪资/考勤/请假天数/个人信息/部门/
     * 职级——全部是「查本人记录」类主题；宽泛词（如公司、流程）刻意不入表，
     * 防止误伤一般咨询。扩表须同步 ForcedToolFirstPolicyTest 的触发矩阵
     * <p>
     * The conservative personal-data domain vocabulary (hardcoded, not
     * configuration, prefer missing over over-matching): hitting any entry
     * reads as a personal-data subject. v1 covers 假期 (vacation) / 年假
     * (annual leave) / 余额 (balance) / 工单 (ticket) / 报销 (reimbursement)
     * / 薪资 (salary) / 考勤 (attendance) / 请假天数 (leave days) / 个人信息
     * (personal info) / 部门 (department) / 职级 (job level) — all
     * "look up my own record" subjects; broad words (company, process etc.)
     * are deliberately left out to spare generic consultations. Extending the
     * vocabulary must update ForcedToolFirstPolicyTest's trigger matrix in
     * step.
     */
    private static final Set<String> PERSONAL_DATA_DOMAIN_KEYWORDS = Set.of(
            "假期", "年假", "余额", "工单", "报销", "薪资", "考勤", "请假天数", "个人信息", "部门", "职级");

    private ForcedToolFirstPolicy() {
    }

    /**
     * 个人数据特征守卫（金标准样本："我还有多少天年假"、"我的职级是多少"必须
     * 命中）：空白直接不命中；随后按守卫矩阵求值——超长、多句疑问（句末标点
     * 超 1 个）、含第三人称标记、无第一人称标记、未命中数据域词表，任一不满足
     * 即不命中。匹配对象必须是用户的原始问句（非检索增强后的拼接文本）。
     * 纯判定：不读配置、不读开关（forced-tool-first-enabled 由调用方判定后
     * 再采用动作 a/b）
     * <p>
     * The personal-data feature guard (golden samples that must hit: "我还有
     * 多少天年假" and "我的职级是多少"): blank input never hits; the guard
     * matrix then evaluates as — overlong, multiple questions (more than one
     * sentence terminator), third-person markers, a missing first-person
     * marker, or a miss of the domain vocabulary each kills the hit. The
     * input must be the user's raw question (not the retrieval-augmented
     * composite text). Pure judgment: it reads neither configuration nor the
     * switch (the caller checks forced-tool-first-enabled before adopting
     * actions a/b).
     */
    public static boolean matchesPersonalDataQuery(String questionText) {
        if (StringUtils.isBlank(questionText)) {
            return false;
        }
        String text = questionText.trim();
        return text.length() <= MAX_QUERY_CHARS
                && countSentenceTerminators(text) <= MAX_SENTENCE_TERMINATORS
                && !containsAny(text, THIRD_PERSON_MARKERS)
                && containsAny(text, FIRST_PERSON_MARKERS)
                && containsAny(text, PERSONAL_DATA_DOMAIN_KEYWORDS);
    }

    /**
     * 句末标点计数（。！？；及半角对应）——与 DataQueryFastPath 同一计数口径
     * <p>
     * Count sentence terminators (。！？; plus their half-width counterparts)
     * — the same counting convention as DataQueryFastPath.
     */
    private static int countSentenceTerminators(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if ("。！？；!?;".indexOf(text.charAt(i)) >= 0) {
                count++;
            }
        }
        return count;
    }

    private static boolean containsAny(String text, Collection<String> features) {
        for (String feature : features) {
            if (text.contains(feature)) {
                return true;
            }
        }
        return false;
    }
}
