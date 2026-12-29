package com.pppp.zhimesh.common.chat.helper;

import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalMode;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import com.pppp.zhimesh.common.chat.service.CharacterService;
import com.pppp.zhimesh.common.chat.service.UserMcpService;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.platform.helper.LabeledEvidenceFormatter;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import com.pppp.zhimesh.common.chat.memory.CharacterMemoryVectorRetriever;
import com.pppp.zhimesh.common.platform.languagemodel.SyncChatModelHandle;
import com.pppp.zhimesh.common.platform.languagemodel.SyncChatModelRegistry;
import com.pppp.zhimesh.common.platform.rag.CharacterRagExecutor;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.common.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.Content;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.Collections;
import java.util.List;

/**
 * Character 聊天辅助类
 * <p>
 * 从 {@link com.pppp.zhimesh.common.chat.service.CharacterMessageService} 提取的核心逻辑，
 * 供 Agent 节点和 Character 聊天服务共用。
 * </p>
 * <p>
 * Character chat helper — core logic extracted from CharacterMessageService,
 * shared between Agent node and Character chat service.
 * </p>
 */
@Slf4j
public class CharacterChatHelper {

    private CharacterChatHelper() {
    }

    /**
     * 多知识库搜索、记忆搜索
     * <p>
     * Concurrent RAG retrieval from knowledge bases and character memory.
     * </p>
     *
     * @param characterId 角色ID / Character ID
     * @param filteredKb  有效的已关联的知识库 / Filtered enabled knowledge bases
     * @param llmService  大模型服务 / LLM service
     * @param embeddingModel 向量化模型 / Embedding model
     * @param queryText   查询文本 / Query text
     * @param memoryId short-term memory used only when the query needs context
     * @return 检索结果列表 / Retrieval result list
     */
    public static List<RetrieverWrapper> retrieve(Long characterId, List<KbInfoResp> filteredKb,
                                                  AbstractLLMService llmService, EmbeddingModel embeddingModel,
                                                  String queryText, String memoryId) {
        return retrieve(characterId, filteredKb, llmService, embeddingModel, queryText, memoryId, false);
    }

    /**
     * 多知识库搜索、记忆搜索
     * <p>
     * Concurrent RAG retrieval from knowledge bases and character memory.
     * </p>
     *
     * @param characterId 角色ID / Character ID
     * @param filteredKb  有效的已关联的知识库 / Filtered enabled knowledge bases
     * @param llmService  大模型服务 / LLM service
     * @param embeddingModel 向量化模型 / Embedding model
     * @param queryText   查询文本 / Query text
     * @param memoryId short-term memory used only when the query needs context
     * @param modelAuthoredQuery query 是否由 Agentic 工具循环中的模型自拟：
     *                           此时跳过 ContextualQueryRewriter 改写（模型已带全上下文，
     *                           改写属于重复 LLM 调用）/ whether the query was authored by
     *                           the agentic tool loop's model: skips the contextual
     *                           rewrite, which would be a redundant LLM call
     * @return 检索结果列表 / Retrieval result list
     */
    public static List<RetrieverWrapper> retrieve(Long characterId, List<KbInfoResp> filteredKb,
                                                  AbstractLLMService llmService, EmbeddingModel embeddingModel,
                                                  String queryText, String memoryId, boolean modelAuthoredQuery) {
        return retrieve(characterId, filteredKb, llmService, embeddingModel, queryText, memoryId,
                modelAuthoredQuery, null);
    }

    /**
     * 7 参重载的完整入口：SSE 聊天路径传入 knowledgeSearchingSseUuid，使"正在检索
     * 知识库"前端状态只在 RAG 门控（NO_RAG 短路/范围门控/意图路由）真正放行知识库
     * 检索时、且检索即将执行前发送；Agentic 工具路径传 null（工具调用已有独立的
     * 前端状态，避免状态互相覆盖）。
     * <p>
     * Full entry point of the 7-arg overload: SSE chat callers pass
     * knowledgeSearchingSseUuid so the "searching knowledge" frontend state is
     * emitted only when the RAG gates (NO_RAG short-circuit / scope preflight /
     * intent routing) actually admit knowledge-base retrieval, right before it
     * executes; the agentic tool path passes null (tool calls already have
     * their own frontend state, which must not be overwritten).
     */
    public static List<RetrieverWrapper> retrieve(Long characterId, List<KbInfoResp> filteredKb,
                                                  AbstractLLMService llmService, EmbeddingModel embeddingModel,
                                                  String queryText, String memoryId, boolean modelAuthoredQuery,
                                                  String knowledgeSearchingSseUuid) {
        MemoryRetrievalPolicy memoryPolicy = SpringUtil.getBean(MemoryRetrievalPolicy.class);
        if (shouldSkipAllExternalSources(queryText, memoryPolicy)) {
            log.debug("Retrieval preflight skipped all external sources, questionChars:{}",
                    StringUtils.length(queryText));
            return List.of();
        }
        ContextualQueryRewriter.Result resolvedQuery = resolveRetrievalQuery(
                queryText, filteredKb, memoryId, llmService, modelAuthoredQuery);
        MemoryRetrievalMode memoryMode = memoryPolicy.decide(queryText);
        CharacterRagExecutor.MemoryChannelRequest memoryRequest = new CharacterRagExecutor.MemoryChannelRequest(
                memoryMode.includesSemantic(), memoryMode.includesEpisodic(), memoryMode.isAuto());
        Runnable onKnowledgeSearching = StringUtils.isNotBlank(knowledgeSearchingSseUuid)
                ? () -> SseManager.sendPartial(knowledgeSearchingSseUuid,
                        ZhiMeshConstant.SSEEventName.STATE_CHANGED,
                        ZhiMeshConstant.SSEEventData.STATE_KNOWLEDGE_SEARCHING)
                : null;
        SyncChatModelHandle modelHandle = llmService == null ? null
                : SyncChatModelRegistry.getHandleById(llmService.getAiModel().getId(), false);
        if (modelHandle == null && llmService != null) {
            modelHandle = new SyncChatModelHandle(llmService.getAiModel(), llmService.getPlatform(), null, null);
        }
        return SpringUtil.getBean(CharacterRagExecutor.class).retrieveCombinedLegacy(
                characterId, filteredKb, modelHandle, embeddingModel,
                queryText, resolvedQuery.retrievalQuery(), resolvedQuery.rewritten(),
                memoryRequest, onKnowledgeSearching);
    }

    /**
     * 解析最终检索查询：常规路径（用户原话）经 ContextualQueryRewriter 结合对话上下文改写；
     * modelAuthoredQuery=true（Agentic 工具路径，query 由循环中的模型带全上下文自拟）时
     * 跳过改写直接透传——改写器本身是一次 LLM 调用，对模型自拟 query 属于重复消费，
     * 且该调用游离于计费链路之外（评审 M-3）。
     */
    static ContextualQueryRewriter.Result resolveRetrievalQuery(String queryText, List<KbInfoResp> filteredKb,
                                                                String memoryId, AbstractLLMService llmService,
                                                                boolean modelAuthoredQuery) {
        if (filteredKb.isEmpty()) {
            return new ContextualQueryRewriter.Result(queryText, queryText, false, false,
                    "no attached knowledge base");
        }
        if (modelAuthoredQuery) {
            return new ContextualQueryRewriter.Result(queryText, queryText, false, false,
                    "model-authored query");
        }
        return SpringUtil.getBean(ContextualQueryRewriter.class).resolve(queryText, memoryId, llmService);
    }

    public static ContextualQueryRewriter.Result resolveStandaloneOrContextualQuery(
            String queryText, String memoryId, AbstractLLMService llmService) {
        return SpringUtil.getBean(ContextualQueryRewriter.class).resolve(queryText, memoryId, llmService);
    }

    /**
     * Core-owned character memory retrieval (semantic + episodic channels),
     * separated from knowledge-base retrieval so core continues to manage
     * character memory while KB retrieval runs behind KnowledgeRetrievalPort.
     */
    public static List<RetrieverWrapper> retrieveMemory(Long characterId,
                                                        AbstractLLMService llmService,
                                                        EmbeddingModel embeddingModel,
                                                        String rawQuery,
                                                        String retrievalQuery) {
        MemoryRetrievalPolicy memoryPolicy = SpringUtil.getBean(MemoryRetrievalPolicy.class);
        if (shouldSkipAllExternalSources(rawQuery, memoryPolicy)) {
            return List.of();
        }
        MemoryRetrievalMode memoryMode = memoryPolicy.decide(rawQuery);
        if (memoryMode == MemoryRetrievalMode.NONE) {
            return List.of();
        }
        CharacterRagExecutor.MemoryChannelRequest memoryRequest = new CharacterRagExecutor.MemoryChannelRequest(
                memoryMode.includesSemantic(), memoryMode.includesEpisodic(), memoryMode.isAuto());
        CharacterMemoryVectorRetriever retriever = SpringUtil.getBean(CharacterMemoryVectorRetriever.class);
        if (retriever == null) {
            return List.of();
        }
        return retriever.retrieve(
                characterId, embeddingModel, retrievalQuery, memoryRequest);
    }

    /**
     * Renders fragments returned by {@link com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort}
     * without trailing section padding or "None" placeholder (matches {@link LabeledEvidenceFormatter#format}).
     */
    public static String formatRawKnowledgeFragments(boolean labelingEnabled, List<KnowledgeFragment> fragments) {
        if (fragments == null || fragments.isEmpty()) {
            return "";
        }
        StringBuilder rendered = new StringBuilder();
        if (!labelingEnabled) {
            for (int i = 0; i < fragments.size(); i++) {
                if (i > 0) {
                    rendered.append('\n');
                }
                rendered.append(StringUtils.defaultString(fragments.get(i).text()));
            }
        } else {
            for (int i = 0; i < fragments.size(); i++) {
                KnowledgeFragment fragment = fragments.get(i);
                if (i > 0) {
                    rendered.append("\n\n");
                }
                String label = KnowledgeFragment.CONTENT_TYPE_GRAPH_RELATION.equals(fragment.contentType())
                        ? (fragment.graphProvenanceAmbiguous() ? "【图谱关系·泛化】" : "【图谱关系·推断】")
                        : "【文档片段】";
                rendered.append('[').append(i + 1).append(']')
                        .append(label)
                        .append('\n')
                        .append(StringUtils.defaultString(fragment.text()));
            }
        }
        return rendered.toString();
    }

    /**
     * Renders fragments returned by {@link com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort}
     * with the exact same labeling and separator format as {@link #buildMemoryAndKnowledge(List)}.
     */
    public static String formatKnowledgeFragments(boolean labelingEnabled, List<KnowledgeFragment> fragments) {
        String raw = formatRawKnowledgeFragments(labelingEnabled, fragments);
        if (raw.isEmpty()) {
            return "None\n";
        }
        return raw + "\n\n";
    }

    /**
     * Only inputs that are provably unable to need retrieval may stop before the
     * fail-open KB and memory gates. Context-dependent, low-information turns
     * such as “这个呢” or “继续” must proceed so conversation-aware routing can
     * return UNCERTAIN instead of being mistaken for a trivial greeting.
     */
    public static boolean shouldSkipAllExternalSources(String queryText, MemoryRetrievalPolicy memoryPolicy) {
        return StringUtils.isBlank(queryText) || memoryPolicy.isTrivialTurn(queryText);
    }

    /**
     * 将检索结果分离为记忆文本和知识文本
     * <p>
     * Separate retrieved content into memory text and knowledge text. Memory text
     * combines two channels: stable semantic knowledge and a timeline-flavored
     * "past events" section for episodic memories. Episodic items are formatted
     * with their content from the vector segment as-is (timestamps/importance/event_type
     * already live in the segment metadata and could be surfaced here later if needed).
     * <p>
     * 将检索结果分离为记忆文本和知识文本。记忆文本融合两个通道：稳定的语义知识 +
     * "过往事件"段（episodic）。
     * </p>
     */
    public static Pair<String, String> buildMemoryAndKnowledge(List<RetrieverWrapper> wrappers) {
        StringBuilder semanticMemory = new StringBuilder();
        StringBuilder episodicMemory = new StringBuilder();
        StringBuilder knowledge = new StringBuilder();
        wrappers.forEach(item -> {
            String retrieveType = item.getContentFrom();
            List<Content> response = item.getResponse();
            if (response == null) {
                return;
            }
            if (ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY.equals(retrieveType)) {
                for (Content content : response) {
                    semanticMemory.append("- ").append(content.textSegment().text()).append("\n");
                }
            } else if (ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC.equals(retrieveType)) {
                for (Content content : response) {
                    episodicMemory.append("- ").append(content.textSegment().text()).append("\n");
                }
            } else if (ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE.equals(retrieveType)) {
                if (!response.isEmpty()) {
                    knowledge.append(LabeledEvidenceFormatter.format(SpringUtil.getBean(
                                    ZhiMeshProperties.class).getRetrieval()
                                    .isEvidenceLabelingEnabled(), response))
                            .append('\n');
                }
            }
        });

        StringBuilder memory = new StringBuilder();
        if (semanticMemory.isEmpty() && episodicMemory.isEmpty()) {
            memory.append("None\n");
        } else {
            if (!semanticMemory.isEmpty()) {
                memory.append("[Stable knowledge about the user]\n").append(semanticMemory).append("\n");
            }
            if (!episodicMemory.isEmpty()) {
                memory.append("[Past events you recall]\n").append(episodicMemory).append("\n");
            }
        }
        if (knowledge.isEmpty()) {
            knowledge.append("None\n");
        } else {
            knowledge.append("\n");
        }
        return Pair.of(memory.toString(), knowledge.toString());
    }

    /**
     * 根据 Character 配置构建聊天请求参数
     * <p>
     * Build ChatModelRequest from Character configuration.
     * </p>
     *
     * @param character       角色 / Character
     * @param userPrompt      处理后的用户提示词 / Processed user prompt
     * @param user            用户 / User
     * @param llmService      LLM 服务 / LLM service
     * @param enableMcp       是否启用 MCP 工具 / Enable MCP tools
     * @param enableWebSearch 是否启用联网搜索 / Enable web search
     * @return 聊天请求参数 / Chat request params
     */
    public static ChatModelRequest buildChatRequestParams(Character character, String userPrompt,
                                                                  User user, AbstractLLMService llmService,
                                                                  boolean enableMcp, boolean enableWebSearch,
                                                                  List<String> imageUrls) {
        // 身份行适用标记缺省 false：注入要求调用方显式选择完整重载并表态
        // （design Assumption「身份行注入仅 agentic 生效路径」），本便捷重载不注入
        // The identity-line applicability flag defaults to false: injection
        // requires a caller to explicitly pick the full overload and opt in
        // (design Assumption: identity line on the agentic-effective path
        // only); this convenience overload never injects
        return buildChatRequestParams(character, character.getUuid(), userPrompt, user, llmService,
                enableMcp, enableWebSearch, imageUrls, false);
    }

    public static ChatModelRequest buildChatRequestParams(Character character, String memoryId,
                                                                  String userPrompt, User user,
                                                                  AbstractLLMService llmService,
                                                                  boolean enableMcp, boolean enableWebSearch,
                                                                  List<String> imageUrls,
                                                                  boolean callerIdentityApplicable) {
        ChatModelRequest.ChatModelRequestBuilder builder = ChatModelRequest.builder();

        //System message（注入当前日期与星期：模型自身感知不到“今天”，缺了这个
        //信息时“今天是星期几”这类问题会触发联网查时间的工具往返，实测多花 ~12s；
        //注入后模型可离线推答，日期类问题不再出工具调用）
        //System message with the current date and weekday injected: models have
        // no built-in sense of "today", so trivial date questions otherwise
        // trigger a web-fetch tool round trip (~12s measured).
        String dateContext = "当前日期：" + LocalDate.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy年MM月dd日"))
                + " " + DayOfWeek.from(LocalDate.now()).getDisplayName(TextStyle.FULL, java.util.Locale.CHINESE);
        //身份行（M2 调用者身份，仅 agentic 生效路径——design.md Assumption 契约）：
        //生效条件 = 调用方显式传入的适用标记 callerIdentityApplicable（聊天侧
        //CharacterChatService 传 agenticEffective = default-agentic-enabled &&
        //角色 is_agentic；工作流 AgentNode 链路 LocalAgentService 恒传 false，该链路
        //零变更）&& 开关 zhimesh.agent.caller-identity-injection-enabled（默认 true）
        //&& 当前对话用户可解析，三者齐备才在 dateContext 之后追加身份行——供模型解析
        //"我/本人"的指代并以该身份办理业务（MCP 写操作"仅限本人"的硬约束在
        //ArgScopeDecorator，这里只解决"模型知道我是谁"）。用户取本方法既有 user 参数
        //（两处调用方均沿 ThreadContext.getCurrentUser() 既有口径填充，工作流线程池上
        //ThreadLocal 不可靠故不做二次回源）；任一条件不满足（非 agentic 回退、
        //AgentNode、开关关、用户 null/姓名空白）不追加任何字符，system message 与
        //注入前逐字节一致——default-agentic-enabled=false 时无论 identity 开关两态
        //全路径均回到改造前口径
        //Identity line (M2 caller identity, agentic-effective path only — the
        //design.md Assumption contract): it takes effect only when the
        //caller-supplied applicability flag callerIdentityApplicable (the chat
        //path in CharacterChatService passes agenticEffective =
        //default-agentic-enabled && the character's is_agentic; the workflow
        //AgentNode path in LocalAgentService always passes false — zero change
        // there) AND the zhimesh.agent.caller-identity-injection-enabled switch
        //(default true) AND a resolvable current chat user all hold; the line
        //is then appended after dateContext so the model can resolve
        //"I/myself" references and act for the user ("self-service only" for
        //MCP writes is enforced by ArgScopeDecorator; this line only gives the
        //model the "who am I" context). The user comes from this method's
        //existing user parameter (both callers populate it along the
        //ThreadContext.getCurrentUser() convention; no re-resolving here — a
        //ThreadLocal is unreliable on workflow pool threads); whenever any
        //condition fails (non-agentic rollback, AgentNode, switch off, null
        //user / blank name) nothing is appended and the system message stays
        //byte-for-byte identical to pre-injection — with
        //default-agentic-enabled=false, every path returns to the pre-change
        //system message regardless of the identity switch
        String systemTail = dateContext;
        if (callerIdentityApplicable && isCallerIdentityInjectionEnabled()
                && null != user && StringUtils.isNotBlank(user.getName())) {
            systemTail = dateContext + "\n" + callerIdentityLine(user.getName());
        }
        if (StringUtils.isNotBlank(character.getAiSystemMessage())) {
            builder.systemMessage(character.getAiSystemMessage() + "\n\n" + systemTail);
        } else {
            builder.systemMessage(systemTail);
        }

        //Memory (for context understanding) — 上下文恒启用（2026-09-24 产品决策：
        //understandContextEnable 开关已下线，列保留不读）；memoryId 为 null 的调用方
        //语义不变（无会话即无记忆接线）
        //Memory (for context understanding) — context is always on (2026-09-24
        //product decision: the understandContextEnable toggle is retired, the
        //column is kept but never read); callers passing a null memoryId keep
        //their semantics (no conversation = no memory wiring)
        builder.memoryId(memoryId);

        //User message
        builder.userMessage(userPrompt);

        //Image URLs (multimodal)
        if (imageUrls != null && !imageUrls.isEmpty()) {
            builder.imageUrls(imageUrls);
        }

        //MCP tools — 生效 id = character.mcp_ids（用户自选存储列）∪ 预设关系运行时解析出的
        //预设配套 MCP（不落存储列、不自动启用）。是否真正创建客户端仍由
        //UserMcpService.createMcpClients 的 adi_user_mcp.is_enable=true 闸门决定：
        //用户须在 MCP 页自行启用后预设工具才生效。
        //MCP tools — effective ids = character.mcp_ids (user-selected stored column)
        //unioned with preset-bound MCPs resolved from the preset relation at runtime
        //(never persisted, never auto-enabled). Client creation is still gated by
        //adi_user_mcp.is_enable=true inside UserMcpService.createMcpClients: preset
        //tools only take effect once the user enables them on the MCP page.
        // enableMcp 参数恒为 true（调用方口径），不能直接作为「工具活跃」依据：
        // 以解析出的生效 mcpIds 是否非空为准（供思考开关判定使用）
        // The enableMcp flag is always true at call sites, so it cannot stand
        // for "tools active": the resolved effective mcpIds decide (consumed by
        // the thinking-switch decision below).
        boolean mcpActive = false;
        if (enableMcp) {
            // 本项目自有 SpringUtil 在无 Spring 上下文（单测）时 getBean 返回 null：
            // 判空退化为「无生效 MCP」，与旧代码「mcpIds 为空即跳过分支」的测试短路语义一致。
            // The project's own SpringUtil returns null from getBean without a Spring
            // context (unit tests): null degrades to "no effective MCPs", matching
            // the legacy branch short-circuit the existing tests were written against.
            CharacterService characterService = SpringUtil.getBean(CharacterService.class);
            List<Long> mcpIds = null == characterService
                    ? Collections.emptyList()
                    : characterService.resolveEffectiveMcpIds(character);
            if (!mcpIds.isEmpty()) {
                mcpActive = true;
                UserMcpService userMcpService = SpringUtil.getBean(UserMcpService.class);
                List<McpClient> mcpClients = userMcpService.createMcpClients(character.getUserId(), mcpIds);
                builder.mcpClients(mcpClients);
            }
        }

        //Thinking — 思考开关跟随模型能力（推理模型=思考），不再读角色 is_enable_thinking；
        //DeepSeek 平台在工具/联网活跃时强制关闭思考（langchain4j #3461，工具优先）；
        //管理端可为「思考可关闭」的推理模型配置默认关思考（adi_ai_model.is_default_close_thinking）
        //Thinking — the switch follows model capability only (reasoner = think);
        //the character's is_enable_thinking column is no longer read. DeepSeek
        //force-disables thinking while tools/web search are active
        //(langchain4j #3461; tools take priority); the admin console may also
        //close thinking by default per closable reasoner model
        //(adi_ai_model.is_default_close_thinking).
        AiModel aiModel = llmService.getAiModel();
        boolean toolsOrWebSearchActive = mcpActive || enableWebSearch || Boolean.TRUE.equals(character.getIsAgentic());
        ModelPlatform platform = llmService.getPlatform();
        Boolean returnThinking = checkIfReturnThinking(aiModel,
                null == platform ? null : platform.getName(), toolsOrWebSearchActive);
        builder.returnThinking(returnThinking);

        //Web search — drop the flag if the resolved model does not support it,
        //so a stale config or capability change cannot cause a confusing LLM error.
        boolean effectiveWebSearch = enableWebSearch;
        if (effectiveWebSearch && !Boolean.TRUE.equals(aiModel.getIsSupportWebSearch())) {
            log.warn("Web search requested but model {}/{} does not support it; ignoring flag",
                    aiModel.getPlatform(), aiModel.getName());
            effectiveWebSearch = false;
        }
        builder.enableWebSearch(effectiveWebSearch);

        return builder.build();
    }

    /**
     * 判断是否返回思考流：模型能力 + 模型级配置判定（2026-09-24 产品决策，前端开关已下线，
     * 角色列 is_enable_thinking 不再读取）。推理模型默认开启思考；DeepSeek 平台在
     * 工具/联网活跃时强制关闭思考——因 langchain4j #3461（partialArguments cannot be null，
     * DeepSeek 思考流与工具调用不兼容），原前端 workaround 是「删工具保思考」，现反转为
     * 后端「保工具关思考」，工具优先且不再改用户数据；管理端可为「思考可关闭」的推理
     * 模型配置默认关思考（adi_ai_model.is_default_close_thinking，迁移 047，默认 false=
     * 行为逐字节现状）——三条件齐（reasoner && is_thinking_closable &&
     * is_default_close_thinking）才关思考，is_thinking_closable=false 的模型（如
     * nemotron）不会被误关；DeepSeek 强制关特例先于该判定，语义不受影响。非推理模型
     * 返回 null（不显式表态，走请求默认）。
     * <p>
     * Decide whether to return the thinking stream: a model-capability plus
     * model-level-config decision (2026-09-24 product decision; the frontend
     * toggle is gone and the character's is_enable_thinking column is no
     * longer read). Reasoner models think by default; on the DeepSeek platform
     * with tools or web search active, thinking is force-disabled — langchain4j
     * #3461 (partialArguments cannot be null) makes the DeepSeek thinking
     * stream incompatible with tool calls. The old frontend workaround dropped
     * tools to keep thinking; the backend now inverts it to keeping tools and
     * disabling thinking, never mutating user data. Additionally the admin
     * console may close thinking by default per closable reasoner model
     * (adi_ai_model.is_default_close_thinking, migration 047; default false
     * keeps behavior byte-identical) — thinking is closed only when all three
     * conditions hold (reasoner && is_thinking_closable &&
     * is_default_close_thinking), so models with is_thinking_closable=false
     * (e.g. nemotron) are never mis-closed; the DeepSeek force-off special
     * case is evaluated before this rule and keeps its semantics untouched.
     * Non-reasoner models return null (no explicit opinion; the request
     * default applies).
     *
     * @param aiModel                模型 / AI model
     * @param platformName           模型平台名（ZhiMeshConstant.ModelPlatform 口径）/ Platform name (per ZhiMeshConstant.ModelPlatform)
     * @param toolsOrWebSearchActive 工具或联网是否活跃 / Whether tools or web search are active
     * @return null=非推理模型不表态；true=返回思考流；false=关闭思考流
     *         null = non-reasoner, no opinion; true = return thinking; false = suppress thinking
     */
    public static Boolean checkIfReturnThinking(AiModel aiModel, String platformName, boolean toolsOrWebSearchActive) {
        if (!Boolean.TRUE.equals(aiModel.getIsReasoner())) {
            return null;
        }
        if (ZhiMeshConstant.ModelPlatform.DEEPSEEK.equals(platformName) && toolsOrWebSearchActive) {
            return false;
        }
        if (Boolean.TRUE.equals(aiModel.getIsThinkingClosable())
                && Boolean.TRUE.equals(aiModel.getIsDefaultCloseThinking())) {
            return false;
        }
        return true;
    }

    /**
     * 身份行文案（逐字约定，eval 剧本与前端断言锚点，改动需同步 design.md）：
     * 「当前对话用户：{name}。以该身份理解"我/本人"的指代；为其办理业务时以其姓名
     * 填写员工姓名类参数。」
     * <p>
     * The identity-line wording (a verbatim contract and the anchor for eval
     * scenarios and frontend assertions; changes must sync design.md):
     * "Current chat user: {name}. Interpret 'I/myself' references as this
     * identity; when handling business for them, fill employee-name-like
     * arguments with this name."
     */
    private static String callerIdentityLine(String name) {
        return "当前对话用户：" + name + "。以该身份理解\"我/本人\"的指代；为其办理业务时以其姓名填写员工姓名类参数。";
    }

    /**
     * 读取身份注入开关（zhimesh.agent.caller-identity-injection-enabled，默认 true）：
     * 容器或配置不可用时回退默认值，沿 ToolRoundExecutor.resolveAgentSettings 的
     * 「解析失败用默认」口径——配置读取异常绝不阻断聊天装配
     * <p>
     * Read the identity-injection switch
     * (zhimesh.agent.caller-identity-injection-enabled, default true): an
     * unavailable container or properties bean falls back to the declared
     * default, following ToolRoundExecutor.resolveAgentSettings's
     * defaults-on-resolution-failure convention — a config-read failure never
     * blocks chat assembly.
     */
    private static boolean isCallerIdentityInjectionEnabled() {
        try {
            ZhiMeshProperties properties = SpringUtil.getBean(ZhiMeshProperties.class);
            return null == properties || null == properties.getAgent()
                    || properties.getAgent().isCallerIdentityInjectionEnabled();
        } catch (Exception e) {
            log.debug("ZhiMeshProperties unavailable, using the default caller-identity injection setting", e);
            return true;
        }
    }
}
