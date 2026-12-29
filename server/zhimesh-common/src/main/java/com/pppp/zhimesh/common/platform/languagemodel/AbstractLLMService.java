package com.pppp.zhimesh.common.platform.languagemodel;
import com.pppp.zhimesh.platform.languagemodel.CommonModelService;
import com.pppp.zhimesh.platform.languagemodel.TokenEstimatorFactory;
import com.pppp.zhimesh.platform.languagemodel.TokenEstimatorThreadLocal;
import com.pppp.zhimesh.common.chat.helper.ImageUtil;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.platform.util.LocalCache;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.common.platform.vo.TtsJobInfo;
import com.pppp.zhimesh.common.platform.vo.TtsSetting;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.kernel.util.UuidUtil;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.enums.PendingCheckpointKind;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.platform.helper.TtsModelContext;
import com.pppp.zhimesh.kernel.util.TriConsumer;
import com.pppp.zhimesh.common.platform.languagemodel.data.InnerStreamChatParam;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ApprovalRequiredDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ArgScopeDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.DataQueryFastPath;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ForcedToolFirstPolicy;
import com.pppp.zhimesh.common.platform.languagemodel.tool.LoopControlState;
import com.pppp.zhimesh.common.platform.languagemodel.tool.LoopProfileResolver;
import com.pppp.zhimesh.common.platform.languagemodel.tool.McpToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SuspensionSignal;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRoundExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.VerifyGate;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTokenBudget;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryWindow;
import com.pppp.zhimesh.platform.service.ModelHealthService;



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
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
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
import java.util.function.Supplier;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.CustomChatRequestParameterKeys.ENABLE_WEB_SEARCH;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.CustomChatRequestParameterKeys.ENABLE_THINKING;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.LLM_MAX_INPUT_TOKENS_DEFAULT;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.RESPONSE_FORMAT_TYPE_JSON_OBJECT;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_PARAMS_ERROR;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_LLM_SERVICE_DISABLED;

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
     * Tier1 判定调用的 max_output_tokens 上限（F3 由 64 调至 512）：max_tokens 是
     * 上限而非目标——守规矩模型输出「是/否」一个字，零增量成本；思考型判定模型需要
     * 输出空间，64 会被推理耗尽 → 空输出 → parseVerdict fail-open 恒通过 → Tier1
     * 系统性退化为 no-op。判定调用仍是独立小调用（design：命中可疑才花 ~1s，每问至多
     * 1 次），且异常一律 fail-open（见 {@link #runTier1Verdict}）
     * <p>
     * The max_output_tokens cap of the Tier1 verdict call (F3: raised from 64
     * to 512): max_tokens is a ceiling, not a target — a well-behaved model
     * emits a single 是/否 character at zero incremental cost; a thinking
     * verdict model needs output room, and 64 would be exhausted by reasoning
     * → empty output → parseVerdict's fail-open always passes → Tier1
     * systematically degrades into a no-op. The verdict remains a standalone
     * small call (design: ~1s paid only on suspicion, at most once per
     * question), and exceptions fail open anyway (see {@link #runTier1Verdict}).
     */
    static final int TIER1_VERDICT_MAX_OUTPUT_TOKENS = 512;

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
                // Tier1 判定调用（同步小调用）经 buildChatLLM 用本请求的模型装配参数
                // The Tier1 verdict call (a small synchronous call) uses this
                // request's model-builder properties via buildChatLLM
                .modelProperties(modelProperties)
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
        // 快路径命中哨兵：唯一会在此处增加深度的动作就是快路径注入成功
        // Fast-path-hit sentinel: the only action that raises the depth here is
        // a successful fast-path injection
        int toolCallDepthBeforeFastPath = innerStreamChatParam.getToolCallDepth();
        applyDataQueryFastPath(innerStreamChatParam, httpRequestParams, requestTools);
        // T4 循环控制接线①（指令注入，快路径之后）：LoopProfile 判档 + TOOL_FIRST 策略行
        // /DEEP 计划行的请求副本注入；快路径命中（深度被 +1）则整块跳过——快路径本身
        // 就是工具调用，天然满足 ForcedToolFirst。未生效（总闸关/非 agentic/恢复轮/无
        // MCP 工具）时什么都不注入、不建状态，路径与改造前逐字节一致
        // T4 loop-control wiring (directive injection, after the fast path):
        // LoopProfile resolution + the request-copy injection of the TOOL_FIRST
        // policy line / DEEP plan line; a fast-path hit (depth +1) skips the
        // whole block — the fast path is itself a tool call and trivially
        // satisfies ForcedToolFirst. When not engaged (master off / non-agentic
        // / a resumed round / no MCP tools) nothing is injected and no state is
        // built: the path stays byte-for-byte as before the change
        applyLoopControlDirectives(innerStreamChatParam, httpRequestParams, requestTools, toolCallDepthBeforeFastPath);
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
        // F1（正文缓冲）逐轮重判：命中缓冲态的轮先攒正文不直发（判定在发起 chat()
        // 之前，收敛点裁决 flush/discard）；其余轮显式清缓冲态——递归轮自行决定，
        // 无缓冲请求全程零改动
        // F1 (text buffering) re-judged each round: a buffering round accumulates
        // text without direct sends (decided before chat() is issued; the
        // convergence points rule flush / discard); every other round explicitly
        // clears the state — recursive rounds decide for themselves, and requests
        // without buffering are untouched end to end
        params.setPartialTextBuffered(shouldBufferPartialText(params));
        String traceId = TraceContext.current();
        params.getStreamingChatModel().chat(params.getChatRequest(), new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(PartialResponse response, PartialResponseContext context) {
                try (var scope = TraceContext.open(traceId)) {
                    SseManager.forwardWhileConnected(params.getSseUuid(), context.streamingHandle(),
                            () -> onPartialResponse(response.text()), () -> closeMcpClients(params.getMcpClients()));
                }
            }

            @Override
            public void onPartialResponse(String partialResponse) {
                try (var scope = TraceContext.open(traceId)) {
                    // F1：缓冲态命中 → 追加进缓冲不直发（打回轮的坏正文不出门）；否则
                    // 逐字节原样直发（与改造前完全一致）。onPartialThinking 不缓冲不动
                    // F1: in buffering state → append to the buffer without a direct
                    // send (the bounced round's bad text never leaves); otherwise
                    // stream byte-for-byte exactly as before. onPartialThinking is
                    // neither buffered nor touched.
                    if (params.isPartialTextBuffered()) {
                        params.getPartialTextBuffer().append(partialResponse);
                        return;
                    }
                    SseManager.parseAndSendPartialMsg(params.getSseUuid(), partialResponse);
                    // [语音功能已停用] 如需启用语音输出(TTS)，请取消下面一行的注释
                    // ttsOnPartialMessage(params, partialResponse);
                }
            }

            @Override
            public void onPartialThinking(PartialThinking partialThinking) {
                try (var scope = TraceContext.open(traceId)) {
                    SseManager.sendThinking(params.getSseUuid(), partialThinking.text());
                }
            }

            @Override
            public void onCompleteResponse(ChatResponse response) {
                try (var scope = TraceContext.open(traceId)) {
                    finishResponse(response);
                }
            }

            private void finishResponse(ChatResponse response) {
                AiMessage responseAiMessage = response.aiMessage();
                if (responseAiMessage.hasToolExecutionRequests()) {
                    // F1：工具分支开头先冲刷本轮缓冲正文，保持「文本先于工具事件」的
                    // 既有顺序；挂起轮在本分支内 suspendToolLoop 之前同样已冲刷。
                    // 缓冲为空（非缓冲轮/无正文轮）时是无害 no-op
                    // F1: flush this round's buffered text at the start of the
                    // tool branch, keeping the existing "text before tool events"
                    // order; a suspending round is likewise flushed here before
                    // suspendToolLoop. With an empty buffer (non-buffering
                    // rounds / no text this round) it is a harmless no-op.
                    flushPartialTextBuffer(params);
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
                    // T4 循环控制接线②（终答收敛）：nudge 打回 / Tier1 判词续环发生时
                    // 本轮不结算、交递归轮处理；未收敛才走正常完成路径。工具规格全程
                    // 保留（与 wrap-up 剥离工具不同），挂起/收尾轮内一切控制动作跳过
                    // T4 loop-control wiring (final-answer convergence): when the
                    // nudge bounce or the Tier1 verdict rejection loops again,
                    // this round does not settle — the recursive round takes
                    // over; otherwise the ordinary completion path runs. Tool
                    // specifications stay on throughout (unlike wrap-up, which
                    // strips them), and every control action is skipped inside
                    // suspension / toolless-wrap-up rounds
                    if (maybeLoopControlConvergence(params, response)) {
                        // F1：打回（nudge/Tier1 续环）→ 打回裁决（缓冲丢弃）已在
                        // recurseWithLoopFeedback 递归前执行（递归在收敛判定内部同步
                        // 跑完，回到此处时缓冲恒空）；此处兜底再清一次，正常流是无害
                        // no-op——被打回的坏答案不出门，SSE 与落库正文自此恒等
                        // F1: bounced (nudge / Tier1 loop) → the bounce ruling
                        // (buffer discard) already ran inside
                        // recurseWithLoopFeedback before the recursion (the
                        // recursion completes synchronously inside the
                        // convergence check, so on a normal return here the
                        // buffer is always empty); this is a backstop clear —
                        // a harmless no-op in the normal flow. The bounced bad
                        // answer never leaves, and SSE stays identical to the
                        // persisted answer from here on
                        discardPartialTextBuffer(params);
                        return;
                    }
                    // F1：接受（含收尾轮跳过控制动作的路径）→ 先冲刷缓冲（文本先于
                    // DONE/meta）再走正常完成；缓冲为空时是无害 no-op
                    // F1: accepted (including the wrap-up round's skip path) →
                    // flush the buffer first (text before DONE / meta), then the
                    // ordinary completion path; an empty buffer is a harmless
                    // no-op
                    flushPartialTextBuffer(params);
                    completeStreamingResponse(params, response);
                }
            }

            @Override
            public void onError(Throwable error) {
                try (var scope = TraceContext.open(traceId)) {
                    if (isGatewayQuotaRejection(error)) {
                        // A daily key limit says nothing about the health of the model.
                        error = new IllegalStateException(SpringUtil.getMessage("LLM_GATEWAY_QUOTA_EXCEEDED"));
                    } else {
                        recordInvocationFailure(error);
                    }
                    SseManager.errorAndShutdown(error, params.getSseUuid());
                    closeMcpClients(params.getMcpClients());
                }
            }
        });
    }

    private boolean isGatewayQuotaRejection(Throwable error) {
        if (!"argusgate".equals(aiModel.getPlatform())
                || !StringUtils.contains(error.getMessage(), "LLM_QUOTA_EXCEEDED")) {
            return false;
        }
        var body = JsonUtil.toJsonNode(error.getMessage());
        return body != null && "LLM_QUOTA_EXCEEDED".equals(body.at("/error/code").asText());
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
     * F1 本轮是否缓冲流式正文（innerStreamingChat 发起 chat() 前逐轮重判）：仅
     * TOOL_FIRST 档 depth==0 且非收尾轮缓冲——该轮可能在终答收敛点被 nudge 打回，
     * 已直发的正文无法撤回（两段粘连 + 与落库分叉）。FAST/DEEP/depth&gt;0/收尾轮/
     * 无循环控制请求（状态 null）不缓冲。已知残余（有界）：Tier1 在 depth&gt;0 轮
     * 打回仍是双答案拼接——罕见（要求工具轮后终答可疑且判定拒绝）且每问至多 1 次，
     * 本机制只消 nudge 主靶场景，depth&gt;0 轮照旧直发
     * <p>
     * Whether this round buffers its streaming text (re-judged before chat()
     * is issued in innerStreamingChat): only a TOOL_FIRST depth==0 non-wrap-up
     * round buffers — it may be bounced back by the nudge at the final-answer
     * convergence point, and text already streamed cannot be recalled (two
     * glued answers + a fork from the persisted one). FAST / DEEP /
     * depth&gt;0 / wrap-up rounds / requests without loop control (null state)
     * never buffer. Known bounded residual: a Tier1 rejection on a depth&gt;0
     * round still glues two answers — rare (requires a suspicious post-tool
     * answer AND a rejecting verdict) and capped at once per question; this
     * mechanism only eliminates the nudge's primary target, and depth&gt;0
     * rounds keep streaming directly.
     */
    private static boolean shouldBufferPartialText(InnerStreamChatParam params) {
        return null != params.getLoopControlState()
                && LoopProfileResolver.LoopProfile.TOOL_FIRST == params.getLoopControlState().getProfile()
                && params.getToolCallDepth() == 0
                && !params.isToollessFinalRound();
    }

    /**
     * F1 冲刷正文缓冲：缓冲内容一次性直发（parseAndSendPartialMsg 单次调用，保持
     * 「文本先于工具事件/DONE/meta」的既有顺序），随后清空并退出缓冲态（递归轮在
     * chat() 前重判自行决定）。缓冲为空时是无害 no-op——不直发、不改状态语义，
     * 无缓冲请求全程零改动
     * <p>
     * F1 flush of the text buffer: the buffered content is sent in one
     * parseAndSendPartialMsg call (keeping the existing "text before tool
     * events / DONE / meta" order), then cleared with the buffering state
     * exited (recursive rounds re-judge before their own chat() call). With an
     * empty buffer it is a harmless no-op — nothing is sent, and requests
     * without buffering are untouched end to end.
     */
    private void flushPartialTextBuffer(InnerStreamChatParam params) {
        if (params.getPartialTextBuffer().length() > 0) {
            SseManager.parseAndSendPartialMsg(params.getSseUuid(), params.getPartialTextBuffer().toString());
            params.getPartialTextBuffer().setLength(0);
        }
        params.setPartialTextBuffered(false);
    }

    /**
     * F1 丢弃正文缓冲：nudge/Tier1 打回时本轮（被打回）的坏正文一个字节都不出门——
     * 不打任何 SSE，SSE 流文本只含最终接受的那一份答案，与落库恒等；丢弃后同样退出
     * 缓冲态（递归轮重判）
     * <p>
     * F1 discard of the text buffer: when the nudge / Tier1 bounces the round,
     * not a single byte of the bounced bad text leaves — no SSE at all, so the
     * streamed text holds exactly one copy of the finally accepted answer and
     * stays identical to the persisted one; the buffering state is exited the
     * same way (recursive rounds re-judge).
     */
    private void discardPartialTextBuffer(InnerStreamChatParam params) {
        params.getPartialTextBuffer().setLength(0);
        params.setPartialTextBuffered(false);
    }

    /**
     * T4 流式入口的循环控制指令注入（装配处接线，快路径之后调用）：快路径命中
     * （深度被 +1）整块跳过——快路径本身已是工具调用，天然满足 ForcedToolFirst；
     * 否则 {@link #resolveLoopControlState} 判档，TOOL_FIRST/DEEP 且开关允许时按
     * {@link #appendLoopControlDirectives} 在请求副本的 system message 末尾追加指令行。
     * 状态随 InnerStreamChatParam 贯穿整条流式循环，供终答收敛点（nudge/Tier1）与
     * AGENTIC_LOOP_STATS 使用；状态不建 = 后续一切循环控制动作都不发生
     * <p>
     * The streaming entry's loop-control directive injection (assembly-point
     * wiring, called after the fast path): a fast-path hit (depth +1) skips
     * the whole block — the fast path is already a tool call and trivially
     * satisfies ForcedToolFirst; otherwise {@link #resolveLoopControlState}
     * resolves the profile and, for TOOL_FIRST / DEEP with the switch
     * allowing, {@link #appendLoopControlDirectives} appends the directive
     * line to the end of the request-copy's system message. The state rides
     * InnerStreamChatParam through the whole streaming loop for the
     * final-answer convergence points (nudge / Tier1) and AGENTIC_LOOP_STATS;
     * no state built means no loop-control action happens afterwards.
     */
    private void applyLoopControlDirectives(InnerStreamChatParam innerStreamChatParam,
                                            ChatModelRequest httpRequestParams,
                                            Map<String, ToolExecutor> requestTools,
                                            int toolCallDepthBeforeFastPath) {
        if (innerStreamChatParam.getToolCallDepth() > toolCallDepthBeforeFastPath) {
            return;
        }
        LoopControlState loopControlState = resolveLoopControlState(httpRequestParams, requestTools);
        if (null == loopControlState) {
            return;
        }
        innerStreamChatParam.setChatRequest(
                appendLoopControlDirectives(innerStreamChatParam.getChatRequest(), loopControlState));
        innerStreamChatParam.setLoopControlState(loopControlState);
    }

    /**
     * 循环控制状态判定（装配处一次，流式/阻塞两入口共用）：守卫链任一不满足即返回
     * null（本请求循环控制未生效，逐字节现状）——①总闸
     * loop-control-enabled；②非挂起恢复轮（恢复轮消息链来自检查点快照，注入会破坏
     * 配对且其 system message 已含原轮指令）；③agentic 装配信号（与 injectToolManifest
     * 同口径：builtinTools/approvalRequiredTools/argConstraints 任一非空）；④本请求
     * 装配了 MCP 工具（按执行器既有 isMcpTool() 判定，与清单行的分组口径一致——无
     * 工具可查时任何注入都是噪声）。通过后以用户原始问句判档（shortTermMemoryUserMessage
     * 优先、缺省回退 userMessage，与 data_query 快路径同口径）
     * <p>
     * Loop-control state resolution (once at assembly, shared by both
     * entries): any guard miss returns null (loop control not engaged for
     * this request, byte-for-byte status quo) — (1) the loop-control-enabled
     * master switch; (2) not a suspension-resumed round (a resumed round's
     * chain comes from the checkpoint snapshot — injection would break pairing,
     * and its system message already carries the original round's directives);
     * (3) the agentic assembly signal (the same caliber as injectToolManifest:
     * any of builtinTools / approvalRequiredTools / argConstraints non-empty);
     * (4) MCP tools wired for this request (keyed on the executors' existing
     * isMcpTool(), the manifest line's grouping caliber — with nothing to
     * query any injection is noise). On pass, the profile resolves from the
     * user's raw question (shortTermMemoryUserMessage first, falling back to
     * userMessage — the data_query fast path's convention).
     */
    LoopControlState resolveLoopControlState(ChatModelRequest httpRequestParams,
                                             Map<String, ToolExecutor> requestTools) {
        ZhiMeshProperties.Agent agentSettings = toolRoundExecutor.resolveAgentSettings();
        if (!agentSettings.isLoopControlEnabled()
                || null != httpRequestParams.getResumedMessages()
                || (null != httpRequestParams.getResumedToolCallDepth()
                && httpRequestParams.getResumedToolCallDepth() > 0)
                || !agenticAssemblyWired(httpRequestParams)
                || requestTools.values().stream().noneMatch(ToolExecutor::isMcpTool)) {
            return null;
        }
        String rawQuestion = StringUtils.isNotBlank(httpRequestParams.getShortTermMemoryUserMessage())
                ? httpRequestParams.getShortTermMemoryUserMessage()
                : httpRequestParams.getUserMessage();
        LoopProfileResolver.LoopProfile profile =
                LoopProfileResolver.resolve(rawQuestion, true, agentSettings.isForcedToolFirstEnabled());
        return new LoopControlState(profile, rawQuestion);
    }

    /**
     * 按判档结果在请求副本的 system message 末尾追加恰一行指令（照 injectToolManifest
     * 的「只改请求副本」模式，不回写 ChatModelRequest.systemMessage）：TOOL_FIRST →
     * ForcedToolFirstPolicy.SYSTEM_POLICY_LINE（动作 a）；DEEP →
     * LoopProfileResolver.DEEP_PLAN_DIRECTIVE_LINE（受 plan-directive-enabled 开关，
     * 关 = 不注入、其余行为不变）；FAST → 什么都不注入。messages 首元素非
     * SystemMessage 时跳过（与 injectToolManifest 的回退口径一致）
     * <p>
     * Appends exactly one directive line to the end of the request-copy's
     * system message per the resolved profile (the injectToolManifest
     * "request copy only" pattern — never written back to
     * ChatModelRequest.systemMessage): TOOL_FIRST → ForcedToolFirstPolicy.
     * SYSTEM_POLICY_LINE (action a); DEEP → LoopProfileResolver.
     * DEEP_PLAN_DIRECTIVE_LINE (gated by plan-directive-enabled — off skips
     * the injection and changes nothing else); FAST → nothing. Skipped when
     * the first element of messages is not a SystemMessage (the same fallback
     * caliber as injectToolManifest).
     */
    ChatRequest appendLoopControlDirectives(ChatRequest chatRequest, LoopControlState loopControlState) {
        if (null == loopControlState) {
            return chatRequest;
        }
        String directiveLine = null;
        switch (loopControlState.getProfile()) {
            case TOOL_FIRST -> directiveLine = ForcedToolFirstPolicy.SYSTEM_POLICY_LINE;
            case DEEP -> directiveLine = toolRoundExecutor.resolveAgentSettings().isPlanDirectiveEnabled()
                    ? LoopProfileResolver.DEEP_PLAN_DIRECTIVE_LINE : null;
            default -> {
                // FAST：现状路径，零注入
                // FAST: the status-quo path, zero injection
            }
        }
        if (null == directiveLine) {
            return chatRequest;
        }
        List<ChatMessage> messages = chatRequest.messages();
        if (messages.isEmpty() || !(messages.get(0) instanceof SystemMessage systemMessage)) {
            return chatRequest;
        }
        List<ChatMessage> injectedMessages = new ArrayList<>(messages);
        injectedMessages.set(0, SystemMessage.from(systemMessage.text() + "\n" + directiveLine));
        return ChatRequest.builder()
                .messages(injectedMessages)
                .parameters(chatRequest.parameters())
                .build();
    }

    /**
     * T4 流式终答收敛（onCompleteResponse else 分支的循环控制接线）：nudge 打回
     * （ForcedToolFirst 动作 b）与 Tier1 判词续环两道动作，任一发生即注入 UserMessage
     * + 递归并返回 true（工具规格保留，本请求 messages 副本追加，照 wrap-up 的注入
     * +递归形式但不剥离 tools）。守卫链：
     * <ul>
     *   <li>nudge：profile==TOOL_FIRST（等价于装配时 master/agentic/MCP/开关/特征全过）
     *       && 强制工具优先开关仍在 && 未用过（封顶 1）&& depth==0 && 无挂起信号 &&
     *       非 toollessFinalRound——不计深度（模型重答轮）；</li>
     *   <li>Tier1：verify-escalation 开关 && 未用过（封顶 1）&& (depth&gt;0 || nudge
     *       已用) && depth&lt;max-tool-iterations（续轮真能发生才判定，打满的强制收尾
     *       轮直接跳过——硬性守卫）&& 可疑信号命中；判定异常 fail-open 按通过处理。</li>
     * </ul>
     * 挂起信号在场或收尾轮：一切循环控制动作跳过（既有分支语义零改动），仅留
     * AGENTIC_LOOP_STATS 观测行；AGENTIC_LOOP_STATS 每问恰一行（真终答接受时打，
     * nudge/Tier1 续环轮不打），字段 profile/depth/nudge/tier1/forced
     * <p>
     * The streaming final-answer convergence (the loop-control wiring of the
     * onCompleteResponse else branch): two actions — the nudge bounce-back
     * (ForcedToolFirst action b) and the Tier1 verdict rejection loop. Any
     * hit injects a UserMessage, recurses, and returns true (tool
     * specifications kept; appended to this request's message copy, in the
     * wrap-up inject-and-recurse form but without stripping tools). Guards:
     * <ul>
     *   <li>nudge: profile==TOOL_FIRST (equivalent to master / agentic / MCP /
     *       switch / signature all passing at assembly) && the forced-tool-first
     *       switch still on && unused (capped at 1) && depth==0 && no suspension
     *       signal && not the toolless wrap-up round — depth unchanged (a
     *       model re-answer round);</li>
     *   <li>Tier1: the verify-escalation switch && unused (capped at 1) &&
     *       (depth&gt;0 || nudge used) && depth&lt;max-tool-iterations (judge only
     *       when the continued round can really happen; a cap-forced wrap-up
     *       round skips outright — a hard guard) && the suspicion signal hits;
     *       a failed verdict call fails open as a pass.</li>
     * </ul>
     * A suspension signal or the wrap-up round skips every loop-control
     * action (existing branch semantics untouched) and only leaves the
     * AGENTIC_LOOP_STATS line; the line prints exactly once per question (at
     * true final-answer acceptance — not on nudge/Tier1 looped rounds) with
     * the fields profile/depth/nudge/tier1/forced.
     */
    private boolean maybeLoopControlConvergence(InnerStreamChatParam params, ChatResponse response) {
        LoopControlState loopControlState = params.getLoopControlState();
        if (null == loopControlState) {
            return false;
        }
        ZhiMeshProperties.Agent agentSettings = toolRoundExecutor.resolveAgentSettings();
        if (!agentSettings.isLoopControlEnabled()) {
            // 总闸在请求中途被关：控制层整体退场（状态不再驱动任何动作）
            // The master was switched off mid-request: the layer steps out
            // entirely (the state drives no further action)
            return false;
        }
        if (params.isToollessFinalRound() || suspensionSignalPresent(params.getToolContext())) {
            // 收尾轮/挂起轮：一切循环控制动作跳过（既有分支语义零改动），仅留观测行
            // Wrap-up / suspension rounds: every loop-control action skipped
            // (existing branch semantics untouched), observability line only
            logAgenticLoopStats(loopControlState, params.getToolCallDepth());
            return false;
        }
        String finalAnswerText = response.aiMessage().text();
        // 动作 b（nudge）：tool_calls=0 收敛且个人数据特征命中（TOOL_FIRST 档）——打回一次
        // Action b (the nudge): converged with tool_calls=0 and the
        // personal-data signature hit (the TOOL_FIRST profile) — bounce once
        if (agentSettings.isForcedToolFirstEnabled()
                && loopControlState.getProfile() == LoopProfileResolver.LoopProfile.TOOL_FIRST
                && !loopControlState.isNudgeUsed()
                && params.getToolCallDepth() == 0) {
            loopControlState.setNudgeUsed(true);
            log.info("ForcedToolFirst nudge bounced a tool-less answer back into the loop, profile:{}, depth:{}",
                    loopControlState.getProfile(), params.getToolCallDepth());
            recurseWithLoopFeedback(params, response, ForcedToolFirstPolicy.NUDGE_MESSAGE, 0);
            return true;
        }
        // Tier1：可疑信号才花判定调用（每问至多 1 次，fail-open）
        // Tier1: the verdict call is paid only on suspicion (at most once per
        // question, fail-open)
        List<ToolCallTrace> traces = tracesOf(params.getToolContext());
        if (agentSettings.isVerifyEscalationEnabled()
                && !loopControlState.isTier1Used()
                && (params.getToolCallDepth() > 0 || loopControlState.isNudgeUsed())
                && params.getToolCallDepth() < agentSettings.getMaxToolIterations()
                && VerifyGate.isSuspicious(traces, finalAnswerText)) {
            boolean rejected = runTier1Verdict(loopControlState, traces, finalAnswerText,
                    // F2：判定模型经 Supplier 延迟构建，构建异常挪进 try 内 fail-open
                    // F2: the verdict model is built lazily via the Supplier so a
                    // build failure lands inside the try and fails open
                    () -> buildChatLLM(params.getModelProperties()));
            if (rejected) {
                recurseWithLoopFeedback(params, response, VerifyGate.VERDICT_REJECT_FEEDBACK,
                        params.getToolCallDepth() + 1);
                return true;
            }
        }
        logAgenticLoopStats(loopControlState, params.getToolCallDepth());
        return false;
    }

    /**
     * nudge/Tier1 判词的统一续环机械（流式）：本轮回答的 token 先按中间轮口径入账
     * （被回喂的轮是普通模型轮，不能漏记——挂起轮的「不入账、由合成收尾恰好入账」
     * 例外不适用此处），再把反馈文本作为 UserMessage 追加进请求副本并递归——工具
     * 规格保留（depthDelta 参数化：nudge 不计深度，Tier1 判词计入）。F1 打回裁决
     * 也在本机械内先行执行：递归在收敛判定内部同步跑完，缓冲丢弃必须发生在递归
     * 重判之前，否则递归轮会把被打回的正文一起攒进缓冲
     * <p>
     * The shared loop-continuation mechanics of the nudge / Tier1 verdict
     * feedback (streaming): the bounced round's tokens are recorded first
     * under the intermediate-round convention (a fed-back round is an
     * ordinary model round and must not be missed — the suspension round's
     * "skip here, settle exactly once via the synthesized wrap-up" exception
     * does not apply here), then the feedback text is appended to the request
     * copy as a UserMessage and the loop recurses — tool specifications kept
     * (depthDelta parameterized: the nudge counts no depth, the Tier1 verdict
     * does). The F1 bounce ruling also runs here first: the recursion
     * completes synchronously inside the convergence check, so the buffer
     * discard must precede the recursion's re-judgment — otherwise the
     * recursive round would accumulate the bounced text into its own buffer.
     */
    private void recurseWithLoopFeedback(InnerStreamChatParam params, ChatResponse response,
                                         String feedbackText, int depthDelta) {
        // F1：打回裁决先行——本轮（被打回）缓冲的坏正文在递归前丢弃，一个字节都不出门；
        // 递归轮在 chat() 前重判缓冲态、从空缓冲重新攒写（本机械是 nudge 与 Tier1 判词
        // 共用的唯一打回通道）
        // F1: the bounce ruling comes first — this (bounced) round's buffered
        // bad text is discarded before the recursion, not a single byte leaves;
        // the recursive round re-judges the buffering state before its chat()
        // call and starts from an empty buffer (this shared mechanics is the
        // only bounce channel of both the nudge and the Tier1 verdict)
        discardPartialTextBuffer(params);
        if (null != response && null != response.metadata() && null != response.metadata().tokenUsage()) {
            LLMTokenUtil.cacheTokenUsage(getStringRedisTemplate(), params.getUuid(),
                    response.metadata().tokenUsage());
        }
        params.setChatRequest(appendUserMessage(params.getChatRequest(), feedbackText));
        params.setToolCallDepth(params.getToolCallDepth() + depthDelta);
        innerStreamingChat(params);
    }

    /**
     * Tier1 判定调用（流式/阻塞共用机械）：构造 {@link VerifyGate} 判定 prompt，以
     * 小 max_tokens 的独立阻塞 ChatModel 调用判「终答是否有工具结果支撑」。判定模型
     * 经 {@code Supplier} 延迟供给（F2）——流式点为 buildChatLLM 的构建动作、阻塞点
     * 为已建 chatModel 的直通；构建与调用在同一 try 内，构建异常与调用异常走同一
     * fail-open（此前实参在 try 外求值，构建异常会逃逸 onCompleteResponse——SSE 无
     * DONE/ERROR 挂死 + closeMcpClients 不执行）。fail-open 契约（VerifyGate 类
     * 注释）：catch 全部异常按通过处理——判定模型不可用/超时/输出垃圾都不打断回答
     * 链路；判定调用是裸 ChatModel 调用，不入 adi_llm_call_record（design 已注明，
     * 仅日志）。tier1Used 在发起前置位：判定本身无论结论如何都消耗本问唯一一次判定
     * 机会
     * <p>
     * The Tier1 verdict call (shared mechanics for both paths): builds the
     * {@link VerifyGate} verdict prompt and asks a standalone blocking
     * ChatModel with a small max_tokens whether the final answer is supported
     * by the tool results. The verdict model is supplied lazily via a
     * {@code Supplier} (F2) — the streaming site supplies the buildChatLLM
     * build action, the blocking site passes its already-built chatModel
     * through; the build and the call share one try, so a build failure and a
     * call failure take the same fail-open (the argument used to be evaluated
     * outside the try, letting a build exception escape onCompleteResponse —
     * SSE hung with no DONE/ERROR and closeMcpClients never ran). Fail-open
     * contract (VerifyGate's class javadoc): every exception is caught and
     * treated as a pass — an unavailable or timing-out verdict model, or
     * garbage output, never breaks the answer path; the verdict call is a bare
     * ChatModel call, recorded into no adi_llm_call_record (noted in the
     * design, log-only). tier1Used is set before issuing: the call consumes
     * this question's only verdict chance regardless of its outcome.
     *
     * @return true = 判定不通过（应回喂判词续环） / true = verdict failed (feed
     * the reject feedback back for one more round)
     */
    private boolean runTier1Verdict(LoopControlState loopControlState, List<ToolCallTrace> traces,
                                    String finalAnswerText, Supplier<ChatModel> verdictModelSupplier) {
        loopControlState.setTier1Used(true);
        String verdictOutput;
        try {
            // F2：构建（流式点为 buildChatLLM）与调用同一 try——构建异常同样 fail-open，
            // 验证层不得成为回答链路的新故障点
            // F2: the build (buildChatLLM at the streaming site) and the call
            // share one try — a build failure fails open too; the verification
            // layer must never become a new failure point of the answer path
            ChatModel verdictModel = verdictModelSupplier.get();
            ChatResponse verdictResponse = verdictModel.chat(ChatRequest.builder()
                    .messages(List.of(UserMessage.from(VerifyGate.buildVerdictPrompt(
                            loopControlState.getRawQuestion(), traces, finalAnswerText))))
                    .parameters(ChatRequestParameters.builder()
                            .maxOutputTokens(TIER1_VERDICT_MAX_OUTPUT_TOKENS)
                            .build())
                    .build());
            verdictOutput = null != verdictResponse && null != verdictResponse.aiMessage()
                    ? verdictResponse.aiMessage().text() : null;
        } catch (Exception e) {
            // fail-open：判定调用的一切异常按通过处理，验证层不得成为回答链路的新故障点
            // Fail-open: every exception of the verdict call is treated as a
            // pass; the verification layer must never become a new failure
            // point of the answer path
            log.warn("Tier1 verdict call failed, failing open as supported, profile:{}, errorType:{}",
                    loopControlState.getProfile(), e.getClass().getSimpleName(), e);
            loopControlState.setTier1Outcome("pass");
            return false;
        }
        boolean supported = VerifyGate.parseVerdict(verdictOutput);
        loopControlState.setTier1Outcome(supported ? "pass" : "reject");
        log.info("Tier1 verdict resolved, supported:{}, profile:{}, traces:{}",
                supported, loopControlState.getProfile(), null != traces ? traces.size() : 0);
        return !supported;
    }

    /**
     * AGENTIC_LOOP_STATS 观测行（单行 INFO，风格照 INTENT_ROUTE_STATS）：每问在真
     * 终答接受（或收尾轮跳过控制动作）时打恰一行——profile 判档、depth 终态轮数、
     * nudge/tier1 是否用、forced 即 TOOL_FIRST 命中；状态不存在（非 agentic/总闸关/
     * 无 MCP 工具/快路径命中）不打，观测噪声与旧行为一致
     * <p>
     * The AGENTIC_LOOP_STATS observability line (single-line INFO, the
     * INTENT_ROUTE_STATS style): exactly one line per question at true final
     * acceptance (or when the wrap-up round skips the control actions) —
     * profile, the final depth, whether nudge/tier1 were used, forced being
     * the TOOL_FIRST hit; no state (non-agentic / master off / no MCP tools /
     * fast path hit) means no line, keeping observability noise at the old
     * level.
     */
    private static void logAgenticLoopStats(LoopControlState loopControlState, int toolCallDepth) {
        log.info("AGENTIC_LOOP_STATS profile:{}, depth:{}, nudge:{}, tier1:{}, forced:{}",
                loopControlState.getProfile(), toolCallDepth, loopControlState.isNudgeUsed(),
                null != loopControlState.getTier1Outcome() ? loopControlState.getTier1Outcome() : "unused",
                loopControlState.getProfile() == LoopProfileResolver.LoopProfile.TOOL_FIRST);
    }

    /**
     * 挂起信号在场判定（防御性）：终答收敛点原则上不会有活跃挂起信号（挂起走工具分支
     * 的合成收尾），但恢复轮残留/未来协作形态下宁可跳过控制动作也不误判
     * <p>
     * Suspension-signal presence test (defensive): a live signal should never
     * exist at the final-answer convergence points (suspensions take the tool
     * branch's synthesized wrap-up), but under a leftover from a resumed round
     * or a future collaborative shape, skipping the control actions beats
     * misjudging.
     */
    private static boolean suspensionSignalPresent(ToolContext toolContext) {
        return null != toolContext && null != toolContext.getSuspensionSignal();
    }

    /**
     * 轨迹收集器读取（null 安全，isSuspicious/buildVerdictPrompt 对 null 均安全）
     * <p>
     * Trace-collector accessor (null-safe; isSuspicious / buildVerdictPrompt
     * are both null-safe).
     */
    private static List<ToolCallTrace> tracesOf(ToolContext toolContext) {
        return null != toolContext ? toolContext.getToolTraces() : null;
    }

    /**
     * 反馈消息注入的请求副本构造（nudge 与 Tier1 判词共用）：messages 尾部追加一条
     * UserMessage，parameters 原样透传——工具规格保留，模型仍可继续调用工具
     * <p>
     * Builds the request copy for feedback injection (shared by the nudge and
     * the Tier1 verdict): one UserMessage appended to the tail of messages,
     * parameters passed through unchanged — tool specifications stay on and
     * the model may still call tools.
     */
    private static ChatRequest appendUserMessage(ChatRequest current, String feedbackText) {
        List<ChatMessage> messages = new ArrayList<>(current.messages());
        messages.add(UserMessage.from(feedbackText));
        return ChatRequest.builder()
                .messages(messages)
                .parameters(current.parameters())
                .build();
    }

    /**
     * 阻塞入口装配产物：请求 + 循环控制状态（未生效时状态为 null）。装配 =
     * discoverRequestTools → createChatRequest(双参) → injectToolManifest →
     * 循环控制指令注入，与流式入口（discover → 双参 createChatRequest →
     * injectToolManifest → applyLoopControlDirectives）同一注入口径；工具只发现一次
     * （MCP listTools 不重复调用）
     * <p>
     * The blocking entry's assembly product: the request plus the loop-control
     * state (null when not engaged). Assembly = discoverRequestTools →
     * createChatRequest(two-arg) → injectToolManifest → loop-control directive
     * injection, the same injection convention as the streaming entry
     * (discover → two-arg createChatRequest → injectToolManifest →
     * applyLoopControlDirectives); tools are discovered exactly once (no
     * repeated MCP listTools calls).
     */
    private record BlockingLoopControlAssembly(ChatRequest chatRequest, LoopControlState loopControlState) {
    }

    /**
     * 阻塞入口的请求装配（原单参 createChatRequest 的循环控制扩展版，唯一调用方是
     * {@link #chat}）：清单注入与循环控制注入共用一次工具发现的结果
     * <p>
     * The blocking entry's request assembly (the loop-control extension of the
     * former single-arg createChatRequest, whose only caller is {@link #chat}):
     * the manifest injection and the loop-control injection share one tool
     * discovery result.
     */
    private BlockingLoopControlAssembly createBlockingChatRequest(ChatModelRequest httpRequestParams) {
        Map<String, ToolExecutor> requestTools = discoverRequestTools(httpRequestParams);
        ChatRequest chatRequest = injectToolManifest(httpRequestParams, requestTools,
                createChatRequest(httpRequestParams, toolSpecifications(requestTools)));
        LoopControlState loopControlState = resolveLoopControlState(httpRequestParams, requestTools);
        if (null != loopControlState) {
            chatRequest = appendLoopControlDirectives(chatRequest, loopControlState);
        }
        return new BlockingLoopControlAssembly(chatRequest, loopControlState);
    }

    /**
     * T4 阻塞路径的终答收敛（流式 maybeLoopControlConvergence 的镜像，chat 首轮直答
     * 与 innerChatWithDepth 终答两处调用）：nudge 打回与 Tier1 判词续环发生时，把本
     * 轮 token 先按每轮恰好一次的口径入账，再以注入反馈后的请求续跑
     * innerChatWithDepth（工具规格保留；nudge 不计深度、Tier1 判词 +1）并返回其响应；
     * 未收敛返回 null（调用方照常入账并返回原响应）。挂起信号在场时跳过全部控制动作
     * （阻塞路径协作工具为内联回答，理论不可达，防御保留）
     * <p>
     * The blocking path's final-answer convergence (the mirror of the
     * streaming maybeLoopControlConvergence, called from chat's first-round
     * direct answer and innerChatWithDepth's final answer): on a nudge bounce
     * or a Tier1 verdict rejection, this round's tokens are recorded first
     * under the exactly-once-per-round convention, then innerChatWithDepth
     * continues with the feedback-injected request (tool specifications kept;
     * the nudge counts no depth, the Tier1 verdict +1) and its response is
     * returned; without convergence null is returned (the caller settles and
     * returns the original response as usual). A suspension signal skips all
     * control actions (the blocking path answers collaborative tools inline,
     * unreachable in theory — kept defensively).
     */
    private ChatResponse convergeBlockingFinalAnswer(String uuid, ChatModel chatModel,
                                                     ChatModelRequest chatModelRequest, ChatRequest chatRequest,
                                                     ToolContext toolContext, LoopControlState loopControlState,
                                                     int depth, ChatResponse response) {
        if (null == loopControlState) {
            return null;
        }
        if (suspensionSignalPresent(toolContext)) {
            logAgenticLoopStats(loopControlState, depth);
            return null;
        }
        ZhiMeshProperties.Agent agentSettings = toolRoundExecutor.resolveAgentSettings();
        if (!agentSettings.isLoopControlEnabled()) {
            return null;
        }
        String finalAnswerText = response.aiMessage().text();
        // 动作 b（nudge）：阻塞路径的 depth==0 终答（chat 首轮直答 / innerChatWithDepth
        // 首帧）同样可被打回一次
        // Action b (the nudge): the blocking path's depth==0 final answer
        // (chat's first-round direct answer / innerChatWithDepth's first
        // frame) can be bounced back once too
        if (agentSettings.isForcedToolFirstEnabled()
                && loopControlState.getProfile() == LoopProfileResolver.LoopProfile.TOOL_FIRST
                && !loopControlState.isNudgeUsed()
                && depth == 0) {
            loopControlState.setNudgeUsed(true);
            log.info("ForcedToolFirst nudge bounced a tool-less answer back into the loop, profile:{}, depth:{}",
                    loopControlState.getProfile(), depth);
            cacheTokenUsage(uuid, response);
            return innerChatWithDepth(uuid, chatModel, chatModelRequest,
                    appendUserMessage(chatRequest, ForcedToolFirstPolicy.NUDGE_MESSAGE),
                    toolContext, depth, loopControlState);
        }
        List<ToolCallTrace> traces = tracesOf(toolContext);
        if (agentSettings.isVerifyEscalationEnabled()
                && !loopControlState.isTier1Used()
                && (depth > 0 || loopControlState.isNudgeUsed())
                && depth < agentSettings.getMaxToolIterations()
                && VerifyGate.isSuspicious(traces, finalAnswerText)) {
            boolean rejected = runTier1Verdict(loopControlState, traces, finalAnswerText,
                    // F2：阻塞路径模型已建好，Supplier 直通——行为不变（构建环节不存在
                    // 失败面），仅统一机械
                    // F2: the blocking path's model is already built, so the
                    // Supplier passes it straight through — behavior unchanged
                    // (no build-failure surface exists), machinery unified only
                    () -> chatModel);
            if (rejected) {
                cacheTokenUsage(uuid, response);
                return innerChatWithDepth(uuid, chatModel, chatModelRequest,
                        appendUserMessage(chatRequest, VerifyGate.VERDICT_REJECT_FEEDBACK),
                        toolContext, depth + 1, loopControlState);
            }
        }
        logAgenticLoopStats(loopControlState, depth);
        return null;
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
        // T4 阻塞入口装配：清单注入 + 循环控制指令注入共用一次工具发现
        // T4 blocking-entry assembly: the manifest injection and the
        // loop-control injection share one tool discovery
        BlockingLoopControlAssembly assembly = createBlockingChatRequest(chatModelRequest);
        ChatRequest chatRequest = assembly.chatRequest();

        try {
            ChatResponse chatResponse = chatModel.chat(chatRequest);
            if (chatResponse.aiMessage().hasToolExecutionRequests()) {
                ChatResponse finalResponse = innerChat(params.getUuid(), chatModel, chatModelRequest, chatRequest,
                        createToolContext(params.getUser(), chatModelRequest), assembly.loopControlState());
                recordInvocationSuccess();
                return finalResponse;
            }

            // T4 阻塞首轮直答收敛（流式 onCompleteResponse else 分支的镜像点之一）：
            // depth==0 且 nudge 未用时 Tier1 守卫不可达，此处只会发生 nudge 打回
            // T4 blocking first-round direct-answer convergence (one mirror of
            // the streaming onCompleteResponse else branch): with depth==0 and
            // no nudge used yet the Tier1 guard is unreachable — only the
            // nudge bounce can happen here
            if (null != assembly.loopControlState()) {
                ChatResponse converged = convergeBlockingFinalAnswer(params.getUuid(), chatModel,
                        chatModelRequest, chatRequest, createToolContext(params.getUser(), chatModelRequest),
                        assembly.loopControlState(), 0, chatResponse);
                if (null != converged) {
                    recordInvocationSuccess();
                    return converged;
                }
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
     * @param loopControlState       循环控制层请求级状态（未生效为 null）/ Request-scoped
     *                               loop-control state (null when not engaged)
     * @return ChatResponse 聊天响应 / Chat response
     */
    private ChatResponse innerChat(String uuid, ChatModel chatModel, ChatModelRequest chatModelRequest, ChatRequest chatRequest, ToolContext toolContext, LoopControlState loopControlState) {
        return innerChatWithDepth(uuid, chatModel, chatModelRequest, chatRequest, toolContext, 0, loopControlState);
    }

    /**
     * 六参签名保留（无循环控制状态的等价入口）：存量反射调用方（token 记账、阻塞收尾
     * 等单测）按六参定位方法，语义 = loopControlState 传 null
     * <p>
     * The six-arg signature kept (the equivalent entry without loop-control
     * state): existing reflection callers (token accounting, blocking wrap-up
     * and other unit tests) resolve the method by six args; semantics =
     * loopControlState passed as null.
     */
    private ChatResponse innerChatWithDepth(String uuid, ChatModel chatModel, ChatModelRequest chatModelRequest, ChatRequest chatRequest, ToolContext toolContext, int depth) {
        return innerChatWithDepth(uuid, chatModel, chatModelRequest, chatRequest, toolContext, depth, null);
    }

    private ChatResponse innerChatWithDepth(String uuid, ChatModel chatModel, ChatModelRequest chatModelRequest, ChatRequest chatRequest, ToolContext toolContext, int depth, LoopControlState loopControlState) {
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
                // T4 观测：收尾轮跳过一切循环控制动作，仍打 AGENTIC_LOOP_STATS（每问一行）
                // T4 observability: the wrap-up round skips every loop-control
                // action yet still prints AGENTIC_LOOP_STATS (one line per question)
                if (null != loopControlState) {
                    logAgenticLoopStats(loopControlState, depth);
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
                        .build(), toolContext, depth + 1, loopControlState);
            }
            // T4 阻塞终答收敛（site 2，流式 else 分支的另一镜像点）：nudge/Tier1 续环
            // 发生时本响应的 token 已由 convergeBlockingFinalAnswer 恰好入账一次，直接
            // 返回续环响应；未收敛才走原入账+返回
            // T4 blocking final-answer convergence (site 2, the other mirror of
            // the streaming else branch): on a nudge/Tier1 loop this response's
            // tokens were already recorded exactly once by
            // convergeBlockingFinalAnswer — return the continued response;
            // otherwise the original settle-and-return runs
            ChatResponse converged = convergeBlockingFinalAnswer(uuid, chatModel, chatModelRequest,
                    chatRequest, toolContext, loopControlState, depth, chatResponse);
            if (null != converged) {
                return converged;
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
