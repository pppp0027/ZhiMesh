package com.pppp.zhimesh.common.platform.languagemodel.tool;

import com.pppp.zhimesh.kernel.util.JsonUtil;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * C data_query 快路径 v1 的规则注册表与匹配器（纯函数，无 Spring 依赖）：把
 * 「查本人假期余额」一类高置信只读问答在工具循环之前直接映射为
 * 「工具名 + 参数模板」，由 {@code AbstractLLMService.streamingChat} 的分流点
 * 合成 {@code AiMessage(toolExecutionRequests=[req])} 交
 * {@link ToolRoundExecutor} 执行——跳过模型决策轮，把 2~3 轮 LLM 压到 1 轮
 * （free 档每轮排队+慢吐字，2026-10-30 生产实测同一问题 229.8s）。
 * <p>
 * v1 硬边界（宁可不触发不误触发）：
 * <ul>
 *   <li>注册表恰一条目：假期余额特征组合 → {@link #LEAVE_BALANCE_TOOL} +
 *       参数模板 {@code employee_name=@caller}；</li>
 *   <li>白名单硬编码在本类（只含无审批门只读工具），写入类永不进入——
 *       这是硬约束而非配置项；</li>
 *   <li>单意图守卫：含写操作关键词（请假/提交/申请等）、第三人称、超长、
 *       多问句一律不命中，回退正常循环；</li>
 *   <li>命中只产出「计划」，装配前提（工具已装配、非协作类、@caller 可解析、
 *       非恢复轮、开关开）由分流点判定，任一不满足即回退。</li>
 * </ul>
 * <p>
 * The rule registry and matcher of the C data_query fast path v1 (a pure
 * function, no Spring dependency): before the tool loop it maps
 * high-confidence read-only questions of the "check my own leave balance"
 * family straight to "tool name + argument template"; the diversion point in
 * {@code AbstractLLMService.streamingChat} then synthesizes an
 * {@code AiMessage(toolExecutionRequests=[req])} and hands it to
 * {@link ToolRoundExecutor} — skipping the model's decision round and
 * compressing 2-3 LLM rounds into 1 (every round on the free tier queues and
 * streams slowly; 229.8s measured for this very question in production,
 * 2026-10-30).
 * <p>
 * v1 hard boundaries (prefer not triggering over mis-triggering):
 * <ul>
 *   <li>exactly one registry entry: the leave-balance feature combination →
 *       {@link #LEAVE_BALANCE_TOOL} + the argument template
 *       {@code employee_name=@caller};</li>
 *   <li>the whitelist is hardcoded in this class (approval-free read-only
 *       tools only) and write-shaped tools can never enter — a hard
 *       constraint, not a configuration item;</li>
 *   <li>single-intent guard: write-intent keywords (ask-for-leave / submit /
 *       apply etc.), third-person markers, overlong input, or multiple
 *       questions never match — all fall back to the normal loop;</li>
 *   <li>a match yields a "plan" only; the assembly preconditions (tool
 *       actually wired, non-collaborative, @caller resolvable, not a resumed
 *       round, switch on) are judged at the diversion point, and any miss
 *       falls back.</li>
 * </ul>
 */
public final class DataQueryFastPath {

    /**
     * v1 唯一注册条目指向的工具：查本人假期余额（智聘人事系统 mock 的只读工具，
     * 无审批门）
     * <p>
     * The tool the only v1 registry entry points to: the caller's own leave
     * balance (a read-only tool of the Zhipin HR mock, with no approval gate).
     */
    public static final String LEAVE_BALANCE_TOOL = "get_leave_balance";

    /**
     * 参数模板中的调用者表达式：与 {@link ArgScopeDecorator#CALLER_EXPRESSION}
     * 同一语义（参数值 = 当前对话用户名），分流点负责解析成真实姓名
     * <p>
     * The caller expression inside argument templates: the same semantics as
     * {@link ArgScopeDecorator#CALLER_EXPRESSION} (the value = the current
     * chat user's name); the diversion point resolves it to the real name.
     */
    public static final String CALLER_EXPRESSION = ArgScopeDecorator.CALLER_EXPRESSION;

    /**
     * 参与匹配的最大问题长度（字符）：快路径只服务短小的单问句，超长问题几乎必然
     * 携带额外上下文/多意图，直接不命中
     * <p>
     * Maximum question length (chars) eligible for matching: the fast path
     * serves short single questions only; an overlong one almost surely carries
     * extra context or multiple intents and never matches.
     */
    public static final int MAX_QUERY_CHARS = 50;

    /**
     * 允许的句末标点个数上限：超过 1 个（。！？；等任意组合）视为多问句/多意图，
     * 不命中（"在吗？我年假还有几天？"这类寒暄+正问的复合句回正常循环）
     * <p>
     * Cap on sentence terminators allowed: more than one (any mix of 。！？；
     * etc.) reads as multiple questions/intents and never matches (a
     * greeting-plus-question compound goes back to the normal loop).
     */
    static final int MAX_SENTENCE_TERMINATORS = 1;

    /**
     * 写操作意图关键词：出现任一即不命中（复合句如"查下余额顺便帮我请假"必须走
     * 完整决策/ask_user/审批链，绝不直通）
     * <p>
     * Write-intent keywords: any occurrence kills the match (compound requests
     * like "check my balance and also file leave for me" must take the full
     * decision / ask_user / approval chain, never the fast lane).
     */
    private static final List<String> WRITE_INTENT_KEYWORDS = List.of(
            "请假", "销假", "提交", "申请", "报销", "工单", "取消", "修改", "变更", "审批", "预约", "登记");

    /**
     * 第三人称标记：出现即视为可能替他人查询（ArgScopeDecorator 的口径是仅限本人
     * 办理），不命中回正常循环——正常循环里模型会以他人姓名调用并被参数域拒绝
     * <p>
     * Third-person markers: any occurrence reads as a possible query for
     * someone else (the ArgScopeDecorator convention is self-service only), so
     * no match and back to the normal loop — where the model would call with
     * the other person's name and get rejected by the argument-scope gate.
     */
    private static final List<String> THIRD_PERSON_MARKERS = List.of("他", "她", "它");

    /**
     * 第一人称标记：命中的必要条件（v1 审查收紧——代词守卫挡不住人名，
     * 「帮我查一下张三的年假余额」会以提问者身份直通而静默答错对象）；无第一人称
     * 标记的问法（含政策类「公司年假一般有多少天」）一律回正常循环，由 ArgScope
     * 链路给出正确的拒绝或作答。金标准两样本（帮我看看还有几天年假？/我还有几天
     * 年假）均含「我」，照常命中
     * <p>
     * First-person markers: a required condition to hit (the v1 review
     * tightening — the pronoun guard cannot stop names: "check 张三's annual
     * leave balance for me" would run the fast lane as the asker and silently
     * answer for the wrong person); phrasings without a first-person marker
     * (including the policy question "how many days of annual leave does the
     * company give in general") all return to the normal loop, where the
     * ArgScope chain yields the correct rejection or answer. Both golden
     * samples ("帮我看看还有几天年假？" / "我还有几天年假") contain 我 and
     * keep hitting.
     */
    private static final List<String> FIRST_PERSON_MARKERS = List.of("我", "本人");

    /**
     * 领格助词「的」：出现即回退——既挡「张三的年假」（他人查询），也放弃「我的
     * 年假」（可容忍的 miss：正常循环仍以本人身份调用并答对，只是慢一轮）。区分
     * 「我的」与「张三的」需要人名识别，v1 不做，宁可不触发不误触发
     * <p>
     * The possessive particle 的: any occurrence falls back — it blocks
     * "张三's annual leave" (a query for someone else) at the cost of dropping
     * "my annual leave" (a tolerable miss: the normal loop still calls as the
     * caller and answers correctly, one round slower). Telling 我的 apart from
     * 张三的 needs name recognition, out of scope for v1 — never trigger
     * rather than mis-trigger.
     */
    private static final String POSSESSIVE_PARTICLE = "的";

    /**
     * v1 注册表（恰一条目）：主题特征 × 查询特征（各自任一命中）→ 工具 + 参数模板。
     * 主题侧刻意收紧——{@code 年假} 本身即个人余额语义；宽泛的 {@code 假期} 只以
     * 「假期+余额类问法」的组合词形进入（假期余额/假期还剩/假期剩多少/假期剩余/
     * 假期还有多少），单独的「假期+天数」问法（"国庆假期还有几天"问的是放假日期，
     * 不是余额）不放行
     * <p>
     * The v1 registry (exactly one entry): subject features × query features
     * (any of each hits) → the tool + argument template. The subject side is
     * deliberately tight — {@code 年假} (annual leave) is inherently a
     * personal-balance subject, while the broad {@code 假期} enters only as
     * compound bigrams pairing it with balance phrasings (假期余额 / 假期还剩 /
     * 假期剩多少 / 假期剩余 / 假期还有多少); the bare "holiday + days" phrasing
     * ("how many days until the national-day holiday" asks a calendar date,
     * not a balance) is not admitted.
     */
    private static final List<RegistryEntry> REGISTRY = List.of(
            new RegistryEntry(
                    List.of("年假", "假期余额", "假期还剩", "假期剩多少", "假期剩余", "假期还有多少"),
                    List.of("余额", "还剩", "还有多少", "剩多少", "剩余", "几天", "多少"),
                    LEAVE_BALANCE_TOOL,
                    Map.of("employee_name", CALLER_EXPRESSION)));

    /**
     * 只读工具白名单（硬编码，非配置）：v1 恰含假期余额查询一件。快路径执行的工具
     * 必须在此集合内（注册表条目按构造即属于白名单，分流点仍显式校验一次——纵深
     * 防御）；写入类/有审批门的工具永不进入
     * <p>
     * The read-only tool whitelist (hardcoded, not configuration): v1 contains
     * exactly the leave-balance lookup. A tool executed on the fast path must
     * be in this set (registry entries are whitelisted by construction, yet
     * the diversion point still checks explicitly — defense in depth);
     * write-shaped or approval-gated tools never enter.
     */
    private static final Set<String> READONLY_TOOL_WHITELIST = Set.of(LEAVE_BALANCE_TOOL);

    private DataQueryFastPath() {
    }

    /**
     * 匹配结果（注册表条目的不可变快照）：工具名 + 参数模板（参数名 → 表达式，
     * {@link #CALLER_EXPRESSION} 由分流点解析为当前对话用户名）
     * <p>
     * The match outcome (an immutable snapshot of a registry entry): the tool
     * name plus argument templates (argument name → expression, where
     * {@link #CALLER_EXPRESSION} is resolved to the current chat user's name
     * by the diversion point).
     */
    public record FastPathPlan(String toolName, Map<String, String> argumentTemplates) {
    }

    /**
     * 一条注册表条目：主题特征 + 查询特征（各自任一命中）→ 工具与参数模板
     * <p>
     * One registry entry: subject features + query features (any of each
     * hits) → the tool and its argument templates.
     */
    private record RegistryEntry(List<String> subjectFeatures, List<String> queryFeatures,
                                 String toolName, Map<String, String> argumentTemplates) {
    }

    /**
     * 规则匹配（金标准样本："帮我看看还有几天年假？"、"我还有几天年假"必须命中）：
     * 空白/超长/多句/含写操作关键词/含第三人称/无第一人称标记/含领格「的」直接
     * 不命中（后两条为 v1 审查收紧：挡人名他人查询与政策类问法的静默误作答）；
     * 否则按注册表求「主题特征 ∧ 查询特征」，首个命中的条目产出计划，无命中
     * 返回 null。匹配对象必须是用户的原始问句（非检索增强后的拼接文本）
     * <p>
     * Rule matching (golden samples that must hit: "帮我看看还有几天年假？"
     * and "我还有几天年假"): blank / overlong / multi-sentence input,
     * write-intent keywords, third-person markers, a missing first-person
     * marker, or the possessive particle 的 never match (the last two are the
     * v1 review tightening: they block named third-person queries and
     * policy-style questions that would otherwise be silently mis-answered);
     * otherwise each registry entry is evaluated as "subject feature AND
     * query feature", the first hit yields a plan, and no hit returns null.
     * The input must be the user's raw question (not the retrieval-augmented
     * composite text).
     */
    public static FastPathPlan match(String rawUserMessage) {
        if (StringUtils.isBlank(rawUserMessage)) {
            return null;
        }
        String text = rawUserMessage.trim();
        if (text.length() > MAX_QUERY_CHARS
                || countSentenceTerminators(text) > MAX_SENTENCE_TERMINATORS
                || containsAny(text, WRITE_INTENT_KEYWORDS)
                || containsAny(text, THIRD_PERSON_MARKERS)
                || !containsAny(text, FIRST_PERSON_MARKERS)
                || text.contains(POSSESSIVE_PARTICLE)) {
            return null;
        }
        for (RegistryEntry entry : REGISTRY) {
            if (containsAny(text, entry.subjectFeatures()) && containsAny(text, entry.queryFeatures())) {
                return new FastPathPlan(entry.toolName(), entry.argumentTemplates());
            }
        }
        return null;
    }

    /**
     * 工具是否在只读白名单内（分流点执行前显式校验，纵深防御）；null 视为不在
     * （Set.of 的 contains(null) 会抛 NPE，显式短路）
     * <p>
     * Whether the tool is on the read-only whitelist (checked explicitly by
     * the diversion point before executing — defense in depth); null counts as
     * not whitelisted (Set.of's contains(null) would throw an NPE, so it is
     * short-circuited explicitly).
     */
    public static boolean isWhitelistedTool(String toolName) {
        return null != toolName && READONLY_TOOL_WHITELIST.contains(toolName);
    }

    /**
     * 把参数模板解析为真实参数 JSON：{@link #CALLER_EXPRESSION} 的值替换为当前
     * 对话用户名（与 {@link ArgScopeDecorator} 同源口径——参数域装饰器据此放行），
     * 其余模板值按字面量保留；caller 不可解析或序列化失败返回 null（分流点回退）
     * <p>
     * Resolve the argument templates into the real arguments JSON: values of
     * {@link #CALLER_EXPRESSION} are replaced with the current chat user's
     * name (the same convention as {@link ArgScopeDecorator}, whose gate then
     * lets the call through), other template values stay literal; an
     * unresolvable caller or a serialization failure returns null (the
     * diversion point falls back).
     */
    public static String resolveArguments(FastPathPlan plan, String caller) {
        if (null == plan || StringUtils.isBlank(caller) || plan.argumentTemplates().isEmpty()) {
            return null;
        }
        Map<String, String> arguments = new LinkedHashMap<>();
        for (Map.Entry<String, String> template : plan.argumentTemplates().entrySet()) {
            arguments.put(template.getKey(),
                    CALLER_EXPRESSION.equals(template.getValue()) ? caller : template.getValue());
        }
        return JsonUtil.toJson(arguments);
    }

    /**
     * 句末标点计数（。！？；及半角对应）
     * <p>
     * Count sentence terminators (。！？; plus their half-width counterparts).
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

    private static boolean containsAny(String text, List<String> features) {
        for (String feature : features) {
            if (text.contains(feature)) {
                return true;
            }
        }
        return false;
    }
}
