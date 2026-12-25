package com.pppp.zhimesh.common.platform.util;

import org.apache.commons.lang3.StringUtils;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Stateless lexical heuristics shared across core chat/QA orchestration and knowledge intent routing:
 * definite conversational NO_RAG matching and context-dependent follow-up detection.
 */
public final class QueryContextRules {

    private static final Pattern NO_RAG = Pattern.compile(
            "^(你好|您好|嗨|hello|hi|谢谢|感谢|thanks|thank you|再见|拜拜|好的|收到|你是谁|你能做什么|"
                    + "你(?:是|用的?是?|使用的?是?)(?:什么|哪个)模型|what model are you|which model are you|"
                    + "what (?:ai )?model do you use|早上好|晚上好|晚安|很高兴认识你)[!！,.，。?？~～]*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern AMBIGUOUS = Pattern.compile(
            "^(这个|那个|它|他们|她们|上面那个|继续|然后呢|为什么|怎么做|怎么办|再说说)[?？!！,.，。]*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern CONTEXT_REFERENCE = Pattern.compile(
            "^(?:(?:那|那么|然后|还有|另外|再)?(?:它|他|她|它们|他们|她们|其)(?:呢|又|也|为什么|怎么|如何|是否|会|能|要|是|有|没|不|把|被|的|[?？!！,.，。])|"
                    + "(?:上述|上面|前面|刚才|前者|后者)|"
                    + "(?:继续|接着|然后|再说说|展开说说|还有呢)|"
                    + "(?:那|那么)(?:为什么|怎么|如何|是否|怎么办|怎么做)|"
                    + "那.+呢)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EMBEDDED_CONTEXT_REFERENCE = Pattern.compile(
            "(?:这个|那个|这些|那些|它|它们|上述|上面|前面|刚才|前者|后者)"
                    + "(?:问题|接口|配置|方案|方法|步骤|错误|功能|模型|服务|工具|文档|知识库|节点|流程|情况|做法)?"
                    + "(?:呢|又|也|为什么|为何|怎么|如何|是否|能否|会不会|支持吗|可以吗|失败|报错)|"
                    + "\\b(?:this|that|it|they|the former|the latter|above|previous)\\b.{0,20}"
                    + "(?:why|how|whether|can|could|fail|error)",
            Pattern.CASE_INSENSITIVE);

    private QueryContextRules() {
    }

    /** Strong conversational matches can bypass query embedding altogether. */
    public static boolean isDefiniteNoRag(String rawQuery) {
        String query = StringUtils.trimToEmpty(rawQuery).toLowerCase(Locale.ROOT);
        return NO_RAG.matcher(query).find();
    }

    /** Whether the query contains ambiguous pronoun or back-reference phrasing. */
    public static boolean isAmbiguousContext(String rawQuery) {
        String query = StringUtils.trimToEmpty(rawQuery).toLowerCase(Locale.ROOT);
        return AMBIGUOUS.matcher(query).find()
                || CONTEXT_REFERENCE.matcher(query).find()
                || EMBEDDED_CONTEXT_REFERENCE.matcher(query).find();
    }

    /**
     * Only context-dependent or genuinely low-information turns need an LLM
     * rewrite. Complete standalone questions stay on the zero-extra-call path.
     */
    public static boolean requiresContextRewrite(String rawQuery) {
        return isAmbiguousContext(rawQuery) || !QueryInformationAnalyzer.hasInformativeTerms(rawQuery);
    }
}
