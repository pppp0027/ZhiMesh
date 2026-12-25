package com.pppp.zhimesh.common.platform.languagemodel.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ForcedToolFirstPolicy 纯逻辑层的契约验证（design：宁缺勿滥、第一人称必要）：
 * <ul>
 *   <li>触发矩阵：第一人称 × 数据域词表逐词（假期/年假/余额/工单/报销/薪资/
 *       考勤/请假天数/个人信息/部门/职级）各命中一问，本人形态与设计金标准句
 *       「我还有多少天年假」在内；</li>
 *   <li>不触发矩阵：无第一人称（政策类/泛问，含词面命中但缺第一人称的样本）、
 *       第三人称、超长（阈值同 DataQueryFastPath.MAX_QUERY_CHARS）、多句疑问
 *       （句末标点超 1 个）、词表外、空白与 null；</li>
 *   <li>两个逐字契约文本（SYSTEM_POLICY_LINE / NUDGE_MESSAGE）以测试侧字面量
 *       锁定，且策略行恰为一行（注入形态契约）。</li>
 * </ul>
 * <p>
 * Contract verification of the ForcedToolFirstPolicy pure-logic layer
 * (design: prefer missing over over-matching; first person required):
 * <ul>
 *   <li>trigger matrix: first person × every domain word (假期 / 年假 / 余额 /
 *       工单 / 报销 / 薪资 / 考勤 / 请假天数 / 个人信息 / 部门 / 职级), one
 *       question each, plus the 本人 form and the design's golden question
 *       "我还有多少天年假";</li>
 *   <li>never-trigger matrix: no first person (policy-style / generic
 *       questions, including a domain-word hit lacking first person),
 *       third person, overlong (threshold shared with
 *       DataQueryFastPath.MAX_QUERY_CHARS), multiple questions (more than
 *       one sentence terminator), out-of-vocabulary, blank and null;</li>
 *   <li>the two verbatim-contract texts (SYSTEM_POLICY_LINE / NUDGE_MESSAGE)
 *       locked by test-side literals, with the policy line exactly one line
 *       (the injection-shape contract).</li>
 * </ul>
 */
class ForcedToolFirstPolicyTest {

    /**
     * 触发矩阵样本：每条钉住词表中的一个词（行尾注释），全部含第一人称、
     * 单句、未超长
     * <p>
     * Trigger-matrix samples: each pins one vocabulary word (trailing
     * comment); all carry a first-person marker, a single sentence, and
     * stay under the length cap.
     */
    private static final List<String> TRIGGER_SAMPLES = List.of(
            "我的假期还剩多少", // 假期
            "我还有多少天年假", // 年假（设计金标准句）
            "我还有几天年假", // 年假（快路径金标准变体）
            "本人还有几天年假", // 年假 + 本人形态
            "帮我查一下余额", // 余额 + 帮我形态
            "我的工单处理到哪一步了", // 工单
            "我的报销到账了吗", // 报销
            "帮我查下这个月薪资", // 薪资
            "我这周考勤有异常吗", // 考勤
            "我今年还剩多少请假天数", // 请假天数
            "帮我看看我的个人信息", // 个人信息
            "我在哪个部门", // 部门
            "我的职级是多少"); // 职级（含领格「的」——与快路径不同，本策略不排除）

    @Test
    void firstPersonPlusEachDomainWordTriggers() {
        // 第一人称必要 ∧ 词表命中：13 条样本逐条触发（词表 11 词全覆盖 +
        // 「本人」「帮我」第一人称形态与设计金标准句）
        // First person required AND vocabulary hit: all 13 samples trigger
        // one by one (11 vocabulary words fully covered, plus the 本人 /
        // 帮我 first-person forms and the design's golden question)
        for (String question : TRIGGER_SAMPLES) {
            assertThat(ForcedToolFirstPolicy.matchesPersonalDataQuery(question))
                    .as("question should hit: %s", question)
                    .isTrue();
        }
    }

    @Test
    void guardMatrixNeverTriggers() {
        // 守卫矩阵：无第一人称（含词面命中但缺第一人称的「部门聚餐」）/第三人称/
        // 超长/多句疑问/词表外/空白一律不触发——宁缺勿滥
        // Guard matrix: no first person (including the domain-word-hitting
        // but first-person-less "部门聚餐") / third person / overlong /
        // multiple questions / out-of-vocabulary / blank never trigger —
        // prefer missing over over-matching
        String overlong = "我的年假还剩几天" + "以及一些和年假无关的补充说明内容".repeat(4);
        assertThat(overlong.length()).isGreaterThan(DataQueryFastPath.MAX_QUERY_CHARS);
        List<String> neverHit = List.of(
                // 无第一人称：政策类与泛问
                // No first person: policy-style and generic questions
                "公司年假一般有多少天",
                "余额该怎么查",
                "部门聚餐是哪天",
                // 第三人称：替他人查询回正常循环
                // Third person: queries for someone else go back to the normal loop
                "帮他看看年假还有几天",
                "她的考勤这周正常吗",
                "查一下它的工单状态",
                // 超长：阈值与快路径同源
                // Overlong: threshold shared with the fast path
                overlong,
                // 多句疑问：句末标点超 1 个（复合意图保守不触发）
                // Multiple questions: more than one terminator (compound
                // intents conservatively never trigger)
                "在吗？我还有几天年假？",
                "帮我看看余额。再看看考勤。",
                // 词表外：有第一人称但无个人数据词面
                // Out of vocabulary: first person present but no
                // personal-data wording
                "帮我写一首关于秋天的诗",
                "今天天气怎么样？",
                // 空白
                // Blank
                "  ",
                "");
        for (String question : neverHit) {
            assertThat(ForcedToolFirstPolicy.matchesPersonalDataQuery(question))
                    .as("question should not hit: %s", question)
                    .isFalse();
        }
        assertThat(ForcedToolFirstPolicy.matchesPersonalDataQuery(null)).isFalse();
    }

    @Test
    void systemPolicyLineIsVerbatimLocked() {
        // 逐字契约：SYSTEM_POLICY_LINE 与测试侧字面量逐字节相等（改动任一侧
        // 即红），且恰为一行（作为一行追加到 system message 末尾）
        // Verbatim contract: SYSTEM_POLICY_LINE equals the test-side literal
        // byte for byte (any side changing goes red), and is exactly one
        // line (appended as a single line to the end of the system message)
        assertThat(ForcedToolFirstPolicy.SYSTEM_POLICY_LINE)
                .isEqualTo("凡涉及当前用户个人数据且可用工具可查的，必须先调用工具查询，禁止凭记忆或常识直接作答。");
        assertThat(ForcedToolFirstPolicy.SYSTEM_POLICY_LINE).doesNotContain("\n");
    }

    @Test
    void nudgeMessageIsVerbatimLocked() {
        // 逐字契约：NUDGE_MESSAGE 与测试侧字面量逐字节相等（改动任一侧即红），
        // 且恰为一行（作为一条 UserMessage 整体回喂）
        // Verbatim contract: NUDGE_MESSAGE equals the test-side literal byte
        // for byte (any side changing goes red), and is exactly one line
        // (fed back whole as one UserMessage)
        assertThat(ForcedToolFirstPolicy.NUDGE_MESSAGE)
                .isEqualTo("你未调用任何工具就回答了涉及用户个人数据的问题；请先调用可用工具查询，再基于查询结果作答。");
        assertThat(ForcedToolFirstPolicy.NUDGE_MESSAGE).doesNotContain("\n");
    }
}
