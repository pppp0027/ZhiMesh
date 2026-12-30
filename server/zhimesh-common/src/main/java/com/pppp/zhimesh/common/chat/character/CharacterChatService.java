package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.service.AgentService;
import com.pppp.zhimesh.common.chat.service.CharacterMessageService;
import com.pppp.zhimesh.common.chat.service.CharacterService;
import com.pppp.zhimesh.common.chat.service.ChatContextResolver;
import com.pppp.zhimesh.common.chat.service.ConversationService;
import com.pppp.zhimesh.common.chat.service.PendingCheckpointService;
import com.pppp.zhimesh.common.chat.service.WorkflowNodeService;
import com.pppp.zhimesh.common.chat.service.WorkflowService;
import com.pppp.zhimesh.common.chat.helper.CharacterChatHelper;
import com.pppp.zhimesh.common.chat.helper.PromptUtil;
import com.pppp.zhimesh.common.chat.vo.AgentRequest;
import com.pppp.zhimesh.common.chat.vo.AgentResult;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.vo.SuspensionMeta;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.platform.service.FileService;
import com.pppp.zhimesh.common.platform.service.LLMCallRecordService;
import com.pppp.zhimesh.platform.service.SysConfigService;
import com.pppp.zhimesh.common.platform.service.UserDayCostService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.common.platform.vo.AudioInfo;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.UuidUtil;

import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.RefGraphDto;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.common.chat.entity.AgentPendingCheckpoint;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.CharacterMessage;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageToolCall;
import com.pppp.zhimesh.common.platform.entity.LLMCallRecord;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.common.chat.entity.Workflow;
import com.pppp.zhimesh.kernel.enums.ChatMessageRoleEnum;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.enums.LLMCallRecordSourceType;
import com.pppp.zhimesh.common.chat.enums.MemoryType;
import com.pppp.zhimesh.kernel.enums.PendingCheckpointKind;
import com.pppp.zhimesh.kernel.enums.WfIODataTypeEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.file.FileOperatorContext;
import com.pppp.zhimesh.platform.file.LocalFileUtil;
import com.pppp.zhimesh.common.platform.helper.AsrModelContext;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.helper.QuotaHelper;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.platform.rag.Bm25EvidenceRetriever;
import com.pppp.zhimesh.platform.rag.CompositeContentRetriever;
import com.pppp.zhimesh.platform.rag.GraphEvidenceRetriever;
import com.pppp.zhimesh.platform.rag.KnowledgeWrapperReferenceExtractor;
import com.pppp.zhimesh.platform.rag.VectorEvidenceRetriever;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ApprovalGrant;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ApprovalRequiredDecorator;
import com.pppp.zhimesh.common.platform.languagemodel.tool.CharacterToolPolicy;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ChatMessageSnapshotCodec;
import com.pppp.zhimesh.common.platform.languagemodel.tool.AskUserTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.RequestHumanApprovalTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SearchKnowledgeTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SuspensionSignal;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolExecutor;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRagContext;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageToolCallMapper;
import com.pppp.zhimesh.common.chat.memory.longterm.LongTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryWindow;
import com.pppp.zhimesh.common.chat.memory.vo.MemoryAddParam;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;

import com.pppp.zhimesh.kernel.util.NumberUtil;

import com.pppp.zhimesh.common.chat.workflow.WfNodeInputConfig;
import com.pppp.zhimesh.common.chat.workflow.WorkflowStarter;
import com.pppp.zhimesh.common.chat.workflow.def.WfNodeIO;
import com.pppp.zhimesh.common.chat.workflow.def.WfNodeIOText;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import ws.schild.jave.info.MultimediaInfo;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.*;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.A_CHARACTER_NOT_FOUND;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_MESSAGE_NOT_FOUND;

/**
 * Chat orchestration service: orchestrates the full SSE/blocking chat pipeline.
 *
 * <p>Agent = Character in execution. This service coordinates:
 * AgentService (LLM pipeline), CharacterService (Character data), CharacterMessageService (message CRUD).</p>
 *
 * <p>Dependency direction: CharacterChatService → AgentService → CharacterService → CharacterMessageService</p>
 */
@Slf4j
@Service
public class CharacterChatService {

    @Lazy
    @Resource
    private CharacterChatService self;

    @Resource
    private CharacterMessageService characterMessageService;

    @Resource
    private ChatContextResolver chatContextResolver;

    @Resource
    private ConversationService conversationService;

    @Resource
    private ShortTermMemoryService shortTermMemoryService;
    @Resource
    private ShortTermMemoryTurnCoordinator shortTermMemoryTurnCoordinator;

    @Resource
    private AgentService agentService;

    @Resource
    private QuotaHelper quotaHelper;

    @Resource
    private UserDayCostService userDayCostService;

    @Resource
    private SseManager sseManager;

    @Resource
    private FileService fileService;

    @Resource
    private AsyncTaskExecutor chatExecutor;

    @Resource
    private LongTermMemoryService longTermMemoryService;

    @Resource
    private LLMCallRecordService llmCallRecordService;

    @Resource
    private CharacterMessageToolCallMapper characterMessageToolCallMapper;

    @Resource
    private CharacterChatRetrievalService retrievalService;

    @Resource
    private CharacterChatCheckpointCoordinator checkpointCoordinator;

    @Resource
    private CharacterChatAgenticAssembler agenticAssembler;

    public SseEmitter sseAsk(AskReq askReq) {
        String sseUuid = UuidUtil.createShort();
        SseEmitter sseEmitter = new SseEmitter(SSE_TIMEOUT);
        User user = ThreadContext.getCurrentUser();
        if (!sseManager.checkOrComplete(user, sseUuid, sseEmitter)) { // 检查是否违反了速率控制和SSE并发控制
            return sseEmitter;
        }
        sseManager.startSse(user, sseUuid, sseEmitter, null); // 正式启动SSE
        try {
            self.asyncCheckAndChat(sseUuid, user, askReq);
        } catch (TaskRejectedException exception) {
            log.warn("Chat task rejected, userId:{}, sseUuid:{}", user.getId(), sseUuid);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, SpringUtil.getMessage("A_SYSTEM_BUSY"));
        }
        // 异步分派核心逻辑（加载角色，asr语音，知识库检索+记忆检索，prompt拼装，构建请求参数等）
        return sseEmitter; // 立刻返回SSE连接给前端
    }

    /**
     * Blocking chat: calls AgentService for the core pipeline, then persists messages to DB.
     */
    public Map<String, Object> blockingAsk(AskReq askReq) {
        User user = ThreadContext.getExistCurrentUser();
        ChatContext chatContext = chatContextResolver.resolve(user, askReq);
        try (ShortTermMemoryTurnCoordinator.TurnLease turnLease =
                     shortTermMemoryTurnCoordinator.acquire(chatContext.shortTermMemoryId(), null)) {
        Character character = chatContext.character();

        // Resolve and persist the model that will actually be used. External blocking requests
        // commonly omit modelPlatform/modelName; leaving them blank makes message persistence
        // unable to resolve ai_model_id even though LocalAgentService selected a valid fallback.
        AbstractLLMService llmService = LLMContext.getServiceOrDefault(
                askReq.getModelPlatform(), askReq.getModelName());
        askReq.setModelPlatform(llmService.getPlatform().getName());
        askReq.setModelName(llmService.getAiModel().getName());

        validateModelCapabilities(character, askReq, llmService);

        // Quota check
        AiModel aiModel = llmService.getAiModel();
        if (null != aiModel && !aiModel.getIsFree()) {
            ErrorEnum quotaError = quotaHelper.checkTextQuota(user);
            if (null != quotaError) {
                throw new BaseException(quotaError);
            }
        }

        // Build generic request and invoke via AgentService
        String questionUuid = UuidUtil.createShort();
        AgentRequest request = AgentRequest.builder()
                .characterUuid(character.getUuid())
                .memoryId(chatContext.shortTermMemoryId())
                .manageMemoryTurn(false)
                .modelPlatform(askReq.getModelPlatform())
                .modelName(askReq.getModelName())
                .inputText(askReq.getPrompt())
                .enableRag(true)
                .enableMcp(true)
                .enableWebSearch(true)
                .build();
        long llmStartTime = System.currentTimeMillis();
        AgentResult result = agentService.invoke(request, user, questionUuid);
        int llmDuration = NumberUtil.saturatedCastToInt(System.currentTimeMillis() - llmStartTime);

        // Persist messages to DB
        PromptMeta questionMeta = new PromptMeta(
                result.getInputTokens() != null ? result.getInputTokens() : 0, questionUuid);
        AnswerMeta answerMeta = AnswerMeta.builder()
                .inputTokens(result.getInputTokens() != null ? result.getInputTokens() : 0)
                .outputTokens(result.getOutputTokens() != null ? result.getOutputTokens() : 0)
                .duration(llmDuration)
                .uuid(UuidUtil.createShort())
                .build();
        LLMResponseContent responseContent = new LLMResponseContent(
                result.getThinking(), result.getAnswer(), null);
        responseContent.setCallId(result.getCallId());
        self.saveAfterAiResponse(chatContext, askReq, new ArrayList<>(), responseContent,
                questionMeta, answerMeta, null, llmService, result.getMemoryWindowMaxTokens(), null);

        // Build response
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message_id", questionUuid);
        data.put("answer", result.getAnswer());
        data.put("conversation_uuid", chatContext.conversation() == null ? null : chatContext.conversation().getUuid());
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", result.getInputTokens() != null ? result.getInputTokens() : 0);
        usage.put("completion_tokens", result.getOutputTokens() != null ? result.getOutputTokens() : 0);
        usage.put("total_tokens", (result.getInputTokens() != null ? result.getInputTokens() : 0)
                + (result.getOutputTokens() != null ? result.getOutputTokens() : 0));
        data.put("usage", usage);
        return data;
        }
    }

    private void validateModelCapabilities(Character character, AskReq askReq, AbstractLLMService llmService) {
        boolean webSearchRequested = Boolean.TRUE.equals(character.getIsEnableWebSearch());
        boolean webSearchSupported = Boolean.TRUE.equals(llmService.getAiModel().getIsSupportWebSearch())
                && llmService.supportsWebSearch();
        if (webSearchRequested && !webSearchSupported) {
            throw new BaseException(ErrorEnum.B_WEB_SEARCH_NOT_SUPPORTED);
        }
        if (CollectionUtils.isNotEmpty(askReq.getImageUrls())
                && !Arrays.stream(StringUtils.defaultString(llmService.getAiModel().getInputTypes()).split(","))
                .map(String::trim)
                .anyMatch("image"::equalsIgnoreCase)) {
            throw new BaseException(ErrorEnum.B_IMAGE_INPUT_NOT_SUPPORTED);
        }
    }

    private boolean checkModelQuota(String sseUuid, User user, AiModel aiModel) {
        try {
            // Character-count quota belongs to CharacterService creation paths so
            // existing Characters remain usable. Check quota against the model that
            // was actually selected after health-based fallback.
            if (null != aiModel && !aiModel.getIsFree()) {
                ErrorEnum errorMsg = quotaHelper.checkTextQuota(user);
                if (null != errorMsg) {
                    sseManager.sendErrorAndComplete(user.getId(), sseUuid, SpringUtil.getMessage(errorMsg.getInfo()));
                    return false;
                }
            }
        } catch (Exception e) {
            log.error("error", e);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, e.getMessage());
            return false;
        }
        return true;
    }

    @Async("chatExecutor")
    public void asyncCheckAndChat(String sseUuid, User user, AskReq askReq) {
        try {
            executeChat(sseUuid, user, askReq);
        } catch (Exception e) {
            log.error("Async chat pipeline failed, userId:{}, characterUuid:{}, conversationUuid:{}, sseUuid:{}",
                    user.getId(), askReq.getCharacterUuid(), askReq.getConversationUuid(), sseUuid, e);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, e.getMessage());
        }
    }

    private void executeChat(String sseUuid, User user, AskReq askReq) {
        log.info("asyncCheckAndChat,userId:{}", user.getId());
        // 1.解析会话和角色
        ChatContext chatContext;
        try {
            chatContext = chatContextResolver.resolve(user, askReq);
        } catch (Exception e) {
            log.warn("Chat context resolution failed, userId:{}, characterUuid:{}, conversationUuid:{}, sseUuid:{}",
                    user.getId(), askReq.getCharacterUuid(), askReq.getConversationUuid(), sseUuid, e);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, e.getMessage());
            return;
        }
        // 2.处理“重新生成”
        Character character = chatContext.character();
        if (StringUtils.isNotBlank(askReq.getRegenerateQuestionUuid())) {
            CharacterMessage originalQuestion = getRegeneratePrompt(chatContext, askReq.getRegenerateQuestionUuid());
            askReq.setPrompt(originalQuestion.getRemark());
            askReq.setProcessedPrompt(null);
            if (CollectionUtils.isEmpty(askReq.getImageUrls()) && StringUtils.isNotBlank(originalQuestion.getAttachments())) {
                askReq.setImageUrls(Arrays.asList(originalQuestion.getAttachments().split(",")));
            }
        }
        // 2.5 挂起恢复前置检查
        AgentPendingCheckpoint resumeCheckpoint = checkpointCoordinator.resolveResumeCheckpoint(chatContext, character, askReq);

        // 3.通知前端：正在分析问题
        SseManager.sendPartial(sseUuid, SSEEventName.STATE_CHANGED, SSEEventData.STATE_QUESTION_ANALYSING);
        // 4.如果是语音输入，将音频转成文本
        // [语音功能已停用] 如需启用语音输入(ASR)，请取消下面 if 块的注释
        /*
        if (StringUtils.isNotBlank(askReq.getAudioUuid())) {
            String path = fileService.getImagePath(askReq.getAudioUuid());
            String audioText = new AsrModelContext().audioToText(path);
            if (StringUtils.isBlank(audioText)) {
                sseManager.sendErrorAndComplete(user.getId(), sseUuid, SpringUtil.getMessage("B_ASR_PARSE_FAIL"));
                return;
            }
            askReq.setPrompt(audioText);
        }
        */
        // 5.选择实际LLM（包含健康检查与降级）
        AbstractLLMService llmService = LLMContext.getServiceOrDefault(askReq.getModelPlatform(), askReq.getModelName());
        askReq.setModelPlatform(llmService.getPlatform().getName());
        askReq.setModelName(llmService.getAiModel().getName());
        validateModelCapabilities(character, askReq, llmService);

        // 6.仅根据最终实际模型检查收费额度，避免免费模型降级到收费模型后漏检。
        if (!checkModelQuota(sseUuid, user, llmService.getAiModel())) {
            return;
        }
        // 6.5 挂起恢复装配（存在 ACTIVE 检查点时）
        CharacterChatCheckpointCoordinator.ResumeAssembly resumeAssembly = null;
        if (null != resumeCheckpoint) {
            resumeAssembly = checkpointCoordinator.tryResumeFromCheckpoint(
                    chatContext, character, askReq, resumeCheckpoint, llmService);
        }
        boolean resumed = null != resumeAssembly;

        boolean agenticEffective = agenticAssembler.isAgenticEffective(character);

        CharacterChatRetrievalService.RetrievalTurnContext retrievalContext = retrievalService.retrieveForTurn(
                resumed, agenticEffective, user, character, llmService, askReq.getPrompt(),
                chatContext.shortTermMemoryId(), askReq.getModelPlatform(), askReq.getModelName(), sseUuid);
        List<KbInfoResp> filteredKb = retrievalContext.filteredKb();
        List<AuthorizedKnowledgeBase> authorizedKbsForTools = retrievalContext.authorizedKbsForTools();
        Set<Long> allowedSystemKbIdsForTools = retrievalContext.allowedSystemKbIdsForTools();

        int answerContentType = getAnswerContentType(character, askReq);
        // [语音功能已停用] 如需启用语音输出(TTS)，请取消下面一行的注释
        // boolean answerToAudio = TtsUtil.needTts(llmService.getTtsSetting(), answerContentType);
        boolean answerToAudio = false; // 语音输出已停用：始终不追加口语化提示
        if (!resumed) {
            String processedPrompt = retrievalService.buildProcessedPrompt(
                    user, askReq.getPrompt(), answerToAudio, retrievalContext);
            if (!Objects.equals(askReq.getPrompt(), processedPrompt)) {
                askReq.setProcessedPrompt(processedPrompt);
            }
        }

        String questionUuid = StringUtils.isNotBlank(askReq.getRegenerateQuestionUuid()) ? askReq.getRegenerateQuestionUuid() : UuidUtil.createShort();
        // 9.5 检索结束即切换到"回答中"：覆盖 MCP 装配与模型首 token 之间的静默段
        // （可达数秒），此前前端会一直停留在"正在检索知识库"造成卡住假象；前端
        // state.responding 文案已就绪，通用 STATE_CHANGED 渲染直接消费
        // 9.5 Switch to "responding" as soon as retrieval ends: this covers the
        // silent window (seconds) of MCP assembly plus model TTFT, during which
        // the frontend otherwise keeps showing a stale "searching knowledge"
        // state. The state.responding i18n text already exists on the frontend
        // and the generic STATE_CHANGED rendering consumes it directly
        SseManager.sendPartial(sseUuid, SSEEventName.STATE_CHANGED, SSEEventData.STATE_RESPONDING);
        // 10.构造本次SSE调用上下文
        SseAskParam sseAskParam = new SseAskParam();
        sseAskParam.setUser(user);
        sseAskParam.setUuid(questionUuid);
        sseAskParam.setModelPlatform(askReq.getModelPlatform());
        sseAskParam.setModelName(askReq.getModelName());
        sseAskParam.setSseUuid(sseUuid);
        sseAskParam.setRegenerateQuestionUuid(askReq.getRegenerateQuestionUuid());
        sseAskParam.setAnswerContentType(answerContentType);
        // [语音功能已停用] 如需启用语音输出(TTS)，请取消下面 if 块的注释
        /*
        if (null != character.getAudioConfig() && null != character.getAudioConfig().getVoice()) {
            //如果对话配置了语音，则使用对话的语音配置
            sseAskParam.setVoice(character.getAudioConfig().getVoice().getParamName());
        }
        */
        // 11.装配System Message、短期记忆 + MCP等（恢复轮同样走正常装配——按当前配置
        // 新建 MCP 客户端/system prompt/工具集合；仅消息链与迭代深度被检查点覆盖）。
        // agentic 生效判定上移至此一次求值：身份行接线（仅 agentic 聊天路径注入，传给
        // buildChatRequestParams 的 callerIdentityApplicable 标记）与第 11.5 步
        // Agentic 分支共用同一变量同一口径
        // 11. Assemble System Message, short-term memory + MCP (resumed rounds
        // take the normal assembly too — fresh MCP clients / system prompt /
        // tool set per current config; only the message chain and iteration
        // depth are overridden by the checkpoint). The agentic-effectiveness
        // decision is hoisted here and computed once: the identity-line wiring
        // (agentic chat path only, passed as buildChatRequestParams'
        // callerIdentityApplicable flag) and the step-11.5 agentic branch share
        // this one variable and convention
        ChatModelRequest chatRequestParams = CharacterChatHelper.buildChatRequestParams(
                character, chatContext.shortTermMemoryId(),
                askReq.getProcessedPrompt() != null ? askReq.getProcessedPrompt() : askReq.getPrompt(),
                user, llmService, true, Boolean.TRUE.equals(character.getIsEnableWebSearch()), askReq.getImageUrls(),
                agenticEffective);
        chatRequestParams.setShortTermMemoryUserMessage(askReq.getPrompt());
        if (resumed) {
            chatRequestParams.setResumedMessages(resumeAssembly.resumedMessages());
            chatRequestParams.setResumedToolCallDepth(null != resumeCheckpoint.getToolCallDepth()
                    ? resumeCheckpoint.getToolCallDepth() : 0);
        }
        // 11.5 Agentic 分支装配
        ToolContext toolContext = agenticAssembler.assembleAgenticBranch(chatContext, character, user, askReq,
                filteredKb, authorizedKbsForTools, allowedSystemKbIdsForTools,
                llmService, resumeCheckpoint, resumed, sseAskParam, chatRequestParams, agenticEffective);
        // 12.设置temperature、是否返回思考等模型参数
        sseAskParam.setHttpRequestParams(chatRequestParams);
        sseAskParam.setModelProperties(
                ChatModelBuilderProperties.builder()
                        .temperature(character.getLlmTemperature())
                        .returnThinking(chatRequestParams.getReturnThinking())
                        .build()
        );
        ShortTermMemoryTurnCoordinator.TurnLease turnLease;
        try {
            turnLease = shortTermMemoryTurnCoordinator.acquire(
                    chatContext.shortTermMemoryId(), sseUuid);
        } catch (Exception exception) {
            log.warn("Unable to acquire short-memory turn lock, memoryId:{}, sseUuid:{}",
                    chatContext.shortTermMemoryId(), sseUuid, exception);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, exception.getMessage());
            return;
        }
        try {
            long llmStartTime = System.currentTimeMillis();
            // 13.发起流式LLM调用
            sseManager.call(llmService, sseAskParam, chatExecutor, (response, questionMeta, answerMeta) -> {
                response.setCallId(sseAskParam.getModelProperties().getCallId());
                turnLease.requireValid();
                answerMeta.setDuration(NumberUtil.saturatedCastToInt(System.currentTimeMillis() - llmStartTime));

                AudioInfo audioInfo = null;
                // [语音功能已停用] 如需启用语音输出(TTS)的音频落库，请取消下面 if 块的注释
                /*
                if (StringUtils.isNotBlank(response.getAudioPath())) {

                    audioInfo = new AudioInfo();
                    MultimediaInfo multimediaInfo = LocalFileUtil.getAudioFileInfo(response.getAudioPath());
                    if (null != multimediaInfo) {
                        audioInfo.setDuration((int) multimediaInfo.getDuration() / 1000);
                    }
                    audioInfo.setPath(response.getAudioPath());
                    //存储到数据库并返回真实的URL
                    ZhiMeshFile adiFile = fileService.saveFromPath(user, response.getAudioPath());
                    audioInfo.setUuid(adiFile.getUuid());
                    audioInfo.setUrl(FileOperatorContext.getFileUrl(adiFile));
                }
                */
                CharacterChatRetrievalService.MergedReferenceOutcome refOutcome =
                        retrievalService.mergeAndEvaluateReferences(retrievalContext, toolContext);
                List<RetrieverWrapper> effectiveRetrievers = refOutcome.effectiveRetrievers();
                KnowledgeTypedReferences effectiveKnowledgeRefs = refOutcome.effectiveKnowledgeRefs();
                answerMeta.setIsRefEmbedding(refOutcome.isRefEmbedding());
                answerMeta.setIsRefGraph(refOutcome.isRefGraph());
                answerMeta.setIsRefMemoryEmbedding(refOutcome.isRefMemoryEmbedding());
                answerMeta.setIsRefBm25(refOutcome.isRefBm25());
                // 仅当确有工具调用时随 meta 事件下发轨迹，非 Agentic 路径载荷形状不变
                if (null != toolContext && CollectionUtils.isNotEmpty(toolContext.getToolTraces())) {
                    answerMeta.setToolCalls(toolContext.getToolTraces());
                }
                SuspensionMeta suspensionMeta = checkpointCoordinator.buildSuspensionMeta(toolContext);
                if (null != suspensionMeta) {
                    answerMeta.setSuspension(suspensionMeta);
                }
                // 持久化后移到 sendComplete 之后：META 载荷（questionMeta/answerMeta/
                // audioInfo/conversationUuid）在 save 前已全部定形，save 对它们只读不写；
                // sendComplete 内部全捕获且必 unregister，不会因发送失败跳过 save。
                // 收益：用户先收到 [DONE]（省 ~1.4s 串行 DB 写的尾部），持久化失败只落
                // 日志——旧顺序里 save 抛异常会让 sendComplete 不执行、前端挂死
                // Persist AFTER sendComplete: the META payload (questionMeta/
                // answerMeta/audioInfo/conversationUuid) is fully shaped before the
                // save, which only reads it; sendComplete swallows its own errors and
                // always unregisters, so a failed send can never skip the save.
                // Benefit: the user receives [DONE] first (the ~1.4s serial DB-write
                // tail leaves the critical path); a persistence failure only logs —
                // in the old order a save exception skipped sendComplete and hung
                // the frontend.
                sseManager.sendComplete(user.getId(), sseUuid, questionMeta, answerMeta, audioInfo,
                        chatContext.conversation() == null ? null : chatContext.conversation().getUuid());
                try {
                    if (effectiveKnowledgeRefs != null) {
                        self.saveAfterAiResponse(chatContext, askReq, effectiveRetrievers, response,
                                questionMeta, answerMeta, audioInfo, llmService,
                                chatRequestParams.getMemoryWindowMaxTokens(), toolContext, effectiveKnowledgeRefs);
                    } else {
                        self.saveAfterAiResponse(chatContext, askReq, effectiveRetrievers, response,
                                questionMeta, answerMeta, audioInfo, llmService,
                                chatRequestParams.getMemoryWindowMaxTokens(), toolContext);
                    }
                } catch (Exception e) {
                    // 完成事件已送达后的持久化失败：记录并保留现场（SSE 通道已关，无从
                    // 通知前端），与 SseManager.sendComplete 的吞异常口径对齐
                    // Persistence failure after the completion event was delivered:
                    // log and keep state (the SSE channel is closed, nothing to
                    // notify) — mirrors SseManager.sendComplete's swallow posture
                    log.error("saveAfterAiResponse failed after sendComplete, userId:{}, sseUuid:{}",
                            user.getId(), sseUuid, e);
                }
            });
        } catch (Exception e) {
            turnLease.close();
            log.error("Chat pipeline failed, userId:{}, sseUuid:{}", user.getId(), sseUuid, e);
            sseManager.sendErrorAndComplete(user.getId(), sseUuid, e.getMessage());
        }
    }

    @Transactional
    public void saveAfterAiResponse(ChatContext chatContext, AskReq askReq, List<RetrieverWrapper> retrievers,
                                    LLMResponseContent response, PromptMeta questionMeta, AnswerMeta answerMeta,
                                    AudioInfo audioInfo, AbstractLLMService llmService,
                                    Integer memoryWindowMaxTokens, ToolContext toolContext) {
        saveAfterAiResponse(chatContext, askReq, retrievers, response, questionMeta, answerMeta,
                audioInfo, llmService, memoryWindowMaxTokens, toolContext, null);
    }

    @Transactional
    public void saveAfterAiResponse(ChatContext chatContext, AskReq askReq, List<RetrieverWrapper> retrievers,
                                    LLMResponseContent response, PromptMeta questionMeta, AnswerMeta answerMeta,
                                    AudioInfo audioInfo, AbstractLLMService llmService,
                                    Integer memoryWindowMaxTokens, ToolContext toolContext,
                                    KnowledgeTypedReferences knowledgeRefs) {
        User user = chatContext.user();
        Character character = chatContext.character();
        String prompt = askReq.getPrompt();
        String characterUuid = character.getUuid();
        String modelPlatform = askReq.getModelPlatform();
        String modelName = askReq.getModelName();
        AiModel aiModel = LLMContext.getAiModel(modelPlatform, modelName);

        //Check if regenerate question
        CharacterMessage promptMsg;
        if (StringUtils.isNotBlank(askReq.getRegenerateQuestionUuid())) {
            promptMsg = getRegeneratePrompt(chatContext, askReq.getRegenerateQuestionUuid());
        } else {
            //Save new question message
            CharacterMessage question = new CharacterMessage();
            question.setUserId(user.getId());
            question.setUuid(questionMeta.getUuid());
            question.setCharacterId(character.getId());
            question.setCharacterUuid(characterUuid);
            setConversationOwnership(question, chatContext);
            question.setMessageRole(ChatMessageRoleEnum.USER.getValue());
            question.setRemark(prompt);
            question.setProcessedRemark(askReq.getProcessedPrompt());
            question.setAiModelId(aiModel.getId());
            // [语音功能已停用] 如需启用语音输入(ASR)，请取消下面两行的注释
            // question.setAudioUuid(askReq.getAudioUuid());
            // question.setAudioDuration(askReq.getAudioDuration());
            question.setAttachments(String.join(",", askReq.getImageUrls()));
            characterMessageService.save(question);

            promptMsg = characterMessageService.lambdaQuery().eq(CharacterMessage::getUuid, questionMeta.getUuid()).one();

        }

        //save response message
        CharacterMessage aiAnswer = new CharacterMessage();
        aiAnswer.setUserId(user.getId());
        aiAnswer.setUuid(answerMeta.getUuid());
        aiAnswer.setCharacterId(character.getId());
        aiAnswer.setCharacterUuid(characterUuid);
        setConversationOwnership(aiAnswer, chatContext);
        aiAnswer.setMessageRole(ChatMessageRoleEnum.ASSISTANT.getValue());
        aiAnswer.setThinkingContent(Objects.toString(response.getThinkingContent(), ""));
        aiAnswer.setRemark(response.getContent());
        //TODO: If AI response content is non-compliant, store filtered version in processedRemark; frontend should prefer processedRemark over remark
        //aiAnswer.setProcessedRemark(filteredContent);
        // [语音功能已停用] 如需启用语音输出(TTS)，请取消下面两行的注释
        // aiAnswer.setAudioUuid(null == audioInfo ? "" : Objects.toString(audioInfo.getUuid(), ""));
        // aiAnswer.setAudioDuration(null == audioInfo ? 0 : audioInfo.getDuration());
        aiAnswer.setParentMessageId(promptMsg.getId());
        aiAnswer.setAiModelId(aiModel.getId());
        aiAnswer.setIsRefEmbedding(answerMeta.getIsRefEmbedding());
        aiAnswer.setIsRefGraph(answerMeta.getIsRefGraph());
        aiAnswer.setIsRefMemoryEmbedding(answerMeta.getIsRefMemoryEmbedding());
        aiAnswer.setIsRefBm25(answerMeta.getIsRefBm25());
        // 回答总耗时（毫秒）随助手消息落库，供 p50/p95 等延迟聚合（046 列）；
        // 与 meta 事件同源同值（SSE 轮与 blockingAsk 轮均在进入本方法前定值）
        // The total answer duration (ms) is persisted with the assistant message
        // for latency aggregation (column 046); same value the meta event
        // carries (both SSE and blockingAsk rounds set it before entering here)
        aiAnswer.setDurationMs(null == answerMeta.getDuration()
                ? null : answerMeta.getDuration().longValue());
        int answerContentType = getAnswerContentType(character, askReq);
        aiAnswer.setContentType(answerContentType);
        characterMessageService.save(aiAnswer);

        if (chatContext.conversation() != null) {
            if (characterMessageService.countByConversationId(chatContext.conversation().getId()) == 2) {
                conversationService.editTitle(user.getId(), chatContext.conversation().getUuid(),
                        StringUtils.substring(prompt, 0, 100));
            }
            conversationService.touch(chatContext.conversation().getId(), aiAnswer.getCreateTime());
        }

        //Save LLM call record
        LLMCallRecord callRecord = new LLMCallRecord();
        callRecord.setUuid(response.getCallId() != null ? response.getCallId() : UuidUtil.createShort());
        callRecord.setSourceType(LLMCallRecordSourceType.CHARACTER_CHAT.getValue());
        callRecord.setSourceId(aiAnswer.getId());
        callRecord.setUserId(user.getId());
        callRecord.setModelPlatform(modelPlatform);
        callRecord.setModelName(modelName);
        callRecord.setInputTokens(answerMeta.getInputTokens());
        callRecord.setOutputTokens(answerMeta.getOutputTokens());
        callRecord.setDuration(answerMeta.getDuration());
        llmCallRecordService.saveRecord(callRecord);

        createKnowledgeRefs(knowledgeRefs, user, aiAnswer.getId());
        createRef(retrievers, user, aiAnswer.getId());

        // Agentic 工具调用轨迹落库（retrievers 已是预检索+工具检索合并去重后的集合）
        saveToolCallTraces(toolContext, aiAnswer.getId());

        calcTodayCost(user, character, questionMeta, answerMeta, aiModel.getIsFree());

        //Short-term memory — 上下文恒启用（2026-09-24 产品决策：understandContextEnable
        //开关已下线，列保留不读），无条件 append Ai 轮记忆
        //Short-term memory — context is always on (2026-09-24 product decision:
        //the understandContextEnable toggle is retired, the column is kept but
        //never read), the Ai turn is appended unconditionally
        // reasoning_content is stored in AiMessage.thinking() via returnThinking(true),
        // and will be sent back to DeepSeek API via sendThinking(true) during multi-turn tool-call scenarios.
        // <p>
        // reasoning_content 通过 returnThinking(true) 存入 AiMessage.thinking()，
        // 并在多轮工具调用场景中通过 sendThinking(true) 自动回传 DeepSeek API。
        int maxTokens = memoryWindowMaxTokens != null && memoryWindowMaxTokens > 0
                ? memoryWindowMaxTokens
                : aiModel.getMaxInputTokens();
        TokenCountEstimator tokenCountEstimator = llmService.resolveTokenCountEstimator();
        ShortTermMemoryWindow.append(
                shortTermMemoryService,
                chatContext.shortTermMemoryId(),
                maxTokens,
                tokenCountEstimator,
                AiMessage.builder().text(response.getContent()).thinking(response.getThinkingContent()).build());

        if (!SpringUtil.getBean(MemoryRetrievalPolicy.class).shouldExtract(askReq.getPrompt())) {
            log.info("Skipping long-term memory extraction for a trivial turn, characterId:{}", character.getId());
            return;
        }

        // Prefer the current model for long-term memory; fall back to getFirstEnableAndFree()
        // if the current model does not support JSON structured output (e.g., vision models).
        // <p>
        // 长期记忆优先使用当前模型；如果当前模型不支持 JSON 结构化输出（如视觉模型），则降级到 getFirstEnableAndFree()。
        String memoryPlatform = modelPlatform;
        String memoryModelName = modelName;
        boolean memoryIsFreeToken = aiModel.getIsFree();
        boolean supportsJsonOutput = aiModel.getResponseFormatTypes() != null
                && aiModel.getResponseFormatTypes().contains("json_object");
        if (!supportsJsonOutput) {
            Optional<AbstractLLMService> fallback = LLMContext.getFirstEnableAndFree();
            if (fallback.isEmpty()) {
                log.warn("No available model supports JSON output, skipping long-term memory for characterId:{}", character.getId());
            } else {
                memoryPlatform = fallback.get().getPlatform().getName();
                memoryModelName = fallback.get().getAiModel().getName();
                memoryIsFreeToken = fallback.get().getAiModel().getIsFree();
                log.info("Current model {} does not support JSON output, using fallback model {} for long-term memory", modelName, memoryModelName);
                submitLongTermMemory(MemoryAddParam.builder()
                        .characterId(character.getId())
                        .modelPlatform(memoryPlatform)
                        .modelName(memoryModelName)
                        .userMessage(askReq.getPrompt())
                        .assistantMessage(response.getContent())
                        .user(user)
                        .isFreeToken(memoryIsFreeToken)
                        .sourceMsgId(aiAnswer.getId())
                        .sourceMessageTime(aiAnswer.getCreateTime())
                        .build());
            }
        } else {
            submitLongTermMemory(MemoryAddParam.builder()
                    .characterId(character.getId())
                    .modelPlatform(memoryPlatform)
                    .modelName(memoryModelName)
                    .userMessage(askReq.getPrompt())
                    .assistantMessage(response.getContent())
                    .user(user)
                    .isFreeToken(memoryIsFreeToken)
                    .sourceMsgId(aiAnswer.getId())
                    .sourceMessageTime(aiAnswer.getCreateTime())
                    .build());
        }
    }

    private void submitLongTermMemory(MemoryAddParam request) {
        try {
            longTermMemoryService.asyncAdd(request);
        } catch (TaskRejectedException exception) {
            // Long-term memory is best-effort and must never roll back the completed
            // chat response when the bounded background executor is saturated.
            log.warn("Long-term memory task rejected, characterId:{}, sourceMsgId:{}",
                    request.getCharacterId(), request.getSourceMsgId());
        }
    }

    private void calcTodayCost(User user, Character character, PromptMeta questionMeta, AnswerMeta answerMeta, boolean isFreeToken) {

        int todayTokenCost = answerMeta.getInputTokens() + answerMeta.getOutputTokens();
        try {
            // 用户级 token 累计；按 character 维度的 token 总量可在需要时从 llm_call_record 聚合得到。
            // <p>
            // User-level token accumulation. Character-level totals can be aggregated from
            // llm_call_record on demand.
            userDayCostService.appendCostToUser(user, todayTokenCost, isFreeToken);
        } catch (Exception e) {
            log.error("calcTodayCost error", e);
        }
    }

    private CharacterMessage getPromptMsgByQuestionUuid(String questionUuid, Long userId, Long characterId) {
        return characterMessageService.lambdaQuery()
                .eq(CharacterMessage::getUuid, questionUuid)
                .eq(CharacterMessage::getUserId, userId)
                .eq(CharacterMessage::getCharacterId, characterId)
                .eq(CharacterMessage::getParentMessageId, 0L)
                
                .oneOpt()
                .orElseThrow(() -> new BaseException(B_MESSAGE_NOT_FOUND));
    }

    private CharacterMessage getRegeneratePrompt(ChatContext chatContext, String questionUuid) {
        if (chatContext.conversation() != null) {
            return characterMessageService.getOwnedQuestionInConversation(
                    questionUuid, chatContext.conversation().getId(), chatContext.user().getId());
        }
        return getPromptMsgByQuestionUuid(
                questionUuid, chatContext.user().getId(), chatContext.character().getId());
    }

    private void setConversationOwnership(CharacterMessage message, ChatContext chatContext) {
        if (chatContext.conversation() == null) {
            return;
        }
        message.setConversationId(chatContext.conversation().getId());
        message.setConversationUuid(chatContext.conversation().getUuid());
    }

    private void createKnowledgeRefs(KnowledgeTypedReferences refs, User user, Long msgId) {
        if (refs == null) {
            return;
        }
        if (refs.hasVectorRefs()) {
            characterMessageService.createEmbeddingRefs(user, msgId, refs.toEmbeddingScoreMap());
        }
        if (refs.hasGraphRefs()) {
            characterMessageService.createGraphRefs(user, msgId, refs.graphRef().toRefGraphDto());
        }
        if (refs.hasBm25Refs()) {
            characterMessageService.createBm25Refs(user, msgId,
                    refs.bm25Ref().queryTerms(), refs.bm25Ref().hits());
        }
    }

    private void createRef(List<RetrieverWrapper> wrappers, User user, Long msgId) {
        if (CollectionUtils.isEmpty(wrappers)) {
            return;
        }
        for (RetrieverWrapper wrapper : wrappers) {
            if (RetrieveContentFrom.KNOWLEDGE_BASE.equals(wrapper.getContentFrom())) {
                for (ContentRetriever sourceRetriever : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                    if (sourceRetriever instanceof VectorEvidenceRetriever embeddingRetriever) {
                        characterMessageService.createEmbeddingRefs(user, msgId, embeddingRetriever.getRetrievedEmbeddingToScore());
                    } else if (sourceRetriever instanceof GraphEvidenceRetriever graphRetriever) {
                        characterMessageService.createGraphRefs(user, msgId, graphRetriever.getGraphRef());
                    } else if (sourceRetriever instanceof Bm25EvidenceRetriever bm25Retriever) {
                        characterMessageService.createBm25Refs(user, msgId,
                                bm25Retriever.getRetrievedTerms(), bm25Retriever.getRetrievedHits());
                    }
                }
            } else if (RetrieveContentFrom.CHARACTER_MEMORY.equals(wrapper.getContentFrom())) {
                for (ContentRetriever sourceRetriever
                        : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                    if (sourceRetriever instanceof VectorEvidenceRetriever memoryRetriever) {
                        characterMessageService.createMemoryRefs(user, msgId,
                                memoryRetriever.getRetrievedEmbeddingToScore(), MemoryType.SEMANTIC);
                    }
                }
            } else if (RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC.equals(wrapper.getContentFrom())) {
                for (ContentRetriever sourceRetriever
                        : CompositeContentRetriever.unwrap(wrapper.getRetriever())) {
                    if (sourceRetriever instanceof VectorEvidenceRetriever memoryRetriever) {
                        characterMessageService.createMemoryRefs(user, msgId,
                                memoryRetriever.getRetrievedEmbeddingToScore(), MemoryType.EPISODIC);
                    }
                }
            }
        }
    }

    /**
     * 把请求级工具调用轨迹批量落库到 adi_character_message_tool_call；
     * seq 沿用轨迹内已有的请求内序号，保持调用顺序
     * <p>
     * Persist the request-scoped tool-call traces into
     * adi_character_message_tool_call; seq reuses the in-request sequence
     * number carried by each trace, preserving call order.
     */
    private void saveToolCallTraces(ToolContext toolContext, Long messageId) {
        if (null == toolContext || CollectionUtils.isEmpty(toolContext.getToolTraces())) {
            return;
        }
        for (ToolCallTrace trace : toolContext.getToolTraces()) {
            CharacterMessageToolCall record = new CharacterMessageToolCall();
            record.setMessageId(messageId);
            record.setToolName(trace.getToolName());
            record.setArgs(trace.getArgs());
            record.setResultSummary(trace.getResultSummary());
            record.setDurationMs(trace.getDurationMs());
            record.setSuccess(trace.isSuccess());
            record.setSeq(trace.getSeq());
            characterMessageToolCallMapper.insert(record);
        }
    }

    /**
     * 获取响应内容类型
     *
     * @param character 对话
     * @param askReq    请求参数
     * @return 响应内容类型
     */
    private int getAnswerContentType(Character character, AskReq askReq) {
        int answerContentType = character.getAnswerContentType();
        //If response content type is auto and user input is audio, set response content type to audio
        //如果设置了响应内容类型为自动，并且用户输入是音频，则响应内容类型设置为音频
        // [语音功能已停用] 如需启用语音输入(ASR)自动切换音频输出，请取消下面 if 块的注释
        /*
        if (answerContentType == ZhiMeshConstant.CharacterConstant.ANSWER_CONTENT_TYPE_AUTO && StringUtils.isNotBlank(askReq.getAudioUuid())) {
            answerContentType = ZhiMeshConstant.CharacterConstant.ANSWER_CONTENT_TYPE_AUDIO;
        }
        */
        return answerContentType;
    }
}
