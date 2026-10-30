package com.pppp.zhimesh.common.languagemodel;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.cosntant.ZhiMeshConstant;
import com.pppp.zhimesh.common.entity.AiModel;
import com.pppp.zhimesh.common.entity.ModelPlatform;
import com.pppp.zhimesh.common.entity.User;
import com.pppp.zhimesh.common.enums.ErrorEnum;
import com.pppp.zhimesh.common.enums.PendingCheckpointKind;
import com.pppp.zhimesh.common.exception.BaseException;
import com.pppp.zhimesh.common.helper.SseManager;
import com.pppp.zhimesh.common.helper.TtsModelContext;
import com.pppp.zhimesh.common.interfaces.TriConsumer;
import com.pppp.zhimesh.common.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.languagemodel.data.LLMException;
import com.pppp.zhimesh.common.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.languagemodel.tool.ApprovalRequiredDecorator;
import com.pppp.zhimesh.common.languagemodel.tool.ArgScopeDecorator;
import com.pppp.zhimesh.common.languagemodel.tool.DataQueryFastPath;
import com.pppp.zhimesh.common.languagemodel.tool.McpToolExecutor;
import com.pppp.zhimesh.common.languagemodel.tool.RunWorkflowTool;
import com.pppp.zhimesh.common.languagemodel.tool.SuspensionSignal;
import com.pppp.zhimesh.common.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.vo.ToolCallTrace;
import com.pppp.zhimesh.common.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.memory.shortterm.ShortTermMemoryTokenBudget;
import com.pppp.zhimesh.common.memory.shortterm.ShortTermMemoryWindow;
import com.pppp.zhimesh.common.rag.TokenEstimatorFactory;
import com.pppp.zhimesh.common.rag.TokenEstimatorThreadLocal;
import com.pppp.zhimesh.common.service.ModelHealthService;
import com.pppp.zhimesh.common.util.*;
import com.pppp.zhimesh.common.vo.*;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.*;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.memory.chat.TokenWindowChatMemory;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.request.DefaultChatRequestParameters;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.ChatResponseMetadata;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.output.TokenUsage;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static com.pppp.zhimesh.common.cosntant.ZhiMeshConstant.CustomChatRequestParameterKeys.ENABLE_WEB_SEARCH;
import static com.pppp.zhimesh.common.cosntant.ZhiMeshConstant.CustomChatRequestParameterKeys.ENABLE_THINKING;
import static com.pppp.zhimesh.common.cosntant.ZhiMeshConstant.LLM_MAX_INPUT_TOKENS_DEFAULT;
import static com.pppp.zhimesh.common.cosntant.ZhiMeshConstant.RESPONSE_FORMAT_TYPE_JSON_OBJECT;
import static com.pppp.zhimesh.common.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.common.enums.ErrorEnum.B_LLM_SERVICE_DISABLED;

@Slf4j
public abstract class AbstractLLMService extends CommonModelService {

    protected StringRedisTemplate stringRedisTemplate;

    //User#uuid => ttsJobInfo
    private final Cache<String, TtsJobInfo> ttsJobCache;

    /**
     * 工具循环的单轮执行层：一轮请求解析/协作分派/熔断/护栏/轨迹都收敛在
     * {@link ToolRoundExecutor}，流式与阻塞两条循环只保留骨架（深度递归、轮数
     * 上限收尾、挂起检查点合成）
     * <p>
     * The per-round execution layer of the tool loop: request parsing,
     * collaborative dispatch, the breaker, guardrails, and traces all live in
     * {@link ToolRoundExecutor}; the streaming and blocking loops keep only
     * the skeleton (depth recursion, iteration-cap wrap-up, suspension
     * checkpoint synthesis).
     */
    private final ToolRoundExecutor toolRoundExecutor = new ToolRoundExecutor();

    /**
     * 工具循环达上限后注入的收尾指令：告知模型不得再调用工具，必须基于已获取的
     * 信息直接作答（design 验收标准 3 的优雅收尾）
     * <p>
     * Wrap-up instruction injected once the tool loop hits its cap: the model
     * must stop calling tools and answer directly from what it already gathered
     * (the graceful exhaustion of design acceptance criterion 3).
     */
    static final String TOOL_LIMIT_REACHED_INSTRUCTION =
            "[系统提示] 工具调用次数已达上限，请不要再调用任何工具，直接基于以上已获取的信息生成最终回答。";

    /**
     * 构造与 original 参数等价但不携带任何工具规格的 ChatRequestParameters。
     * LC4J 的 {@code overrideWith} 对"空集合"按未设置处理（探针实测空 list 不会
     * 覆盖已有工具），因此这里显式逐字段拷贝、唯独不设 toolSpecifications。
     * <p>
     * Build a ChatRequestParameters equivalent to {@code original} but carrying no
     * tool specifications. LC4J's {@code overrideWith} treats an empty collection
     * as unset (probed: an empty list does not override existing tools), so every
     * field is copied explicitly except toolSpecifications.
     */
    static ChatRequestParameters withoutToolSpecifications(ChatRequestParameters original) {
        if (null == original) {
            return null;
        }
        return ChatRequestParameters.builder()
                .modelName(original.modelName())
                .temperature(original.temperature())
                .topP(original.topP())
                .topK(original.topK())
                .frequencyPenalty(original.frequencyPenalty())
                .presencePenalty(original.presencePenalty())
                .maxOutputTokens(original.maxOutputTokens())
                .stopSequences(original.stopSequences())
                .responseFormat(original.responseFormat())
                .build();
    }

    /**
     * 循环截断在前端步骤条上的标注事件名：非真实工具，仅用于向用户标明本轮被上限截断
     * <p>
     * Event name marking loop truncation on the frontend step bar: not a real
     * tool, it only tells the user the round was cut short by the cap.
     */
    static final String TOOL_LIMIT_MARKER_NAME = "loop_limit_reached";

    /**
     * 挂起次数达上限（zhimesh.agent.max-suspensions）时回给模型的引导文本：不挂起，
     * 模型基于已有信息直接作答（无限追问防护）
     * <p>
     * Guidance text returned to the model once the suspension cap
     * (zhimesh.agent.max-suspensions) is hit: no further suspension, the model
     * answers directly from what it already gathered (infinite-asking guard).
     */
    public static final String SUSPENSION_LIMIT_REACHED_TEXT = "已达追问上限，请基于已有信息直接回答";

    /**
     * 本请求未接线挂起回调（无 ToolContext.suspensionSink，如 blocking 路径误注册协作类
     * 工具）时回给模型的引导文本
     * <p>
     * Guidance text for the model when this request has no suspension sink
     * wired on ToolContext (e.g. a collaborative tool mistakenly registered on
     * the blocking path).
     */
    public static final String SUSPENSION_UNSUPPORTED_TEXT = "当前会话不支持挂起提问，请基于已有信息直接回答";

    /**
     * 实际工具清单行模板（%s = 本请求装配工具名中段：单类工具为逗号分隔平铺，
     * 内置与 MCP 并存时按 {@link #toolManifestNames} 分组标注；空装配填
     * {@link #TOOL_MANIFEST_EMPTY}）：agentic 生效路径在 system message 末尾追加恰
     * 一行，告知模型真实可用的工具——角色提示词【能力清单】是静态文案，用户未启用
     * MCP 时被点名的工具并未装配，模型据此幻觉调用并重试到轮数上限（2026-10-30
     * 生产实测同一请求 229.8s）。逐字契约：文本变更需同步更新锁定它的
     * AbstractLLMServiceToolManifestTest
     * <p>
     * Line template of the actually-assembled tool manifest (%s = this
     * request's wired tool-name segment: flat comma-separated names with a
     * single kind present, or the labeled grouping of
     * {@link #toolManifestNames} when builtin and MCP tools coexist; an
     * empty assembly fills {@link #TOOL_MANIFEST_EMPTY}): exactly one line
     * appended to the end of the agentic system message, telling the model
     * which tools are really available — the prompt's capability list is
     * static copy, and when the user has not enabled MCP the named tools are
     * not wired, from which the model hallucinated calls and retried them up
     * to the iteration cap (229.8s measured on one production request,
     * 2026-10-30). Verbatim contract: changing the text requires updating
     * AbstractLLMServiceToolManifestTest, which locks it.
     */
    static final String TOOL_MANIFEST_LINE_TEMPLATE =
            "当前实际可用工具：%s；未列出的工具不可用，不要尝试调用。";

    /**
     * 清单行空装配占位：agentic 生效但本请求装配 0 个工具时也必须显式注入「无」
     * 而不是跳过（跳过会让静态【能力清单】继续误导模型），与 229.8s 事故形态直接
     * 对应
     * <p>
     * The manifest line's empty-assembly placeholder: with agentic effective
     * but zero tools wired for the request, the line must still be injected
     * reading "none" rather than skipped (skipping would leave the static
     * capability list misleading the model) — the exact shape of the 229.8s
     * incident.
     */
    static final String TOOL_MANIFEST_EMPTY = "无";

    /**
     * adi_agent_pending_checkpoint.pending_request_id 的列宽上限：落库前截断（044 迁移
     * varchar(128)；正常 provider 的请求 id 远短于此）
     * <p>
     * Column width of adi_agent_pending_checkpoint.pending_request_id:
     * truncated before persistence (migration 044, varchar(128); normal
     * provider request ids are far shorter).
     */
    static final int PENDING_REQUEST_ID_MAX_CHARS = 128;

    @Getter
    private final TtsSetting ttsSetting;

    protected AbstractLLMService(AiModel aiModel, ModelPlatform modelPlatform) {
        super(aiModel, modelPlatform);

        initMaxInputTokens();
        ttsSetting = JsonUtil.fromJson(LocalCache.CONFIGS.get(ZhiMeshConstant.SysConfigKey.TTS_SETTING), TtsSetting.class);
        if (null == ttsSetting) {
            log.error("TTS configuration not found, please check adi_sys_config for tts_setting entry");
            throw new BaseException(ErrorEnum.B_TTS_SETTING_NOT_FOUND);
        }

        ttsJobCache = CacheBuilder.newBuilder().expireAfterWrite(10, TimeUnit.MINUTES).build();
    }

    private void initMaxInputTokens() {
        if (this.aiModel.getMaxInputTokens() < 1) {
            this.aiModel.setMaxInputTokens(LLM_MAX_INPUT_TOKENS_DEFAULT);
        }
    }

    public StringRedisTemplate getStringRedisTemplate() {
        if (null == this.stringRedisTemplate) {
            this.stringRedisTemplate = SpringUtil.getBean(StringRedisTemplate.class);
        }
        return this.stringRedisTemplate;
    }

    public AbstractLLMService setProxyAddress(InetSocketAddress proxyAddress) {
        this.proxyAddress = proxyAddress;
        return this;
    }

    /**
     * 检测该service是否可用（不可用的情况通常是没有配置key）
     * Check if this service is enabled (usually disabled when API key is not configured)
     *
     * @return
     */
    public abstract boolean isEnabled();

    /** Whether this provider adapter actually forwards the web-search flag. */
    public boolean supportsWebSearch() {
        return false;
    }

    protected boolean checkBeforeChat(SseAskParam params) {
        return true;
    }

    public ChatModel buildChatLLM(ChatModelBuilderProperties properties) {
        ChatModelBuilderProperties tmpProperties = properties;
        if (null == properties) {
            tmpProperties = new ChatModelBuilderProperties();
            tmpProperties.setTemperature(0.7);
            log.info("llmBuilderProperties is null, set default temperature:{}", tmpProperties.getTemperature());
        }
        if (null == tmpProperties.getTemperature() || tmpProperties.getTemperature() <= 0 || tmpProperties.getTemperature() > 1) {
            tmpProperties.setTemperature(0.7);
            log.info("llmBuilderProperties temperature is invalid, set default temperature:{}", tmpProperties.getTemperature());
        }
        return doBuildChatModel(tmpProperties);
    }

    /**
     * Record a user-facing LLM invocation failure so that the model can be
     * marked UNHEALTHY after consecutive failures.
     */
    private void recordInvocationFailure(Throwable error) {
        try {
            ModelHealthService healthService = SpringUtil.getBean(ModelHealthService.class);
            String reason = error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
            healthService.recordFailure(platform.getName(), aiModel.getName(), reason);
        } catch (Exception ignored) {
            // ModelHealthService may not be available (e.g. during startup)
        }
    }

    /**
     * Clear stale health failures as soon as a real invocation succeeds.
     */
    private void recordInvocationSuccess() {
        try {
            SpringUtil.getBean(ModelHealthService.class).recordSuccess(platform.getName(), aiModel.getName());
        } catch (Exception ignored) {
            // ModelHealthService may not be available (e.g. during startup)
        }
    }

    protected abstract ChatModel doBuildChatModel(ChatModelBuilderProperties properties);

    public abstract StreamingChatModel buildStreamingChatModel(ChatModelBuilderProperties properties);

    protected abstract LLMException parseError(Object error);

    public abstract TokenCountEstimator getTokenEstimator();

    /**
     * 普通聊天，将原始的用户问题及历史消息发送给AI
     * Normal chat, send raw user question and history messages to AI
     *
     * @param params   请求参数 / Request parameters
     * @param consumer 响应结果回调 / Response result callback
     */
    public void streamingChat(SseAskParam params, TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta> consumer) {
        if (!isEnabled()) {
            log.error("llm service is disabled");
            throw new BaseException(B_LLM_SERVICE_DISABLED);
        }
        if (!checkBeforeChat(params)) {
            log.error("Chat parameter validation failed");
            throw new BaseException(A_PARAMS_ERROR);
        }
        ChatModelRequest httpRequestParams = params.getHttpRequestParams();
        ChatModelBuilderProperties modelProperties = params.getModelProperties();
        log.info("sseChat,messageId:{}", httpRequestParams.getMemoryId());

        Map<String, ToolExecutor> requestTools = discoverRequestTools(httpRequestParams);
        // 工具发现之后、请求消费之前注入实际工具清单行（此时清单才真实；开关关/
        // 非 agentic 装配时原样返回，见 injectToolManifest 的逐字节契约）
        // Inject the actually-assembled tool manifest line after tool
        // discovery and before the request is consumed (only now is the
        // manifest real; switch off / non-agentic assembly returns the
        // request untouched — see injectToolManifest's byte contract)
        ChatRequest chatRequest = injectToolManifest(httpRequestParams, requestTools,
                createChatRequest(httpRequestParams, toolSpecifications(requestTools)));
        StreamingChatModel streamingChatModel = buildStreamingChatModel(modelProperties);
        InnerStreamChatParam innerStreamChatParam = InnerStreamChatParam.builder()
                .uuid(params.getUuid())
                .user(params.getUser())
                .streamingChatModel(streamingChatModel)
                .chatRequest(chatRequest)
                .sseUuid(params.getSseUuid())
                .mcpClients(httpRequestParams.getMcpClients())
                .toolExecutorMap(requestTools)
                // 聊天入口带入的请求级上下文优先（检索接线/轨迹收集贯通工具循环）；为空时自建，存量调用方零变化
                // A request context passed in by the chat entry wins (retrieval wiring
                // / trace collectors flow through the loop); build one when absent so
                // existing callers are unaffected
                .toolContext(null != params.getToolContext()
                        ? params.getToolContext()
                        : createToolContext(params.getUser(), httpRequestParams))
                .answerContentType(params.getAnswerContentType())
                // 挂起恢复轮从检查点继承的工具迭代深度起步（跨挂起累计总迭代数）；
                // 普通请求该值为空，从 0 开始，行为不变
                // A resumed round starts the tool-loop depth inherited from its
                // checkpoint (total iterations accumulate across suspensions);
                // ordinary requests leave it null and start at 0, unchanged
                .toolCallDepth(null != httpRequestParams.getResumedToolCallDepth()
                        && httpRequestParams.getResumedToolCallDepth() > 0
                        ? httpRequestParams.getResumedToolCallDepth() : 0)
                .consumer(consumer)
                .build();
        // C data_query 快路径（T3）：分流在工具发现/清单注入之后、工具循环之前——
        // 命中「查本人假期余额」一类高置信只读问答时跳过模型决策轮，服务端以
        // @caller 直通执行白名单只读工具并把结果注入消息链，首轮 LLM 调用即作答
        // 轮（2~3 轮压到 1 轮）；未命中/工具未装配/执行失败/恢复轮/开关关时原样
        // 进入正常循环，行为与现状逐字节一致
        // C data_query fast path (T3): the diversion sits after tool discovery
        // and manifest injection, before the tool loop — a hit on the
        // high-confidence read-only "check my own leave balance" family skips
        // the model's decision round: the server directly executes the
        // whitelisted read-only tool as @caller and injects the result into
        // the message chain, so the first LLM call is already the answer round
        // (2-3 rounds compressed to 1); a miss / tool not wired / execution
        // failure / a resumed round / switch off enters the normal loop
        // untouched, byte-for-byte as before
        applyDataQueryFastPath(innerStreamChatParam, httpRequestParams, requestTools);
        try {

//Day
            //如果系统设置的语音合成器类型是后端合成，并且当前聊天设置的返回内容是音频，则初始化tts任务并注册回调函数
            // If the system TTS synthesizer is server-side and the current chat is set to return audio, initialize TTS job and register callback
            // [语音功能已停用] 如需启用语音输出(TTS)，请取消下面 if 块的注释
            /*
            if (TtsUtil.needTts(ttsSetting, params.getAnswerContentType())) {
                String ttsJobId = UuidUtil.createShort();
                TtsJobInfo jobInfo = new TtsJobInfo();
                TtsModelContext ttsModelContext = new TtsModelContext();
                jobInfo.setJobId(ttsJobId);
                jobInfo.setTtsModelContext(ttsModelContext);
                ttsJobCache.put(params.getUser().getUuid(), jobInfo);
                ttsModelContext.startTtsJob(ttsJobId, params.getVoice(), (ByteBuffer audioFrame) -> {
                    byte[] frameBytes = new byte[audioFrame.remaining()];
                    audioFrame.get(frameBytes);
                    String base64Audio = Base64.getEncoder().encodeToString(frameBytes);
                    SseManager.sendAudio(params.getSseUuid(), base64Audio);
                }, jobInfo::setFilePath, (String errorMsg) -> log.error("tts error: {}", errorMsg));
            }
            */

            //不管是不是需要返回音频文件，都需要innerStreamingChat()
            // Regardless of whether an audio file needs to be returned, innerStreamingChat() is always needed
            innerStreamingChat(innerStreamChatParam);
        } catch (Exception e) {
            // [语音功能已停用] 如需启用语音输出(TTS)，请取消下面一行的注释
            // ttsJobCache.invalidate(params.getUser().getUuid());
            if (params.getHttpRequestParams() != null) {
                closeMcpClients(params.getHttpRequestParams().getMcpClients());
            }
            throw e;
        }

    }

    /**
     * C data_query 快路径分流（v1）：规则命中（{@link DataQueryFastPath}，金标准
     * 样本「帮我看看还有几天年假？」）且装配前提全满足时，合成
     * {@code AiMessage(toolExecutionRequests=[req])} 交 {@link ToolRoundExecutor}
     * 执行（超时/截断/护栏/轨迹/SSE 步骤条全复用——工具轨迹里恰 1 次白名单工具），
     * 把「请求消息链 + 合成 AiMessage + 结果消息」设为本次请求消息链——首轮 LLM
     * 调用看到的已是工具结果，自然成为作答轮；工具规格原样保留，模型若仍发起
     * 工具请求则由正常循环续跑（快路径只省轮数，不改循环语义）
     * <p>
     * 装配前提（任一不满足即原样回退正常循环，行为逐字节现状）：
     * <ul>
     *   <li>开关 zhimesh.agent.data-query-fastpath-enabled（默认 true）；</li>
     *   <li>非挂起恢复轮（resumedMessages 非空或 resumedToolCallDepth&gt;0——恢复
     *       轮消息链来自检查点快照，直通会破坏配对）；</li>
     *   <li>规则命中且工具在只读白名单内（写入类永不进入，硬编码非配置）；</li>
     *   <li>目标工具确实已装配（executor map 含该名；未装配时 T2 清单行已告知
     *       模型无此工具、T1 兜住幻觉重试）且非协作类（审批门/ask_user 挂起语义
     *       快路径不支持）；</li>
     *   <li>@caller 可解析（与 ArgScopeDecorator 同源口径：本请求生效的
     *       ToolContext.user.name——即参数域装饰器稍后校验时读到的同一对象）。</li>
     * </ul>
     * 工具执行失败（异常/熔断）或执行机器抛出意外异常时同样回退：消息链不动、深度
     * 不加（已发出的 SSE 步骤事件与轨迹行是真实尝试记录，保留；失败计数保留，后续
     * 循环按既有熔断口径续算）。快路径注入成功时深度 +1（真实消耗一轮迭代预算，
     * 与循环内每个工具轮同口径）。作答轮 system message 仍是 injectToolManifest
     * 的产物（含清单行），无追加改写。仅流式入口接线（blocking 路径不动）。
     * <p>
     * The C data_query fast-path diversion (v1): when the rule hits
     * ({@link DataQueryFastPath}, golden sample "帮我看看还有几天年假？") and
     * every assembly precondition holds, an {@code AiMessage(toolExecution
     * Requests=[req])} is synthesized and executed via {@link ToolRoundExecutor}
     * (timeout/truncation/guardrails/traces/SSE step bar all reused — exactly
     * one whitelisted-tool call in the trace), and "request messages +
     * synthesized AiMessage + result messages" becomes this request's message
     * chain — the first LLM call already sees the tool result and naturally
     * becomes the answer round; tool specifications stay on, and should the
     * model still issue tool requests the normal loop continues (the fast path
     * only saves rounds, it never redefines the loop).
     * <p>
     * Assembly preconditions (any miss falls straight back to the normal loop,
     * byte-for-byte the status quo):
     * <ul>
     *   <li>the zhimesh.agent.data-query-fastpath-enabled switch (default
     *       true);</li>
     *   <li>not a resumed round (resumedMessages non-null or
     *       resumedToolCallDepth &gt; 0 — a resumed round's chain comes from the
     *       checkpoint snapshot and direct execution would break pairing);</li>
     *   <li>the rule hits and the tool is on the read-only whitelist
     *       (write-shaped tools never enter; hardcoded, not configuration);</li>
     *   <li>the target tool is actually wired (the executor map contains the
     *       name; when not wired the T2 manifest line has already told the
     *       model so and T1 catches hallucinated retries) and non-collaborative
     *       (approval-gate / ask_user suspension semantics are not supported
     *       here);</li>
     *   <li>@caller resolvable (the same convention as ArgScopeDecorator: the
     *       effective ToolContext.user.name of this request — the very object
     *       the argument-scope decorator reads when validating later).</li>
     * </ul>
     * Tool execution failure (exception / breaker) or an unexpected error of
     * the machinery itself also falls back: the message chain and depth stay
     * untouched (SSE step events and trace rows already emitted record a real
     * attempt and are kept; failure counts are kept so the subsequent loop
     * continues under the existing breaker convention). On a successful
     * injection the depth is +1 (one iteration of the budget genuinely
     * consumed, same convention as every in-loop tool round). The answer
     * round's system message remains injectToolManifest's product (manifest
     * line included), with no extra rewrite. Wired on the streaming entry
     * only (the blocking path is untouched).
     */
    private void applyDataQueryFastPath(InnerStreamChatParam innerStreamChatParam,
                                        ChatModelRequest httpRequestParams,
                                        Map<String, ToolExecutor> requestTools) {
        if (!toolRoundExecutor.resolveAgentSettings().isDataQueryFastpathEnabled()
                || null != httpRequestParams.getResumedMessages()
                || (null != httpRequestParams.getResumedToolCallDepth()
                && httpRequestParams.getResumedToolCallDepth() > 0)) {
            return;
        }
        // 匹配原始问句：检索/记忆增强只改写 userMessage，shortTermMemoryUserMessage
        // 才是用户原话（未设的调用方回退 userMessage）
        // Match the raw question: retrieval/memory augmentation rewrites only
        // userMessage, shortTermMemoryUserMessage holds the user's original
        // words (callers that never set it fall back to userMessage)
        String rawQuestion = StringUtils.isNotBlank(httpRequestParams.getShortTermMemoryUserMessage())
                ? httpRequestParams.getShortTermMemoryUserMessage()
                : httpRequestParams.getUserMessage();
        DataQueryFastPath.FastPathPlan plan = DataQueryFastPath.match(rawQuestion);
        if (null == plan || !DataQueryFastPath.isWhitelistedTool(plan.toolName())) {
            return;
        }
        ToolExecutor executor = requestTools.get(plan.toolName());
        if (null == executor || executor.isCollaborative()) {
            return;
        }
        ToolContext toolContext = innerStreamChatParam.getToolContext();
        String arguments = DataQueryFastPath.resolveArguments(plan, resolveFastPathCaller(toolContext));
        if (StringUtils.isBlank(arguments)) {
            return;
        }
        ToolExecutionRequest request = ToolExecutionRequest.builder()
                .id("fastpath_" + UuidUtil.createShort())
                .name(plan.toolName())
                .arguments(arguments)
                .build();
        // 轨迹水位：执行后只看本次新增的行，判断快路径这一轮是否真正成功
        // Trace watermark: judge whether this fast-path round really succeeded
        // by looking only at the rows appended by this execution
        List<ToolCallTrace> traces = null != toolContext ? toolContext.getToolTraces() : null;
        int traceMark = null != traces ? traces.size() : -1;
        try {
            ToolRoundExecutor.ToolRoundOutcome toolRound = toolRoundExecutor.executeToolRound(
                    AiMessage.aiMessage(List.of(request)), requestTools, toolContext,
                    innerStreamChatParam.getSseUuid());
            if (null != toolContext && null != toolContext.getSuspensionSignal()) {
                // 防御：非协作执行器不应产生挂起信号；一旦发生，清掉信号再回退正常
                // 循环（残留信号会被循环的挂起检查误判成真实挂起；本方法不落检查点）
                // Defense: a non-collaborative executor should never raise a
                // suspension signal; should it happen, clear the signal before
                // falling back to the normal loop (a leftover signal would be
                // misread as a real suspension by the loop's check; this
                // method persists no checkpoint)
                toolContext.setSuspensionSignal(null);
                log.warn("data_query fast path saw an unexpected suspension signal, falling back to the normal loop, toolName:{}",
                        plan.toolName());
                return;
            }
            if (!fastPathRoundSucceeded(traces, traceMark, plan.toolName())) {
                // 工具失败（异常/熔断/装饰器拒绝后未放行）：不注入失败结果，回退正常
                // 循环；已发出的 SSE 步骤事件与轨迹行是真实尝试记录，保留
                // Tool failure (exception / breaker / decorator rejection that
                // never let the real call through): inject nothing and fall
                // back to the normal loop; SSE step events and trace rows
                // already emitted record a real attempt and are kept
                log.warn("data_query fast path tool execution failed, falling back to the normal loop, toolName:{}",
                        plan.toolName());
                return;
            }
            List<ChatMessage> messages = new ArrayList<>(innerStreamChatParam.getChatRequest().messages());
            messages.add(AiMessage.aiMessage(toolRound.parsedRequests()));
            messages.addAll(toolRound.resultMessages());
            innerStreamChatParam.setChatRequest(ChatRequest.builder()
                    .messages(messages)
                    .parameters(innerStreamChatParam.getChatRequest().parameters())
                    .build());
            // 快路径这一轮真实消耗了迭代预算：深度+1，与循环内每个工具轮同口径
            // This fast-path round genuinely consumes one iteration of the
            // budget: depth +1, the same convention as every in-loop round
            innerStreamChatParam.setToolCallDepth(innerStreamChatParam.getToolCallDepth() + 1);
            log.info("data_query fast path applied, toolName:{}, toolCallDepth:{}",
                    plan.toolName(), innerStreamChatParam.getToolCallDepth());
        } catch (Exception e) {
            // 执行机器本身的意外异常：回退正常循环，不向调用方传播
            // Unexpected error of the machinery itself: fall back to the
            // normal loop without propagating to the caller
            log.warn("data_query fast path execution error, falling back to the normal loop, toolName:{}",
                    plan.toolName(), e);
        }
    }

    /**
     * 快路径工具轮是否真正成功：本次执行新增的轨迹中该工具恰有 success=true 即成功
     * （参数域装饰器自记的 success=false 拒绝行与执行层 success=true 行并存时按执行
     * 层口径放行——拒绝文本回喂模型正是正常循环的行为）；无轨迹通道（traces 为
     * null，理论上流式路径恒有）时无法判定，按成功放行，保持循环内「照常喂回」口径
     * <p>
     * Whether the fast-path tool round really succeeded: among the traces
     * appended by this execution, one success=true row for the tool means
     * success (when the argument-scope decorator's own success=false rejection
     * row coexists with the executor-level success=true row, the executor
     * level wins — feeding the rejection text back to the model is exactly
     * what the normal loop does); with no trace channel (traces null, which
     * the streaming path in practice never has) success cannot be judged, so
     * it is let through, keeping the loop's ordinary feed-back convention.
     */
    private static boolean fastPathRoundSucceeded(List<ToolCallTrace> traces, int traceMark, String toolName) {
        if (null == traces) {
            return true;
        }
        for (int i = traceMark; i < traces.size(); i++) {
            ToolCallTrace trace = traces.get(i);
            if (toolName.equals(trace.getToolName()) && trace.isSuccess()) {
                return true;
            }
        }
        return false;
    }

    /**
     * @caller 取值（与 ArgScopeDecorator.resolveCaller 同源口径）：本请求生效的
     * ToolContext.user.name——即参数域装饰器稍后校验时读到的同一个对象；user
     * 缺失或姓名空白视为不可解析（快路径回退正常循环）
     * <p>
     * The @caller value (the same convention as
     * ArgScopeDecorator.resolveCaller): the effective ToolContext.user.name of
     * this request — the very object the argument-scope decorator reads when
     * validating later; a missing user or blank name counts as unresolvable
     * (the fast path falls back to the normal loop).
     */
    private static String resolveFastPathCaller(ToolContext toolContext) {
        User user = null != toolContext ? toolContext.getUser() : null;
        return null != user && StringUtils.isNotBlank(user.getName()) ? user.getName() : null;
    }

    /**
     * 内部流式聊天方法，处理工具调用等复杂逻辑
     * Internal streaming chat method, handling complex logic such as tool calls
     *
     * @param params 参数对象，包含流式聊天所需的所有信息 / Parameter object containing all info needed for streaming chat
     */
    private void innerStreamingChat(InnerStreamChatParam params) {
        int maxToolIterations = toolRoundExecutor.resolveAgentSettings().getMaxToolIterations();
        if (params.getToolCallDepth() >= maxToolIterations && !params.isToollessFinalRound()) {
            // 达到迭代上限的优雅收尾：剥掉工具规格并追加指令，让模型基于已获取的信息
            // 直接作答，而不是立刻向客户端发 [ERROR]；前端步骤条同时收到截断标注事件
            // Graceful exhaustion at the iteration cap: strip tool specifications and
            // append an instruction so the model answers directly from what it already
            // gathered instead of an immediate client-facing [ERROR]; the frontend step
            // bar receives a truncation-marker event alongside
            log.warn("Tool call depth reached {} — forcing one tool-less wrap-up round", maxToolIterations);
            SseManager.sendToolCall(params.getSseUuid(), TOOL_LIMIT_MARKER_NAME, 0L, false, null,
                    "已达到工具调用上限，基于已获取的信息直接作答");
            // 截断标注同步落进轨迹：META 合并与历史回放（character_message_tool_call）
            // 都要能看到本轮被上限截断，否则刷新后前端步骤条丢失这条标注；
            // 无 ToolContext 的入口只走 SSE，不影响收尾
            // Record the truncation marker as a trace too: META merge and history
            // replay (character_message_tool_call) must both show the round was cut
            // short by the cap, or the frontend step bar loses the marker after a
            // refresh; entries without a ToolContext keep the SSE event only
            ToolContext markerContext = params.getToolContext();
            if (null != markerContext && null != markerContext.getToolTraces()) {
                List<ToolCallTrace> traces = markerContext.getToolTraces();
                traces.add(ToolCallTrace.builder()
                        .seq(traces.size())
                        .toolName(TOOL_LIMIT_MARKER_NAME)
                        .resultSummary("已达到工具调用上限，基于已获取的信息直接作答")
                        .durationMs(0L)
                        .success(false)
                        .build());
            }
            ChatRequest current = params.getChatRequest();
            List<ChatMessage> wrapUpMessages = new ArrayList<>(current.messages());
            wrapUpMessages.add(UserMessage.from(TOOL_LIMIT_REACHED_INSTRUCTION));
            params.setChatRequest(ChatRequest.builder()
                    .messages(wrapUpMessages)
                    .parameters(withoutToolSpecifications(current.parameters()))
                    .build());
            params.setToollessFinalRound(true);
            innerStreamingChat(params);
            return;
        }
        Map<String, ToolExecutor> toolExecutorMap = params.getToolExecutorMap();
        params.getStreamingChatModel().chat(params.getChatRequest(), new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
                SseManager.parseAndSendPartialMsg(params.getSseUuid(), partialResponse);
                // [语音功能已停用] 如需启用语音输出(TTS)，请取消下面一行的注释
                // ttsOnPartialMessage(params, partialResponse);
            }

            @Override
            public void onPartialThinking(PartialThinking partialThinking) {
                SseManager.sendThinking(params.getSseUuid(), partialThinking.text());
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                AiMessage responseAiMessage = response.aiMessage();
                if (responseAiMessage.hasToolExecutionRequests()) {
                    if (params.isToollessFinalRound()) {
                        // 收尾轮（请求已无工具规格）仍产生工具请求：提供商级异常，按错误终止，绝不无限循环
                        // The wrap-up round (whose request carries no tool specs)
                        // still produced tool requests: a provider-level anomaly,
                        // terminate as an error and never loop
                        log.error("Tool-less wrap-up round still requested tools, terminating execution");
                        SseManager.errorAndShutdown(
                                new RuntimeException("Tool call count exceeded limit"), params.getSseUuid());
                        closeMcpClients(params.getMcpClients());
                        return;
                    }
                    // 如果有工具执行请求：先执行非协作类同伴工具，再检查是否有协作类工具
                    // （ask_user 等）把本轮挂起——挂起时不递归调用模型，改走合成收尾
                    // If there are tool execution requests: execute the non-collaborative
                    // peers first, then check whether a collaborative tool (ask_user etc.)
                    // suspended this round — when suspended, no recursive model call
                    // happens; the synthesized wrap-up path takes over
                    ToolRoundExecutor.ToolRoundOutcome toolRound = toolRoundExecutor.executeToolRound(responseAiMessage, toolExecutorMap,
                            params.getToolContext(), params.getSseUuid());
                    SuspensionSignal suspensionSignal = null != params.getToolContext()
                            ? params.getToolContext().getSuspensionSignal() : null;
                    if (null != suspensionSignal) {
                        suspendToolLoop(params, response, toolRound, suspensionSignal);
                        return;
                    }
                    // 中间工具轮的 token 也必须入账，否则该轮消耗被漏记导致配额少扣；
                    // 最终轮仍由下方 calculateToken 统一入账，保证每轮恰好记录一次。
                    // 挂起轮不在此入账——其真实 usage 由合成收尾响应经 calculateToken
                    // 恰好入账一次
                    // Intermediate tool rounds must also record tokens, otherwise that round is
                    // missed and the quota is under-charged; the final round is still recorded
                    // once by calculateToken below, keeping exactly one record per round. A
                    // suspending round skips this cache — its real usage is recorded exactly
                    // once by the synthesized wrap-up response through calculateToken
                    if (response.metadata() != null && response.metadata().tokenUsage() != null) {
                        LLMTokenUtil.cacheTokenUsage(getStringRedisTemplate(), params.getUuid(),
                                response.metadata().tokenUsage());
                    }
                    List<ToolExecutionResultMessage> toolExecutionMessages = toolRound.resultMessages();

                    //mcp调用消息格式参考：https://docs.langchain4j.dev/tutorials/tools/
                    AiMessage aiMessage = AiMessage.aiMessage(responseAiMessage.toolExecutionRequests());
                    List<ChatMessage> messages = new ArrayList<>(params.getChatRequest().messages());
                    messages.add(aiMessage);
                    messages.addAll(toolExecutionMessages);
                    params.setChatRequest(ChatRequest.builder()
                            .messages(messages)
                            .parameters(params.getChatRequest().parameters())
                            .build());
                    params.setToolCallDepth(params.getToolCallDepth() + 1);
                    // recursive call now with tool calling results
                    innerStreamingChat(params);
                } else {
                    completeStreamingResponse(params, response);
                }
            }

            @Override
            public void onError(Throwable error) {
                recordInvocationFailure(error);
                SseManager.errorAndShutdown(error, params.getSseUuid());
                closeMcpClients(params.getMcpClients());
            }
        });
    }

    /**
     * 流式请求的正常完成路径（原 else 分支原样抽出，行为逐字节等价）：成功健康记录、
     * token 结算与 meta 下发、回调消费、关闭 MCP 客户端。挂起轮的合成收尾复用同一
     * 方法，保证 token 结算/回调/资源关闭与正常完成完全一致
     * <p>
     * The ordinary completion path of a streaming request (extracted verbatim
     * from the former else branch, byte-equal behavior): success health record,
     * token settlement and meta emission, consumer callback, MCP-client close.
     * The suspending round's synthesized wrap-up reuses this exact method so
     * token settlement / callback / resource cleanup match the normal
     * completion path completely.
     */
    private void completeStreamingResponse(InnerStreamChatParam params, ChatResponse response) {
        recordInvocationSuccess();
        // [语音功能已停用] 如需启用语音输出(TTS)，请取消下面两行的注释
        // TtsJobInfo jobInfo = ttsOnComplete(params);
        // String filePath = null != jobInfo ? jobInfo.getFilePath() : null;
        String filePath = null; // 语音输出已停用：始终无音频文件
        //结束整个对话任务
        Pair<PromptMeta, AnswerMeta> pair = SseManager.calculateToken(response, params.getUuid());
        params.getConsumer().accept(new LLMResponseContent(response.aiMessage().thinking(), response.aiMessage().text(), filePath), pair.getLeft(), pair.getRight());
        closeMcpClients(params.getMcpClients());
    }

    /**
     * 协作类工具（ask_user / request_human_approval / 需审批 MCP 装饰器）挂起本轮后的
     * 合成收尾：不再递归调用模型。落检查点（经 ToolContext.suspensionSink 回调，
     * AbstractLLMService 保持无 Spring 依赖），快照 = 当前请求消息链 + 本轮 AiMessage
     * （解析后的工具请求）+ 已执行同伴的结果；检查点持久化成功后才发挂起事件
     * （按 kind 参数化：ASK_USER→agent_question，APPROVAL/MCP_APPROVAL→
     * approval_request；宁可不发卡，也不出现「前端已见卡片但无检查点可恢复」的半挂起态）；
     * 随后以「问题文本」为消息内容、本轮真实 tokenUsage 构造合成 ChatResponse，复用
     * 正常完成路径结算与收尾（挂起轮未预入账 token，由 calculateToken 恰好入账一次）
     * <p>
     * Synthesized wrap-up after a collaborative tool (ask_user /
     * request_human_approval / an approval-required MCP decorator) suspends
     * this round: no further model call. Persists the checkpoint via the
     * ToolContext.suspensionSink callback (keeping AbstractLLMService free of
     * Spring dependencies); the snapshot = current request message chain + this
     * round's AiMessage (parsed tool requests) + the executed peers' results.
     * The suspension event (parameterized by kind: ASK_USER → agent_question,
     * APPROVAL/MCP_APPROVAL → approval_request) is emitted only after the
     * checkpoint is durably persisted (rather send no card at all than a
     * half-suspended state where the frontend saw a card yet no checkpoint
     * exists to resume from). A synthetic ChatResponse carrying the question
     * text as its content and this round's real tokenUsage then flows through
     * the ordinary completion path (the suspending round skipped the
     * intermediate token cache, so calculateToken records it exactly once).
     */
    private void suspendToolLoop(InnerStreamChatParam params, ChatResponse response,
                                 ToolRoundExecutor.ToolRoundOutcome toolRound, SuspensionSignal signal) {
        ToolContext toolContext = params.getToolContext();
        // 防御：能走到这里说明协作工具绕过了 executeCollaborativeRequest 的无 sink
        // 闸门直接置位了信号（当前不存在该形态，T5 新增审批类协作工具时防患）——
        // 显式失败好过持久化一行时 NPE
        // Defense: reaching here means a collaborative tool bypassed
        // executeCollaborativeRequest's no-sink gate and raised the signal
        // directly (no such shape exists today; guards the T5 approval tools)
        // — failing explicitly beats an NPE mid-persist
        if (null == toolContext.getSuspensionSink()) {
            throw new IllegalStateException(
                    "Collaborative tool suspended without a checkpoint sink, toolName:" + signal.getToolName());
        }
        // 挂起轮本身计入迭代预算：检查点存 depth+1，恢复轮从该深度续跑；恢复后续跑
        // 达上限时复用既有 toollessFinalRound 优雅收尾
        // The suspending round itself consumes one iteration: the checkpoint
        // stores depth+1 and the resumed round continues from it; hitting the
        // cap after resume reuses the existing toollessFinalRound wrap-up
        int suspensionToolCallDepth = params.getToolCallDepth() + 1;
        int suspensionCount = toolContext.getSuspensionCount() + 1;
        // pendingRequestId 截断到 044 迁移的 varchar(128) 列宽
        // Truncate pendingRequestId to the varchar(128) width of migration 044
        signal.setRequestId(StringUtils.substring(signal.getRequestId(), 0, PENDING_REQUEST_ID_MAX_CHARS));
        List<ChatMessage> snapshot = new ArrayList<>(params.getChatRequest().messages());
        snapshot.add(AiMessage.aiMessage(toolRound.parsedRequests()));
        snapshot.addAll(toolRound.resultMessages());
        String checkpointUuid = toolContext.getSuspensionSink().persist(signal, snapshot,
                suspensionToolCallDepth, suspensionCount);
        signal.setCheckpointUuid(checkpointUuid);
        // 检查点已持久化，才向前端发协作卡片（uuid 随载荷下发供卡片↔检查点关联）；
        // 事件名按 kind 参数化：ASK_USER→agent_question（问题卡片），
        // APPROVAL/MCP_APPROVAL→approval_request（审批卡片），旧前端对未知事件忽略
        // The checkpoint is durably persisted, so the collaborative card is now
        // safe to emit (the uuid rides in the payload for card↔checkpoint
        // correlation); the event name is parameterized by kind:
        // ASK_USER → agent_question (question card), APPROVAL/MCP_APPROVAL →
        // approval_request (approval card); old frontends ignore unknown events
        Map<String, Object> suspensionPayload = buildSuspensionEventPayload(signal);
        if (isApprovalKind(signal.getKind())) {
            SseManager.sendApprovalRequest(params.getSseUuid(), suspensionPayload);
        } else {
            SseManager.sendAgentQuestion(params.getSseUuid(), suspensionPayload);
        }
        log.info("Tool loop suspended by collaborative tool, toolName:{}, checkpointUuid:{}, suspensionCount:{}, toolCallDepth:{}",
                signal.getToolName(), checkpointUuid, suspensionCount, suspensionToolCallDepth);
        TokenUsage roundUsage = null != response.metadata() ? response.metadata().tokenUsage() : null;
        ChatResponse syntheticResponse = ChatResponse.builder()
                .aiMessage(AiMessage.aiMessage(signal.getQuestion()))
                .metadata(null != roundUsage
                        ? ChatResponseMetadata.builder().tokenUsage(roundUsage).build()
                        : ChatResponseMetadata.builder().build())
                .build();
        completeStreamingResponse(params, syntheticResponse);
    }

    /**
     * 挂起是否属审批类（APPROVAL / MCP_APPROVAL）：事件名分发与载荷形态的判定依据
     * <p>
     * Whether the suspension is an approval kind (APPROVAL / MCP_APPROVAL):
     * the dispatch basis for both the event name and the payload shape.
     */
    static boolean isApprovalKind(PendingCheckpointKind kind) {
        return PendingCheckpointKind.APPROVAL == kind || PendingCheckpointKind.MCP_APPROVAL == kind;
    }

    /**
     * 挂起 SSE 事件的载荷：公共键 kind/toolName/question/checkpointUuid；ASK_USER 追加
     * options（为空不带该键），审批类（APPROVAL/MCP_APPROVAL）追加 action/summary/
     * riskLevel（可空省略）——审批卡片的渲染依据，question 为卡片正文兜底。旧前端忽略
     * 未知事件与未知键，安全。checkpointUuid 与 AnswerMeta.suspension 载荷同源（信号
     * 回填值），供前端卡片↔检查点关联与历史重放
     * <p>
     * Payload of the suspension SSE event: common keys kind/toolName/question/
     * checkpointUuid; ASK_USER adds options (omitted when empty) and the
     * approval kinds (APPROVAL/MCP_APPROVAL) add action/summary/riskLevel
     * (each omitted when null) — the approval-card rendering basis, with
     * question as the card-body fallback. Old frontends ignore unknown events
     * and keys, so this is safe. checkpointUuid comes from the same signal
     * backfill as the AnswerMeta.suspension payload, for frontend
     * card↔checkpoint correlation and history replay.
     */
    private Map<String, Object> buildSuspensionEventPayload(SuspensionSignal signal) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", null != signal.getKind() ? signal.getKind().getCode() : null);
        payload.put("toolName", signal.getToolName());
        payload.put("question", signal.getQuestion());
        if (CollectionUtils.isNotEmpty(signal.getOptions())) {
            payload.put("options", signal.getOptions());
        }
        if (isApprovalKind(signal.getKind())) {
            if (null != signal.getAction()) {
                payload.put("action", signal.getAction());
            }
            if (null != signal.getSummary()) {
                payload.put("summary", signal.getSummary());
            }
            if (null != signal.getRiskLevel()) {
                payload.put("riskLevel", signal.getRiskLevel());
            }
        }
        payload.put("checkpointUuid", signal.getCheckpointUuid());
        return payload;
    }

    public ChatResponse chat(SseAskParam params) {
        if (!isEnabled()) {
            log.error("llm service is disabled");
            throw new BaseException(B_LLM_SERVICE_DISABLED);
        }
        if (!checkBeforeChat(params)) {
            log.error("Chat parameter validation failed");
            throw new BaseException(A_PARAMS_ERROR);
        }

        ChatModelRequest chatModelRequest = params.getHttpRequestParams();
        ChatModelBuilderProperties modelProperties = params.getModelProperties();
        ChatModel chatModel = buildChatLLM(modelProperties);
        ChatRequest chatRequest = createChatRequest(chatModelRequest);

        try {
            ChatResponse chatResponse = chatModel.chat(chatRequest);
            if (chatResponse.aiMessage().hasToolExecutionRequests()) {
                ChatResponse finalResponse = innerChat(params.getUuid(), chatModel, chatModelRequest, chatRequest,
                        createToolContext(params.getUser(), chatModelRequest));
                recordInvocationSuccess();
                return finalResponse;
            }

            cacheTokenUsage(params.getUuid(), chatResponse);
            recordInvocationSuccess();
            return chatResponse;
        } catch (Exception e) {
            recordInvocationFailure(e);
            throw e;
        }
    }

    /**
     * 程序内部调用的聊天方法，通常用于处理工具调用等复杂逻辑
     * Internal chat method, typically used for handling complex logic such as tool calls
     *
     * @param uuid                   唯一标识 / Unique identifier
     * @param chatModel              聊天模型 / Chat model
     * @param chatModelRequest 聊天模型参数 / Chat model parameters
     * @param chatRequest            聊天请求 / Chat request
     * @param toolContext            请求级工具上下文 / Request-scoped tool context
     * @return ChatResponse 聊天响应 / Chat response
     */
    private ChatResponse innerChat(String uuid, ChatModel chatModel, ChatModelRequest chatModelRequest, ChatRequest chatRequest, ToolContext toolContext) {
        return innerChatWithDepth(uuid, chatModel, chatModelRequest, chatRequest, toolContext, 0);
    }

    private ChatResponse innerChatWithDepth(String uuid, ChatModel chatModel, ChatModelRequest chatModelRequest, ChatRequest chatRequest, ToolContext toolContext, int depth) {
        int maxToolIterations = toolRoundExecutor.resolveAgentSettings().getMaxToolIterations();
        try {
            if (depth >= maxToolIterations) {
                // 达到迭代上限的优雅收尾，镜像流式路径 innerStreamingChat 的收尾轮：不再抛
                // B_LLM_SERVICE_DISABLED（"迭代上限"被误报成"服务禁用"的语义错位），而是剥掉
                // 工具规格并追加指令，让模型基于已获取的信息直接作答
                // Graceful exhaustion at the iteration cap, mirroring the wrap-up round
                // of the streaming path innerStreamingChat: instead of throwing
                // B_LLM_SERVICE_DISABLED (the mismatch of reporting an iteration cap
                // as a disabled service), strip tool specifications and append an
                // instruction so the model answers directly from what it gathered
                log.warn("Tool call depth reached {} — forcing one tool-less wrap-up round", maxToolIterations);
                // 阻塞路径没有 SSE 通道（拿不到 sseUuid，SseManager.sendToolCall 对 null
                // uuid 自行短路），因此不发前端截断标注事件，
                // 截断标注只落进轨迹供 META 合并与历史回放使用
                // The blocking path has no SSE channel (no sseUuid is available;
                // SseManager.sendToolCall short-circuits on a null uuid), so no
                // frontend truncation event is emitted; the marker
                // goes into the trace only, for META merge and history replay
                if (null != toolContext && null != toolContext.getToolTraces()) {
                    List<ToolCallTrace> traces = toolContext.getToolTraces();
                    traces.add(ToolCallTrace.builder()
                            .seq(traces.size())
                            .toolName(TOOL_LIMIT_MARKER_NAME)
                            .resultSummary("已达到工具调用上限，基于已获取的信息直接作答")
                            .durationMs(0L)
                            .success(false)
                            .build());
                }
                List<ChatMessage> wrapUpMessages = new ArrayList<>(chatRequest.messages());
                wrapUpMessages.add(UserMessage.from(TOOL_LIMIT_REACHED_INSTRUCTION));
                ChatResponse wrapUpResponse = chatModel.chat(ChatRequest.builder()
                        .messages(wrapUpMessages)
                        .parameters(withoutToolSpecifications(chatRequest.parameters()))
                        .build());
                // 收尾轮是一次真实的模型调用，token 与其余各轮一样恰好记录一次
                // The wrap-up round is a real model call; its tokens are recorded
                // exactly once like every other round
                cacheTokenUsage(uuid, wrapUpResponse);
                if (wrapUpResponse.aiMessage().hasToolExecutionRequests()) {
                    // 收尾轮（请求已无工具规格）仍产生工具请求：提供商级异常，按错误终止，绝不无限循环
                    // The wrap-up round (whose request carries no tool specs) still
                    // produced tool requests: a provider-level anomaly, terminate as
                    // an error and never loop
                    log.error("Tool-less wrap-up round still requested tools, terminating execution");
                    throw new BaseException(ErrorEnum.B_TOOL_CALL_LIMIT_EXCEEDED);
                }
                return wrapUpResponse;
            }
            ChatResponse chatResponse = chatModel.chat(chatRequest);
            AiMessage responseAiMessage = chatResponse.aiMessage();
            if (responseAiMessage.hasToolExecutionRequests()) {
                Map<String, ToolExecutor> toolExecutorMap = discoverRequestTools(chatModelRequest);
                List<ToolExecutionResultMessage> toolExecutionMessages = toolRoundExecutor
                        .executeToolRound(responseAiMessage, toolExecutorMap, toolContext, null).resultMessages();

                AiMessage aiMessage = AiMessage.aiMessage(responseAiMessage.toolExecutionRequests());
                List<ChatMessage> messages = new ArrayList<>(chatRequest.messages());
                messages.add(aiMessage);
                messages.addAll(toolExecutionMessages);

                cacheTokenUsage(uuid, chatResponse);

                return innerChatWithDepth(uuid, chatModel, chatModelRequest, ChatRequest.builder()
                        .messages(messages)
                        .parameters(chatRequest.parameters())
                        .build(), toolContext, depth + 1);
            }
            cacheTokenUsage(uuid, chatResponse);
            return chatResponse;
        } finally {
            if (depth == 0) {
                closeMcpClients(chatModelRequest.getMcpClients());
            }
        }
    }

    /**
     * 缓存token使用情况
     * Cache token usage
     *
     * @param uuid         唯一标识 / Unique identifier
     * @param chatResponse 聊天响应 / Chat response
     */
    private void cacheTokenUsage(String uuid, ChatResponse chatResponse) {
        int inputTokenCount = chatResponse.metadata().tokenUsage().inputTokenCount();
        int outputTokenCount = chatResponse.metadata().tokenUsage().outputTokenCount();
        log.info("ChatModel token cost,uuid:{},inputTokenCount:{},outputTokenCount:{}", uuid, inputTokenCount, outputTokenCount);
        LLMTokenUtil.cacheTokenUsage(getStringRedisTemplate(), uuid, chatResponse.metadata().tokenUsage());
    }


    private List<ChatMessage> createChatMessages(ChatModelRequest chatModelRequest,
                                                 Collection<ToolSpecification> toolSpecifications) {
        String memoryId = chatModelRequest.getMemoryId();
        List<Content> userContents = new ArrayList<>();
        userContents.add(TextContent.from(chatModelRequest.getUserMessage()));
        List<ChatMessage> chatMessages = new ArrayList<>();
        if (StringUtils.isNotBlank(memoryId)) {

            TokenCountEstimator tokenCountEstimator = resolveTokenCountEstimator();
            ShortTermMemoryTokenBudget tokenBudget = calculateShortTermMemoryBudget(
                    chatModelRequest, toolSpecifications, tokenCountEstimator);
            chatModelRequest.setMemoryWindowMaxTokens(tokenBudget.messageWindowTokens());

            //滑动窗口算法限制消息长度
            // Sliding window algorithm to limit message length
            ShortTermMemoryService shortTermMemoryService = SpringUtil.getBean(ShortTermMemoryService.class);

            //处理重复的UserMessage（上轮重试/挂起遗留的待答消息）：整表一次
            //读出裁掉尾部，至多一次整表写回。此前是 memory.clear() 后逐条
            // re-add——TokenWindowChatMemory 每次 add 都是一次整列表 SET，在
            // WAN Redis（单 RTT ~60ms）上 N 条历史就是 N+1 次额外往返。
            // Handle duplicate UserMessage (a leftover pending message from a
            // previous round): trim with one read and at most one whole-list
            // write, instead of memory.clear() plus N re-adds, each of which is
            // a full-list SET on the WAN Redis (~60ms per round trip).
            List<ChatMessage> existingMessages = shortTermMemoryService.getMessages(memoryId);
            if (!existingMessages.isEmpty()
                    && existingMessages.get(existingMessages.size() - 1) instanceof UserMessage) {
                shortTermMemoryService.updateMessages(memoryId,
                        existingMessages.subList(0, existingMessages.size() - 1));
            }

            TokenWindowChatMemory memory = ShortTermMemoryWindow.open(
                    shortTermMemoryService, memoryId,
                    tokenBudget.messageWindowTokens(), tokenCountEstimator);
            if (StringUtils.isNotBlank(chatModelRequest.getSystemMessage())) {
                memory.add(SystemMessage.from(chatModelRequest.getSystemMessage()));
            }

            memory.add(UserMessage.from(userContents));

            //得到截断后符合maxTokens的文本消息
            // Get truncated text messages that fit within maxTokens
            List<ChatMessage> requestMemoryMessages = List.copyOf(memory.messages());
            chatMessages.addAll(requestMemoryMessages);

            // Retrieval evidence is request-scoped. Keep it in the model snapshot,
            // but persist only the original user text in Redis short-term memory.
            if (StringUtils.isNotBlank(chatModelRequest.getShortTermMemoryUserMessage())) {
                ShortTermMemoryWindow.persistRawUserMessage(
                        shortTermMemoryService,
                        memoryId,
                        requestMemoryMessages,
                        UserMessage.from(chatModelRequest.getShortTermMemoryUserMessage()));
            }

            //AI services currently do not support multimodality, use the low-level API for this. https://docs.langchain4j.dev/tutorials/ai-services#multimodality
            //重新组装用户消息及追加图片消息到chatMessage
            // Reassemble user message and append image messages to chatMessage
            List<Content> imageContents = ImageUtil.urlsToImageContent(chatModelRequest.getImageUrls());
            if (CollectionUtils.isNotEmpty(imageContents)) {
                int lastIndex = chatMessages.size() - 1;
                UserMessage lastMessage = (UserMessage) chatMessages.get(lastIndex);
                chatMessages.remove(lastIndex);
                List<Content> userMessage = new ArrayList<>();
                userMessage.addAll(lastMessage.contents());
                userMessage.addAll(imageContents);
                chatMessages.add(UserMessage.from(userMessage));
            }
            return chatMessages;
        } else {
            if (StringUtils.isNotBlank(chatModelRequest.getSystemMessage())) {
                chatMessages.add(SystemMessage.from(chatModelRequest.getSystemMessage()));
            }
            List<Content> imageContents = ImageUtil.urlsToImageContent(chatModelRequest.getImageUrls());
            if (CollectionUtils.isNotEmpty(imageContents)) {
                userContents.addAll(imageContents);
            }
            chatMessages.add(UserMessage.from(userContents));
        }
        return chatMessages;
    }

    public TokenCountEstimator resolveTokenCountEstimator() {
        String tokenEstimatorName = TokenEstimatorThreadLocal.getTokenEstimator();
        if (StringUtils.isBlank(tokenEstimatorName) && null != getTokenEstimator()) {
            return getTokenEstimator();
        }
        return TokenEstimatorFactory.create(tokenEstimatorName);
    }

    private ShortTermMemoryTokenBudget calculateShortTermMemoryBudget(
            ChatModelRequest chatModelRequest,
            Collection<ToolSpecification> toolSpecifications,
            TokenCountEstimator tokenCountEstimator) {
        List<ChatMessage> fixedMessages = new ArrayList<>();
        if (StringUtils.isNotBlank(chatModelRequest.getSystemMessage())) {
            fixedMessages.add(SystemMessage.from(chatModelRequest.getSystemMessage()));
        }
        fixedMessages.add(UserMessage.from(chatModelRequest.getUserMessage()));
        int fixedMessageTokens = tokenCountEstimator.estimateTokenCountInMessages(fixedMessages);
        int toolTokens = toolSpecifications.stream()
                .mapToInt(tool -> tokenCountEstimator.estimateTokenCountInText(tool.toJson()))
                .sum();

        ZhiMeshProperties.Conversation settings = SpringUtil.getBean(ZhiMeshProperties.class).getConversation();
        ShortTermMemoryTokenBudget budget = ShortTermMemoryTokenBudget.calculate(
                aiModel.getMaxInputTokens(),
                settings.getShortMemoryMaxHistoryTokens(),
                fixedMessageTokens,
                toolTokens,
                settings.getShortMemoryReservedOutputTokens(),
                settings.getShortMemorySafetyRatio());
        if (budget.overcommitted()) {
            log.warn("Short-term memory fixed input exceeds reserved model budget, model:{}, fixedTokens:{}, "
                            + "toolTokens:{}, outputReserve:{}, safetyTokens:{}, messageWindow:{}",
                    aiModel.getName(), budget.fixedMessageTokens(), budget.toolTokens(),
                    budget.reservedOutputTokens(), budget.safetyTokens(), budget.messageWindowTokens());
        } else {
            log.debug("Short-term memory budget, model:{}, messageWindow:{}, history:{}, fixed:{}, tools:{}",
                    aiModel.getName(), budget.messageWindowTokens(), budget.historyTokens(),
                    budget.fixedMessageTokens(), budget.toolTokens());
        }
        return budget;
    }

    /**
     * 将 MCP 客户端发现的工具包装为统一执行器，key 为工具名
     * Wrap tools discovered from MCP clients as unified executors, keyed by tool name
     */
    private Map<String, ToolExecutor> getMcpToolExecutors(List<McpClient> mcpClients) {
        Map<ToolSpecification, McpClient> tools = McpToolRegistry.discover(mcpClients,
                name -> log.warn("Duplicate MCP tool name detected; keeping the first provider, toolName:{}", name));
        Map<String, ToolExecutor> executors = new LinkedHashMap<>();
        tools.forEach((spec, client) -> executors.put(spec.name(), new McpToolExecutor(spec, client)));
        return executors;
    }

    private ChatRequest createChatRequest(ChatModelRequest httpRequestParams) {
        // 阻塞入口与流式入口（streamingChat）同一注入口径：工具发现之后、请求消费
        // 之前追加实际工具清单行
        // The blocking entry shares the streaming entry's (streamingChat)
        // injection convention: the actually-assembled tool manifest line is
        // appended after tool discovery and before the request is consumed
        Map<String, ToolExecutor> requestTools = discoverRequestTools(httpRequestParams);
        return injectToolManifest(httpRequestParams, requestTools,
                createChatRequest(httpRequestParams, toolSpecifications(requestTools)));
    }

    /**
     * 发现本次请求可用的全部工具：MCP 来源照旧（命中 argConstraints 的先包
     * {@link ArgScopeDecorator} 参数域门、命中 approvalRequiredTools 的再包
     * {@link ApprovalRequiredDecorator} 审批门——审批最外层，凭证 hash 基于模型原始
     * 参数；两层都命中时审批通过后仍要过参数域校验），再合并请求级内置工具（重名时
     * 内置优先，内置覆盖装饰器——两类门仅约束 MCP 工具）
     * Discover all tools available for this request: MCP sources as before
     * (those hit by argConstraints are first wrapped with the
     * {@link ArgScopeDecorator} argument-scope gate, then those hit by
     * approvalRequiredTools with the {@link ApprovalRequiredDecorator}
     * approval gate — approval outermost, its grant hash computed over the
     * model's original arguments; a tool hit by both still passes the
     * argument-scope check after approval), then merge request-scoped builtin
     * tools (builtin wins on name conflicts, overriding a decorator too — both
     * gates constrain MCP tools only)
     */
    private Map<String, ToolExecutor> discoverRequestTools(ChatModelRequest httpRequestParams) {
        List<McpClient> mcpClients = httpRequestParams.getMcpClients();
        Map<String, ToolExecutor> requestTools = new LinkedHashMap<>(getMcpToolExecutors(mcpClients));
        // 装配顺序：参数域在内层、审批在外层（审批凭证 hash 必须基于模型原始参数）
        // Stacking order: argument scope inner, approval outer (the approval
        // grant's hash must cover the model's original arguments)
        wrapArgScopeTools(requestTools, httpRequestParams.getArgConstraints());
        wrapApprovalRequiredTools(requestTools, httpRequestParams.getApprovalRequiredTools());
        if (CollectionUtils.isNotEmpty(mcpClients)) {
            log.info("MCP tools available, clientCount:{}, toolCount:{}, toolNames:{}",
                    mcpClients.size(), requestTools.size(), requestTools.keySet());
        }

        List<ToolExecutor> builtinTools = httpRequestParams.getBuiltinTools();
        if (CollectionUtils.isNotEmpty(builtinTools)) {
            for (ToolExecutor builtinTool : builtinTools) {
                if (null == builtinTool || null == builtinTool.spec()) {
                    log.warn("Skipping invalid builtin tool without specification");
                    continue;
                }
                String toolName = builtinTool.spec().name();
                ToolExecutor previous = requestTools.put(toolName, builtinTool);
                if (null != previous) {
                    if (previous instanceof ApprovalRequiredDecorator || previous instanceof ArgScopeDecorator) {
                        // 策略装饰器（审批门/参数域门）被内置覆盖：标记名与内置工具重名，
                        // approvalRequiredMcpTools / argConstraints 对该名不再生效（两类门
                        // 仅约束 MCP 工具的既有语义），显式留痕
                        // A policy decorator (approval gate / argument-scope gate)
                        // is overridden by a builtin: the marked name collides
                        // with a builtin tool and approvalRequiredMcpTools /
                        // argConstraints no longer apply to it (both gates
                        // constrain MCP tools only), logged explicitly
                        log.warn("Builtin tool overrides the policy-decorated MCP tool with the same name; the policy marking (approval gate / argument scope) no longer applies, toolName:{}",
                                toolName);
                    } else {
                        log.warn("Builtin tool overrides MCP tool with the same name, toolName:{}", toolName);
                    }
                }
            }
        }
        return requestTools;
    }

    /**
     * 对命中审批标记集合的 MCP 执行器就地包审批装饰器（装配期包装，McpToolExecutor 零改动）：
     * 未持批准凭证不执行真实调用、挂起转审批；凭证精确匹配（仅本恢复链有效）才放行。
     * 集合为空时原样返回（无审批门，行为不变）
     * <p>
     * Wrap the MCP executors hit by the approval-marked set with the approval
     * decorator in place (assembly-time wrapping, McpToolExecutor untouched):
     * without a matching grant the real call never runs — the loop suspends for
     * approval; an exact grant match (valid only within this resume chain)
     * lets it through. An empty set returns the map unchanged (no approval
     * gate, unchanged behavior).
     */
    static void wrapApprovalRequiredTools(Map<String, ToolExecutor> executors, Set<String> approvalRequiredTools) {
        if (null == approvalRequiredTools || approvalRequiredTools.isEmpty()) {
            return;
        }
        for (String toolName : approvalRequiredTools) {
            ToolExecutor executor = executors.get(toolName);
            if (null == executor || executor.isCollaborative()) {
                // 未发现的标记名静默跳过（MCP 未绑定该工具）；已是协作类（防重复包装）
                // Silently skip an unknown marked name (the MCP tool is not
                // bound); already-collaborative entries prevent double wrapping
                continue;
            }
            executors.put(toolName, new ApprovalRequiredDecorator(executor));
        }
    }

    /**
     * 对命中参数域约束的 MCP 执行器就地包参数域装饰器（装配期包装，McpToolExecutor
     * 零改动；必须先于 {@link #wrapApprovalRequiredTools} 调用——参数域在内层、审批
     * 在外层，审批凭证 hash 基于模型原始参数）：约束参数值 ≠ 当前对话用户名（或参数
     * 缺失）时不执行真实调用，拒绝文本回喂模型；当前用户不可解析时 fail-open 放行。
     * 约束映射为空时原样返回（无参数域门，行为不变）。未发现的工具名静默跳过（MCP
     * 未绑定该工具）；已是参数域装饰器（防重复包装）或协作类（保持审批挂起语义）跳过
     * <p>
     * Wrap the MCP executors hit by the argument-scope constraints with the
     * argument-scope decorator in place (assembly-time wrapping,
     * McpToolExecutor untouched; must be called <b>before</b>
     * {@link #wrapApprovalRequiredTools} — argument scope inner, approval
     * outer, the approval grant's hash computed over the model's original
     * arguments): a constrained argument value differing from the current chat
     * user (or a missing argument) skips the real invocation and feeds the
     * rejection text back to the model; an unresolvable current user is let
     * through fail-open. An empty constraints map returns the map unchanged
     * (no argument-scope gate, unchanged behavior). Unknown tool names are
     * skipped silently (no MCP tool bound); already-wrapped argument-scope
     * decorators (double-wrap guard) and collaborative entries (preserving the
     * approval-suspension semantics) are skipped.
     */
    static void wrapArgScopeTools(Map<String, ToolExecutor> executors, Map<String, Map<String, String>> argConstraints) {
        if (null == argConstraints || argConstraints.isEmpty()) {
            return;
        }
        argConstraints.forEach((toolName, params) -> {
            if (null == params || params.isEmpty()) {
                return;
            }
            ToolExecutor executor = executors.get(toolName);
            if (null == executor || executor.isCollaborative() || executor instanceof ArgScopeDecorator) {
                return;
            }
            executors.put(toolName, new ArgScopeDecorator(executor, params));
        });
    }

    private List<ToolSpecification> toolSpecifications(Map<String, ToolExecutor> toolExecutorMap) {
        return toolExecutorMap.values().stream().map(ToolExecutor::spec).toList();
    }

    /**
     * agentic 装配信号判定：ChatModelRequest 未携带显式 agentic 字段，但
     * builtinTools / approvalRequiredTools / argConstraints 三者仅由
     * CharacterChatService 的 agentic 分支（assembleAgenticBranch）在
     * agenticEffective 条件下写入——任一非空即本请求走的是 agentic 装配路径；
     * 三者皆空（非 agentic 角色、AgentNode 链路、MCP-only 存量路径、策略拒绝全部
     * 内置工具且无策略标记的退化角）一律视为非 agentic，system message 逐字节保持
     * 现状。mcpClients 刻意不作为信号：非 agentic 角色的存量 MCP 直连路径同样携带
     * mcpClients，以它为信号会破坏非 agentic 路径的字节契约
     * <p>
     * Agentic-assembly signal: ChatModelRequest carries no explicit agentic
     * field, but builtinTools / approvalRequiredTools / argConstraints are
     * written only by the agentic branch of CharacterChatService
     * (assembleAgenticBranch) under the agenticEffective guard — any of them
     * non-empty means this request took the agentic assembly path; all empty
     * (a non-agentic character, the AgentNode chain, the legacy MCP-only
     * path, or the degenerate corner of a policy rejecting every builtin tool
     * while leaving no marks) is treated as non-agentic and the system
     * message stays byte-for-byte as-is. mcpClients is deliberately not a
     * signal: the legacy MCP direct path of non-agentic characters carries
     * mcpClients too, and keying on it would break the byte contract of the
     * non-agentic paths.
     */
    static boolean agenticAssemblyWired(ChatModelRequest httpRequestParams) {
        return CollectionUtils.isNotEmpty(httpRequestParams.getBuiltinTools())
                || CollectionUtils.isNotEmpty(httpRequestParams.getApprovalRequiredTools())
                || null != httpRequestParams.getArgConstraints() && !httpRequestParams.getArgConstraints().isEmpty();
    }

    /**
     * 把「实际装配工具清单」行追加进已装配 ChatRequest 的 system message（messages
     * 首元素，恰一行，{@link #TOOL_MANIFEST_LINE_TEMPLATE}）。生效条件 = 开关
     * zhimesh.agent.tool-manifest-injection-enabled（默认 true，关闭时逐字节回到
     * 现状）&& agentic 装配信号成立 && 非挂起恢复轮（恢复轮消息链来自检查点快照，
     * 其 system message 已含原轮清单行，再追加即重复）。清单在工具发现之后生成才
     * 真实：空装配不跳过、显式注入 {@link #TOOL_MANIFEST_EMPTY}。注入只改本请求的
     * 消息副本，不回写 ChatModelRequest.systemMessage——短期记忆与 token 预算仍按
     * 原始串记账（清单行约 20~40 token，由预算 safetyRatio 吸收），清单行保持
     * 请求级生命周期；system message 不下发前端，前端无感
     * <p>
     * Append the actually-assembled tool manifest line onto the assembled
     * ChatRequest's system message (the first element of messages, exactly
     * one line, {@link #TOOL_MANIFEST_LINE_TEMPLATE}). Effective = the
     * zhimesh.agent.tool-manifest-injection-enabled switch (default true;
     * off restores the byte-for-byte status quo) AND the agentic assembly
     * signal AND not a resumed round (a resumed round's message chain comes
     * from the checkpoint snapshot, whose system message already carries the
     * original round's manifest line — appending again would duplicate it).
     * The manifest is generated after tool discovery, when it is real: an
     * empty assembly is not skipped but stated as {@link #TOOL_MANIFEST_EMPTY}.
     * The injection mutates only this request's message copy and never
     * writes back to ChatModelRequest.systemMessage — short-term memory and
     * the token budget keep accounting on the original string (the line's
     * ~20-40 tokens are absorbed by the budget's safetyRatio), keeping the
     * line request-scoped; the system message never reaches the frontend,
     * which is unaware of it.
     */
    ChatRequest injectToolManifest(ChatModelRequest httpRequestParams,
                                   Map<String, ToolExecutor> requestTools,
                                   ChatRequest chatRequest) {
        if (null != httpRequestParams.getResumedMessages()
                || !toolRoundExecutor.resolveAgentSettings().isToolManifestInjectionEnabled()
                || !agenticAssemblyWired(httpRequestParams)) {
            return chatRequest;
        }
        List<ChatMessage> messages = chatRequest.messages();
        if (messages.isEmpty() || !(messages.get(0) instanceof SystemMessage systemMessage)) {
            return chatRequest;
        }
        String manifest = String.format(TOOL_MANIFEST_LINE_TEMPLATE, requestTools.isEmpty()
                ? TOOL_MANIFEST_EMPTY : toolManifestNames(requestTools));
        List<ChatMessage> injectedMessages = new ArrayList<>(messages);
        injectedMessages.set(0, SystemMessage.from(systemMessage.text() + "\n" + manifest));
        return ChatRequest.builder()
                .messages(injectedMessages)
                .parameters(chatRequest.parameters())
                .build();
    }

    /**
     * 清单行中段（工具名部分）的分组拼装：内置与 MCP 两组同时存在时标注组名
     * （内置工具 …；MCP 工具 …），仅一组时直接平铺（组别自明，基础格式逐字不变）——
     * 分组依据为执行器既有的 isMcpTool()（装饰器透传内层），不为此新增元数据结构；
     * 组内顺序与 requestTools 装配序一致
     * <p>
     * Assembles the manifest line's middle segment (the tool names): when both
     * the builtin and MCP groups are present each is labeled ("builtin
     * tools …; MCP tools …"), and with a single group the names are listed
     * flat (the kind is self-evident and the base format stays verbatim) —
     * the grouping keys on the executors' existing isMcpTool() (decorators
     * pass it through to the inner executor), adding no metadata structure;
     * within a group the requestTools assembly order is kept.
     */
    static String toolManifestNames(Map<String, ToolExecutor> requestTools) {
        List<String> builtinNames = new ArrayList<>();
        List<String> mcpNames = new ArrayList<>();
        requestTools.forEach((name, executor) ->
                (executor.isMcpTool() ? mcpNames : builtinNames).add(name));
        if (!builtinNames.isEmpty() && !mcpNames.isEmpty()) {
            return "内置工具 " + String.join("，", builtinNames)
                    + "；MCP 工具 " + String.join("，", mcpNames);
        }
        return String.join("，", !builtinNames.isEmpty() ? builtinNames : mcpNames);
    }

    private ChatRequest createChatRequest(ChatModelRequest httpRequestParams,
                                          Collection<ToolSpecification> toolSpecifications) {

        log.info("sseChat,messageId:{}", httpRequestParams.getMemoryId());
        // 挂起恢复轮：消息链由「检查点快照 + 配对结果消息」构成，跳过常规的短期记忆
        // 窗口装配——用户答复已由消费赢者无条件 append 进短期记忆（上下文恒启用，
        // 2026-09-24 产品决策），跨挂起的记忆记账闭环。记账窗口仍按同口径预算计算：否则
        // saveAfterAiResponse 追加最终 AiMessage 时 memoryWindowMaxTokens 缺失，退化为
        // 模型全量输入上限，令本轮短期记忆超出 shortMemoryMaxHistoryTokens 预算。
        // 其余调用方 resumedMessages 为空，走原装配不变
        // A resumed round: the message chain is "checkpoint snapshot + paired
        // result messages" and skips the regular short-term-memory window
        // assembly — the consume winner has already appended the user's answer
        // into short-term memory unconditionally (context is always on per the
        // 2026-09-24 product decision), closing the cross-suspension memory
        // bookkeeping. The bookkeeping
        // window is still computed with the same budget: otherwise
        // saveAfterAiResponse finds memoryWindowMaxTokens unset when appending
        // the final AiMessage and degrades to the model's full input cap,
        // letting this round's short-term memory exceed the
        // shortMemoryMaxHistoryTokens budget. Every other caller leaves
        // resumedMessages null and takes the original assembly unchanged
        List<ChatMessage> chatMessages;
        if (null != httpRequestParams.getResumedMessages()) {
            if (StringUtils.isNotBlank(httpRequestParams.getMemoryId())
                    && null == httpRequestParams.getMemoryWindowMaxTokens()) {
                httpRequestParams.setMemoryWindowMaxTokens(calculateShortTermMemoryBudget(
                        httpRequestParams, toolSpecifications, resolveTokenCountEstimator())
                        .messageWindowTokens());
            }
            chatMessages = httpRequestParams.getResumedMessages();
        } else {
            chatMessages = createChatMessages(httpRequestParams, toolSpecifications);
        }

        DefaultChatRequestParameters.Builder<?> builder = ChatRequestParameters.builder();
        builder.toolSpecifications(new ArrayList<>(toolSpecifications));

        // Response format
        String responseFormat = httpRequestParams.getResponseFormat();
        log.info("Response format:{}", responseFormat);
        if (StringUtils.isNotBlank(responseFormat)) {
            if (aiModel.getResponseFormatTypes().contains(responseFormat)) {
                builder.responseFormat(RESPONSE_FORMAT_TYPE_JSON_OBJECT.equals(responseFormat) ? ResponseFormat.JSON : ResponseFormat.TEXT);
            } else {
                log.warn("Current model does not support JSON response format (most LLMs support JSON format, please check ai_model.response_format_types for json_object), model name: {}, supported formats: {}", aiModel.getName(), aiModel.getResponseFormatTypes());
            }
        }

        // Enable thinking
        Map<String, Object> customParameters = new HashMap<>();
        if (null != httpRequestParams.getReturnThinking()) {
            customParameters.put(ENABLE_THINKING, httpRequestParams.getReturnThinking());
        }
        if (null != httpRequestParams.getEnableWebSearch()) {
            customParameters.put(ENABLE_WEB_SEARCH, httpRequestParams.getEnableWebSearch());
        }
        ChatRequestParameters parameters = doCreateChatRequestParameters(builder.build(), customParameters);

        return ChatRequest.builder()
                .messages(chatMessages)
                .parameters(parameters)
                .build();
    }

    protected ChatRequestParameters doCreateChatRequestParameters(ChatRequestParameters defaultParameters, Map<String, Object> customParameters) {
        return defaultParameters;
    }

    /**
     * 构造请求级工具上下文，一次请求构造一次并贯穿所有递归工具调用轮次
     * Create the request-scoped tool context, constructed once per request and
     * shared across all recursive tool-call rounds
     */
    private ToolContext createToolContext(User user, ChatModelRequest chatModelRequest) {
        return ToolContext.builder()
                .user(user)
                .memoryId(chatModelRequest.getMemoryId())
                .toolTraces(new ArrayList<>())
                .build();
    }

    /**
     * 将收到的内容转换成音频
     * 条件：系统设置了tts为服务端转换 && 答案类型为音频
     * Convert received content to audio
     * Condition: System TTS is set to server-side conversion && answer type is audio
     *
     * @param params          内部迭代方法入参 / Internal iteration method input
     * @param partialResponse 文本内容 / Text content
     */
    private void ttsOnPartialMessage(InnerStreamChatParam params, String partialResponse) {
        TtsJobInfo jobInfo = ttsJobCache.getIfPresent(params.getUser().getUuid());
        if (null != jobInfo && null != jobInfo.getTtsModelContext()
            && ZhiMeshConstant.TtsConstant.SYNTHESIZER_SERVER.equals(ttsSetting.getSynthesizerSide())
            && params.getAnswerContentType() == ZhiMeshConstant.CharacterConstant.ANSWER_CONTENT_TYPE_AUDIO) {
            jobInfo.getTtsModelContext().processPartialText(jobInfo.getJobId(), partialResponse);
        }
    }

    private TtsJobInfo ttsOnComplete(InnerStreamChatParam params) {
        TtsJobInfo jobInfo = ttsJobCache.getIfPresent(params.getUser().getUuid());
        if (null != jobInfo && null != jobInfo.getTtsModelContext()) {
            // complete() 内部会阻塞至 TTS 异步回调结束（最多 30s），保证 jobInfo.filePath 已被回填。
            // 详见 AbstractTtsModelService#complete 的模板方法实现。
            // <p>
            // complete() blocks until the TTS async callback finishes (up to 30s), guaranteeing that
            // jobInfo.filePath has been populated. See the template method in AbstractTtsModelService#complete.
            jobInfo.getTtsModelContext().complete(jobInfo.getJobId());
        }
        //Remove job info
        ttsJobCache.invalidate(params.getUser().getUuid());
        return jobInfo;
    }

    private void closeMcpClients(List<McpClient> mcpClients) {
        if (mcpClients == null) {
            return;
        }
        mcpClients.forEach(item -> {
            try {
                item.close();
            } catch (Exception e) {
                log.error("close mcp client error", e);
            }
        });
    }
}
