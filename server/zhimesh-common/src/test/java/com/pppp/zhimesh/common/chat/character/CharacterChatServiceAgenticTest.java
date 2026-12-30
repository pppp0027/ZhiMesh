package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.service.CharacterMessageService;
import com.pppp.zhimesh.common.chat.service.CharacterService;
import com.pppp.zhimesh.common.chat.service.ChatContextResolver;
import com.pppp.zhimesh.common.chat.service.WorkflowNodeService;
import com.pppp.zhimesh.common.chat.service.WorkflowService;
import com.pppp.zhimesh.platform.service.ModelHealthService;

import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageToolCall;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.common.chat.entity.Workflow;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.kernel.util.TriConsumer;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.RunWorkflowTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SearchKnowledgeTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolRagContext;
import com.pppp.zhimesh.common.chat.mapper.CharacterMessageToolCallMapper;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.platform.rag.Bm25EvidenceRetriever;
import com.pppp.zhimesh.platform.rag.CompositeContentRetriever;
import com.pppp.zhimesh.platform.rag.VectorEvidenceRetriever;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.platform.vo.RetrieverWrapper;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.vo.ToolCallTrace;
import com.pppp.zhimesh.common.chat.workflow.WfNodeInputConfig;
import com.pppp.zhimesh.common.chat.workflow.WorkflowStarter;
import com.pppp.zhimesh.common.chat.workflow.def.WfNodeIOText;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * T4 Agentic 分支的行为验证：isAgentic=false 时请求逐字节等价（回归锁）、
 * isAgentic=true 时注册 search_knowledge 并贯通 ToolContext、工具证据合并去重、
 * 轨迹落库参数、meta 载荷扩展；T2 追加兜底开关（default-agentic-enabled）与
 * tool_policy denylist 的注册门控矩阵。
 * <p>
 * Behavioral verification for the T4 agentic branch: byte-for-byte equivalence
 * when isAgentic=false (regression lock), search_knowledge registration and
 * ToolContext wiring when isAgentic=true, tool-evidence merge dedup, trace
 * persistence parameters, and the extended meta payload; T2 adds the
 * registration-gating matrix for the fallback switch (default-agentic-enabled)
 * and the tool_policy denylist.
 */
class CharacterChatServiceAgenticTest {

    private static final String SSE_UUID = "sse-agentic-test";
    private static final String MODEL_PLATFORM = "test-platform";
    private static final String MODEL_NAME = "test-model";

    private ApplicationContext context;
    private ApplicationContext previousContext;
    private List<AbstractLLMService> previousLlmServices;

    private CharacterChatService chatService;
    private CharacterChatRetrievalService retrievalService;
    private CharacterChatCheckpointCoordinator checkpointCoordinator;
    private CharacterChatAgenticAssembler agenticAssembler;
    private ChatContextResolver chatContextResolver;
    private CharacterService characterService;
    private SseManager sseManager;
    private CharacterMessageToolCallMapper toolCallMapper;
    private CharacterMessageService characterMessageService;
    private CharacterChatService self;
    private AbstractLLMService llmService;
    private EmbeddingModel embeddingModel;
    private WorkflowService workflowService;
    private WorkflowNodeService workflowNodeService;
    private WorkflowStarter workflowStarter;

    private User user;
    private Character character;
    private List<KbInfoResp> filteredKb;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        // ===== SpringUtil 上下文桩：sendPartial/getEntry 短路、retrieve 走 trivial 短路、模型路由健康 =====
        // SpringUtil context stub: sendPartial/getEntry short-circuit, retrieval
        // takes the trivial-turn shortcut, model routing is healthy
        context = mock(ApplicationContext.class);
        when(context.getBean(SseManager.class)).thenReturn(new SseManager());
        MemoryRetrievalPolicy memoryPolicy = mock(MemoryRetrievalPolicy.class);
        when(memoryPolicy.isTrivialTurn(anyString())).thenReturn(true);
        when(context.getBean(MemoryRetrievalPolicy.class)).thenReturn(memoryPolicy);
        when(context.getBean(ZhiMeshProperties.class)).thenReturn(new ZhiMeshProperties());
        ModelHealthService healthService = mock(ModelHealthService.class);
        when(healthService.isHealthy(anyString(), anyString())).thenReturn(true);
        when(context.getBean(ModelHealthService.class)).thenReturn(healthService);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);

        // ===== LLM 静态注册表：挂入一个健康可用的 mock 服务，结束后还原快照 =====
        // Static LLM registry: register one healthy mock service, restore the snapshot afterwards
        llmService = mock(AbstractLLMService.class);
        ModelPlatform platform = new ModelPlatform();
        platform.setName(MODEL_PLATFORM);
        when(llmService.getPlatform()).thenReturn(platform);
        AiModel aiModel = new AiModel();
        aiModel.setId(1L);
        aiModel.setName(MODEL_NAME);
        aiModel.setPlatform(MODEL_PLATFORM);
        aiModel.setIsEnable(true);
        aiModel.setIsFree(true);
        aiModel.setIsReasoner(false);
        aiModel.setMaxInputTokens(8192);
        when(llmService.getAiModel()).thenReturn(aiModel);
        previousLlmServices = List.copyOf(LLMContext.getAllServices());
        ReflectionTestUtils.setField(LLMContext.class, "healthService", null);
        LLMContext.addLLMService(llmService);

        // ===== 被测服务与依赖 / Service under test and its dependencies =====
        chatService = new CharacterChatService();
        chatContextResolver = mock(ChatContextResolver.class);
        characterService = mock(CharacterService.class);
        sseManager = mock(SseManager.class);
        toolCallMapper = mock(CharacterMessageToolCallMapper.class);
        characterMessageService = mock(CharacterMessageService.class);
        self = mock(CharacterChatService.class);
        embeddingModel = mock(EmbeddingModel.class);
        workflowService = mock(WorkflowService.class);
        workflowNodeService = mock(WorkflowNodeService.class);
        workflowStarter = mock(WorkflowStarter.class);

        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        retrievalService = new CharacterChatRetrievalService(characterService, embeddingModel, null);
        checkpointCoordinator = new CharacterChatCheckpointCoordinator(null, null, null);
        agenticAssembler = new CharacterChatAgenticAssembler(
                embeddingModel, workflowService, workflowNodeService, workflowStarter,
                null, null, checkpointCoordinator);
        ReflectionTestUtils.setField(chatService, "retrievalService", retrievalService);
        ReflectionTestUtils.setField(chatService, "checkpointCoordinator", checkpointCoordinator);
        ReflectionTestUtils.setField(chatService, "agenticAssembler", agenticAssembler);
        ReflectionTestUtils.setField(chatService, "chatContextResolver", chatContextResolver);
        ReflectionTestUtils.setField(chatService, "sseManager", sseManager);
        ReflectionTestUtils.setField(chatService, "characterMessageService", characterMessageService);
        ReflectionTestUtils.setField(chatService, "characterMessageToolCallMapper", toolCallMapper);
        ReflectionTestUtils.setField(chatService, "self", self);
        ReflectionTestUtils.setField(chatService, "quotaHelper", mock(com.pppp.zhimesh.common.platform.helper.QuotaHelper.class));
        ReflectionTestUtils.setField(chatService, "shortTermMemoryTurnCoordinator",
                new ShortTermMemoryTurnCoordinator(redisTemplate, new ZhiMeshProperties(),
                        mock(ScheduledExecutorService.class)));

        user = new User();
        user.setId(7L);
        user.setUuid("user-uuid-7");
        user.setLocale("zh-CN");

        character = new Character();
        character.setId(55L);
        character.setUuid("char-uuid");
        character.setAiSystemMessage("You are a helpful assistant.");
        // getAnswerContentType 直接拆箱实体字段，测试里给一个合法默认值
        // getAnswerContentType unboxes the entity field directly; give it a valid default here
        character.setAnswerContentType(0);

        KbInfoResp kb = new KbInfoResp();
        kb.setUuid("kb-uuid-a");
        kb.setTitle("KB-A");
        filteredKb = new ArrayList<>(List.of(kb));
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
        // 还原静态 LLM 注册表快照与健康缓存，避免污染其它测试类
        // Restore the static LLM registry snapshot and health cache to avoid leaking into other test classes
        ReflectionTestUtils.setField(LLMContext.class, "LLM_SERVICES", previousLlmServices);
        ReflectionTestUtils.setField(LLMContext.class, "healthService", null);
        // 清理 run_workflow 的递归标记，避免跨用例泄漏
        // Clear the run_workflow recursion flag to avoid cross-test leakage
        RunWorkflowTool.IN_RUN_WORKFLOW.remove();
    }

    // ==================== ask() 分支（回归锁 + Agentic 注册） ====================

    @Test
    void nonAgenticCharacterKeepsRequestUntouched() {
        // isAgentic 为 null 与显式 false 都不得构造 ToolContext / builtinTools（回归锁）
        // Both a null and an explicit false isAgentic must construct neither
        // ToolContext nor builtinTools (regression lock)
        // List.of 不接受 null 元素，用 Arrays.asList 承载 null/false 两种取值
        // List.of rejects null elements; use Arrays.asList to carry both null and false
        for (Boolean isAgentic : java.util.Arrays.asList(null, Boolean.FALSE)) {
            runExecuteChat(isAgentic, true, null);
        }

        ArgumentCaptor<SseAskParam> paramCaptor = ArgumentCaptor.forClass(SseAskParam.class);
        ArgumentCaptor<TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta>> callbackCaptor =
                ArgumentCaptor.forClass((Class) TriConsumer.class);
        verify(sseManager, times(2)).call(eq(llmService), paramCaptor.capture(), any(), callbackCaptor.capture());
        for (SseAskParam param : paramCaptor.getAllValues()) {
            assertThat(param.getHttpRequestParams().getBuiltinTools())
                    .as("isAgentic=null/false must not register builtin tools").isNull();
            assertThat(param.getToolContext())
                    .as("isAgentic=null/false must not build a tool context").isNull();
        }

        // 完成回调后 meta 也不携带 toolCalls（旧载荷形状不变）
        // After completion the meta carries no toolCalls either (legacy payload shape)
        AnswerMeta meta = AnswerMeta.builder().build();
        callbackCaptor.getValue().accept(new LLMResponseContent(null, "answer", null),
                new PromptMeta(1, "q-uuid"), meta);
        assertThat(meta.getToolCalls()).isNull();
        verify(self).saveAfterAiResponse(any(), any(), any(), any(), any(), any(), any(),
                any(), any(), eq((ToolContext) null));

        // 非 Agentic 路径连工作流可见性查询都不触发（零额外开销）
        // The non-agentic path never even triggers the workflow visibility query
        verifyNoInteractions(workflowService);
        verifyNoInteractions(workflowStarter);
    }

    @Test
    void agenticCharacterRegistersSearchKnowledgeToolWithContext() {
        // 有短期记忆ID：上下文恒启用（2026-09-24 产品决策，开关已下线），记忆接线恒存在，
        // 与预检索口径一致；T4 起 ask_user 恒注册、T5 起 request_human_approval 同口径
        // 恒注册（默认集 ∩ 策略 ∩ 可用性）
        // A short-memory id exists: context is always on (2026-09-24 product
        // decision, the toggle is retired) so the memory wiring always exists,
        // matching pre-retrieval; since T4 ask_user and since T5
        // request_human_approval are always registered (default set ∩ policy ∩
        // availability)
        runExecuteChat(Boolean.TRUE, true, "mem-1");

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools()).hasSize(3);
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools().get(0))
                .isInstanceOf(SearchKnowledgeTool.class);
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools().get(1))
                .isInstanceOf(com.pppp.zhimesh.common.platform.languagemodel.tool.AskUserTool.class);
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools().get(2))
                .isInstanceOf(com.pppp.zhimesh.common.platform.languagemodel.tool.RequestHumanApprovalTool.class);

        ToolContext toolContext = captured.param.getToolContext();
        assertThat(toolContext).isNotNull();
        assertThat(toolContext.getUser()).isSameAs(user);
        assertThat(toolContext.getCharacterId()).isEqualTo(55L);
        // 上下文恒启用：短期记忆ID恒接线（不再受 understandContextEnable 门控）
        // Context is always on: the short-term memory id is always wired
        // (no longer gated by understandContextEnable)
        assertThat(toolContext.getMemoryId()).isEqualTo("mem-1");
        assertThat(toolContext.getToolTraces()).isEmpty();
        assertThat(toolContext.getRefCollector()).isEmpty();

        ToolRagContext ragContext = toolContext.getRagContext();
        assertThat(ragContext).isNotNull();
        assertThat(ragContext.getFilteredKb()).isSameAs(filteredKb);
        assertThat(ragContext.getLlmService()).isSameAs(llmService);
        assertThat(ragContext.getEmbeddingModel()).isSameAs(embeddingModel);
    }

    @Test
    void agenticCharacterGatesOnAvailableKnowledgeBases() {
        // 开关打开但既无可检索知识库也无工作流可用：ask_user 与 request_human_approval
        // 恒可用（无外部依赖），上下文照常构造，ragContext 为 null（search_knowledge 未注册）
        // Switch on but neither a searchable KB nor a workflow exists: ask_user
        // and request_human_approval stay available (no external dependency),
        // the context is still built, and ragContext is null (search_knowledge
        // is not registered)
        runExecuteChat(Boolean.TRUE, false, null);

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.getClass().getSimpleName())
                .containsExactly("AskUserTool", "RequestHumanApprovalTool");
        assertThat(captured.param.getToolContext()).isNotNull();
        assertThat(captured.param.getToolContext().getRagContext()).isNull();
    }

    // ==================== run_workflow 注册门控 / run_workflow registration gating ====================

    @Test
    void agenticCharacterRegistersOnlyRunWorkflowWithoutKnowledgeBases() {
        // 开关打开、无知识库但有可调用工作流：注册 run_workflow + ask_user +
        // request_human_approval；ToolContext 可用但 ragContext 为 null（search_knowledge
        // 未注册，null ragContext 短路兼容保持）
        // Switch on, no KB but runnable workflows exist: run_workflow plus
        // ask_user plus request_human_approval are registered; the ToolContext
        // exists yet ragContext stays null (search_knowledge is not registered;
        // null-ragContext compatibility kept)
        runExecuteChat(Boolean.TRUE, false, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools()).hasSize(3);
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools().get(0))
                .isInstanceOf(RunWorkflowTool.class);
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools().get(1))
                .isInstanceOf(com.pppp.zhimesh.common.platform.languagemodel.tool.AskUserTool.class);
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools().get(2))
                .isInstanceOf(com.pppp.zhimesh.common.platform.languagemodel.tool.RequestHumanApprovalTool.class);

        ToolContext toolContext = captured.param.getToolContext();
        assertThat(toolContext).isNotNull();
        assertThat(toolContext.getUser()).isSameAs(user);
        assertThat(toolContext.getRagContext()).isNull();
    }

    @Test
    void agenticCharacterRegistersBothToolsWhenKnowledgeBasesAndWorkflowsAvailable() {
        // 知识库与工作流同时可用：四件内置工具（ask_user / request_human_approval）都注册
        // Both KBs and workflows available: all four builtin tools (ask_user /
        // request_human_approval included) are registered
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools()).hasSize(4);
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.getClass().getSimpleName())
                .containsExactly("SearchKnowledgeTool", "RunWorkflowTool", "AskUserTool",
                        "RequestHumanApprovalTool");
        // 有知识库时 ragContext 照常构造（既有断言语义不变）
        // ragContext is built as usual when KBs exist (existing semantics)
        assertThat(captured.param.getToolContext().getRagContext()).isNotNull();
    }

    // ==================== 兜底开关与 tool_policy / Fallback switch and tool policy ====================

    @Test
    void agenticFallbackSwitchOffKeepsRequestUntouchedDespiteCharacterFlag() {
        // zhimesh.agent.default-agentic-enabled=false：角色 is_agentic=true 也不生效——
        // 零注册、零 ToolContext、连工作流可见性查询都不触发（迁移 044 存量全开的回退
        // 路径，镜像 nonAgenticCharacterKeepsRequestUntouched 的回归锁写法）
        // zhimesh.agent.default-agentic-enabled=false: even an is_agentic=true
        // character stays non-agentic — zero registration, zero ToolContext, and
        // not even the workflow visibility query fires (the rollback path for
        // migration 044's wholesale flip, mirroring the regression-lock style
        // of nonAgenticCharacterKeepsRequestUntouched)
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getAgent().setDefaultAgenticEnabled(false);
        agenticAssembler = new CharacterChatAgenticAssembler(
                embeddingModel, workflowService, workflowNodeService, workflowStarter,
                null, properties, checkpointCoordinator);
        ReflectionTestUtils.setField(chatService, "agenticAssembler", agenticAssembler);
        runExecuteChat(Boolean.TRUE, true, null);

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .as("default-agentic-enabled=false must not register builtin tools").isNull();
        assertThat(captured.param.getToolContext())
                .as("default-agentic-enabled=false must not build a tool context").isNull();

        // 非 Agentic 路径连工作流可见性查询都不触发（零额外开销，行为回到改造前）
        // The non-agentic path never even triggers the workflow visibility query
        verifyNoInteractions(workflowService);
        verifyNoInteractions(workflowStarter);

        // 完成回调后 meta 也不携带 toolCalls（旧载荷形状不变）
        // After completion the meta carries no toolCalls either (legacy payload shape)
        AnswerMeta meta = AnswerMeta.builder().build();
        captured.callback.accept(new LLMResponseContent(null, "answer", null),
                new PromptMeta(1, "q-uuid"), meta);
        assertThat(meta.getToolCalls()).isNull();
    }

    @Test
    void agenticFallbackSwitchOnByDefaultMatchesLegacyAgenticBehavior() {
        // 开关默认 true（显式注入默认配置）：与改造前等价——知识库与工作流都在时
        // 两个内置工具照常注册
        // Switch on by default (explicitly injected default config): equivalent
        // to the pre-T2 behavior — both builtin tools register as usual when
        // KBs and workflows are both available
        agenticAssembler = new CharacterChatAgenticAssembler(
                embeddingModel, workflowService, workflowNodeService, workflowStarter,
                null, new ZhiMeshProperties(), checkpointCoordinator);
        ReflectionTestUtils.setField(chatService, "agenticAssembler", agenticAssembler);
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.getClass().getSimpleName())
                .containsExactly("SearchKnowledgeTool", "RunWorkflowTool", "AskUserTool",
                        "RequestHumanApprovalTool");
        assertThat(captured.param.getToolContext()).isNotNull();
    }

    @Test
    void toolPolicyDenylistRemovesRunWorkflowFromRegistration() {
        // tool_policy 摘掉 run_workflow：即使工作流可见也只注册 search_knowledge +
        // ask_user + request_human_approval
        // The tool_policy removes run_workflow: only search_knowledge plus
        // ask_user plus request_human_approval are registered even though
        // workflows are visible
        character.setToolPolicy("{\"builtinDenylist\":[\"run_workflow\"]}");
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.getClass().getSimpleName())
                .containsExactly("SearchKnowledgeTool", "AskUserTool", "RequestHumanApprovalTool");
        assertThat(captured.param.getToolContext()).isNotNull();
    }

    @Test
    void toolPolicyDenylistRemovesSearchKnowledgeFromRegistration() {
        // tool_policy 摘掉 search_knowledge：知识库可用也只注册 run_workflow + ask_user +
        // request_human_approval，ragContext 照常构造（null ragContext 短路兼容保持）
        // The tool_policy removes search_knowledge: only run_workflow plus
        // ask_user plus request_human_approval are registered even though KBs
        // are available; ragContext is still built (null-ragContext
        // short-circuit compatibility kept)
        character.setToolPolicy("{\"builtinDenylist\":[\"search_knowledge\"]}");
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.getClass().getSimpleName())
                .containsExactly("RunWorkflowTool", "AskUserTool", "RequestHumanApprovalTool");
        assertThat(captured.param.getToolContext().getRagContext()).isNotNull();
    }

    @Test
    void toolPolicyDenylistCanRemoveAskUserAlone() {
        // 策略单独摘掉 ask_user：协作提问能力被禁，检索/工作流/审批照常
        // A policy removing only ask_user: the collaborative questioning
        // capability is disabled while retrieval/workflows/approval stay
        character.setToolPolicy("{\"builtinDenylist\":[\"ask_user\"]}");
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.getClass().getSimpleName())
                .containsExactly("SearchKnowledgeTool", "RunWorkflowTool", "RequestHumanApprovalTool");
    }

    @Test
    void toolPolicyDenylistCanRemoveRequestHumanApprovalAlone() {
        // 策略单独摘掉 request_human_approval：显式审批工具被禁（MCP 需审批装饰器不受
        // 影响——它由 approvalRequiredMcpTools 另行装配），其余协作工具照常
        // A policy removing only request_human_approval: the explicit approval
        // tool is disabled (the MCP approval decorator is unaffected — it is
        // assembled separately from approvalRequiredMcpTools), the other
        // collaborative tools stay
        character.setToolPolicy("{\"builtinDenylist\":[\"request_human_approval\"]}");
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.getClass().getSimpleName())
                .containsExactly("SearchKnowledgeTool", "RunWorkflowTool", "AskUserTool");
    }

    @Test
    void approvalRequiredMcpToolsRideTheRequestParamsWhenPolicyMarksTools() {
        // tool_policy 标记需审批 MCP 工具：集合原样写入 ChatModelRequest.approvalRequiredTools
        // （装包审批装饰器由 AbstractLLMService.discoverRequestTools 按 discover 期工具命中
        // 处理，MCP 工具名不在此过滤）；与 denylist 共存时两键互不干扰
        // The tool_policy marks approval-required MCP tools: the set rides
        // ChatModelRequest.approvalRequiredTools as-is (wrapping with the
        // approval decorator is discoverRequestTools' job, matched against the
        // discovered tools — MCP tool names are not filtered here); alongside a
        // denylist the two keys never interfere
        character.setToolPolicy("{\"builtinDenylist\":[\"run_workflow\"],"
                + "\"approvalRequiredMcpTools\":[\"submit_expense_report\",\"send_external_email\"]}");
        runExecuteChat(Boolean.TRUE, true, null);

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getApprovalRequiredTools())
                .containsExactlyInAnyOrder("submit_expense_report", "send_external_email");
    }

    @Test
    void approvalRequiredToolsStayUnsetWithoutMarkersOrAgenticMode() {
        // 无标记（默认策略）或非 agentic（角色未开启）都保持 approvalRequiredTools=null：
        // 装配无审批门，行为回到现状（验收标准 1 的回退等价在审批维度的落法）
        // Neither a default policy (no markers) nor a non-agentic character sets
        // approvalRequiredTools: no gate is assembled and behavior stays as
        // before (acceptance criterion 1's rollback equality, approval dimension)
        runExecuteChat(Boolean.TRUE, true, null);
        character.setToolPolicy("{\"approvalRequiredMcpTools\":[\"submit_expense_report\"]}");
        runExecuteChat(Boolean.FALSE, true, null);

        ArgumentCaptor<SseAskParam> paramCaptor = ArgumentCaptor.forClass(SseAskParam.class);
        verify(sseManager, times(2)).call(eq(llmService), paramCaptor.capture(), any(), any());
        for (SseAskParam param : paramCaptor.getAllValues()) {
            assertThat(param.getHttpRequestParams().getApprovalRequiredTools()).isNull();
        }
    }

    @Test
    void argConstraintsRideTheRequestParamsWhenPolicyMarksTools() {
        // tool_policy 携带 argConstraints：约束映射原样写入
        // ChatModelRequest.argConstraints（沿 approvalRequiredTools 的同一请求参数通道；
        // 装包 ArgScopeDecorator 由 AbstractLLMService.discoverRequestTools 按 discover
        // 期工具命中处理）；与 denylist 共存时两键互不干扰
        // The tool_policy carries argConstraints: the map rides
        // ChatModelRequest.argConstraints as-is (the same request-params
        // channel as approvalRequiredTools; wrapping with ArgScopeDecorator is
        // discoverRequestTools' job, matched against the discovered tools);
        // alongside a denylist the two keys never interfere
        character.setToolPolicy("{\"builtinDenylist\":[\"run_workflow\"],"
                + "\"argConstraints\":{\"submit_leave_request\":{\"employee_name\":\"@caller\"},"
                + "\"create_ticket\":{\"reporter\":\"@caller\"}}}");
        runExecuteChat(Boolean.TRUE, true, null);

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getArgConstraints())
                .containsEntry("submit_leave_request", Map.of("employee_name", "@caller"))
                .containsEntry("create_ticket", Map.of("reporter", "@caller"))
                .hasSize(2);
    }

    @Test
    void argConstraintsStayUnsetWithoutMarkersOrAgenticMode() {
        // 无标记（默认策略）或非 agentic（角色未开启）都保持 argConstraints=null：装配无
        // 参数域门，行为回到现状（与 approvalRequiredTools 同口径的回退等价）
        // Neither a default policy (no markers) nor a non-agentic character sets
        // argConstraints: no argument-scope gate is assembled and behavior stays
        // as before (the same rollback equality as approvalRequiredTools)
        runExecuteChat(Boolean.TRUE, true, null);
        character.setToolPolicy("{\"argConstraints\":{\"submit_leave_request\":{\"employee_name\":\"@caller\"}}}");
        runExecuteChat(Boolean.FALSE, true, null);

        ArgumentCaptor<SseAskParam> paramCaptor = ArgumentCaptor.forClass(SseAskParam.class);
        verify(sseManager, times(2)).call(eq(llmService), paramCaptor.capture(), any(), any());
        for (SseAskParam param : paramCaptor.getAllValues()) {
            assertThat(param.getHttpRequestParams().getArgConstraints()).isNull();
        }
    }

    @Test
    void identityLineInjectedOnAgenticChatPathOnly() {
        // 身份行接线（design 契约「仅 agentic 生效路径」）：agentic 生效 + identity
        // 开关默认开 + 用户可解析 → system message 尾部追加身份行（日期之后）；同一
        // 用户 + 非 agentic 角色 → 不追加任何字符，逐字节回到改造前（= agentic 形态
        // 去掉身份行那一行）；AgentNode 侧由 LocalAgentService 恒传 false 承担
        // Identity-line wiring (the design contract "agentic-effective path
        // only"): agentic effective + the identity switch on by default + a
        // resolvable user → the system message ends with the identity line
        // (after the date line); the same user with a non-agentic character →
        // nothing appended, byte-for-byte pre-change (= the agentic shape minus
        // the identity line); the AgentNode side is carried by LocalAgentService
        // passing a hard-coded false
        user.setName("李四");
        runExecuteChat(Boolean.TRUE, true, null);
        runExecuteChat(Boolean.FALSE, true, null);

        ArgumentCaptor<SseAskParam> paramCaptor = ArgumentCaptor.forClass(SseAskParam.class);
        verify(sseManager, times(2)).call(eq(llmService), paramCaptor.capture(), any(), any());
        String agenticSystemMessage = paramCaptor.getAllValues().get(0).getHttpRequestParams().getSystemMessage();
        String nonAgenticSystemMessage = paramCaptor.getAllValues().get(1).getHttpRequestParams().getSystemMessage();

        String identityLine = "当前对话用户：李四。以该身份理解\"我/本人\"的指代；"
                + "为其办理业务时以其姓名填写员工姓名类参数。";
        assertThat(agenticSystemMessage).endsWith(identityLine);
        assertThat(agenticSystemMessage.indexOf("当前日期："))
                .isLessThan(agenticSystemMessage.indexOf("当前对话用户：李四"));
        assertThat(nonAgenticSystemMessage).doesNotContain("当前对话用户");
        // 字节级口径：非 agentic = agentic 去掉「\n+身份行」，两者其余部分逐字节一致
        // The byte-level convention: non-agentic = agentic minus the "\n +
        // identity line", everything else byte-identical
        assertThat(agenticSystemMessage).isEqualTo(nonAgenticSystemMessage + "\n" + identityLine);
    }

    @Test
    void toolPolicyDenylistRemovingAllBuiltinToolsSkipsAgenticContext() {
        // 四件内置工具都被摘掉：注册集为空 → 回到非 agentic 行为（不构造上下文、
        // 不注册任何工具）；这是 ask_user/request_human_approval 恒可用后唯一的
        // 非 agentic 回退情形
        // All four builtin tools removed: the registration set is empty →
        // back to non-agentic behavior (no context, no tools); with ask_user /
        // request_human_approval always available this is the only remaining
        // non-agentic fallback
        character.setToolPolicy("{\"builtinDenylist\":[\"search_knowledge\",\"run_workflow\",\"ask_user\",\"request_human_approval\"]}");
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools()).isNull();
        assertThat(captured.param.getToolContext()).isNull();
    }

    @Test
    void invalidToolPolicyJsonRegistersBothToolsFailSafe() {
        // 非法 tool_policy JSON：fail-safe 回默认策略（全允许），不阻断聊天
        // Invalid tool_policy JSON: fail-safe back to the default policy
        // (allow all), never blocking the chat
        character.setToolPolicy("{\"builtinDenylist\":[\"run_workflow\"");
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)), Map.of());

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.getClass().getSimpleName())
                .containsExactly("SearchKnowledgeTool", "RunWorkflowTool", "AskUserTool",
                        "RequestHumanApprovalTool");
    }

    @Test
    void registeredRunWorkflowToolResolvesTitleToVisibleWorkflowAndWrapsInput() throws Exception {
        // 端到端接线：ask() 把 Workflow+起始节点文本输入定义映射进工具可见清单；被注册的
        // 工具按标题精确命中 uuid，并把 input 包装成起始节点期望的 ObjectNode 形状
        // （maxLength=10 超长先行截断），输出按固定格式包装
        // End-to-end wiring: ask() maps Workflow + start-node TEXT defs into the
        // tool catalog; the registered tool resolves the title to the uuid and
        // wraps input into the ObjectNode shape the start node expects
        // (pre-truncated at maxLength=10), and wraps the output in the fixed format
        runExecuteChat(Boolean.TRUE, true, null,
                List.of(workflow("周报生成", "wf-uuid-1", 1L)),
                Map.of(1L, textStartInputConfig("var_user_input", 10)));

        SseAskParamCapture captured = captureAskParam();
        RunWorkflowTool tool = (RunWorkflowTool) captured.param.getHttpRequestParams().getBuiltinTools().stream()
                .filter(item -> item instanceof RunWorkflowTool)
                .findFirst().orElseThrow();

        Map<String, Object> blockingResult = new LinkedHashMap<>();
        blockingResult.put("task_id", "rt-1");
        blockingResult.put("status", "completed");
        blockingResult.put("outputs", textOutputs("output", "周报正文"));
        when(workflowStarter.blocking(eq(user), eq("wf-uuid-1"), any())).thenReturn(blockingResult);

        String result = tool.execute(ToolExecutionRequest.builder()
                        .id("req-1").name(RunWorkflowTool.NAME)
                        .arguments("{\"workflowTitle\":\" 周报生成 \",\"input\":\"这一段素材超过十个字符肯定被截断\"}")
                        .build(),
                captured.param.getToolContext());

        assertThat(result).isEqualTo("工作流《周报生成》执行完成，输出如下：\n周报正文");

        ArgumentCaptor<List> inputsCaptor = ArgumentCaptor.forClass(List.class);
        verify(workflowStarter).blocking(eq(user), eq("wf-uuid-1"), inputsCaptor.capture());
        List<?> inputs = inputsCaptor.getValue();
        assertThat(inputs).hasSize(1);
        ObjectNode userInput = (ObjectNode) inputs.get(0);
        assertThat(userInput.get("name").asText()).isEqualTo("var_user_input");
        assertThat(userInput.get("content").get("type").asInt()).isEqualTo(1);
        // maxLength=10：超长输入被先行硬截断（起始节点校验超长直接判非法）
        // maxLength=10: the oversized input is hard-truncated first
        assertThat(userInput.get("content").get("value").asText()).hasSize(10);
    }

    @Test
    void runWorkflowInternalTimeoutAlwaysFiresBeforeOuterGuardrail() {
        // 内部等待上限必须严格小于外层 guardrail（tool-timeout-ms）：否则外层先
        // cancel(true) 打断池线程的 join，"仍在执行中"摘要退化为工具失败。低超时
        // 配置（8s）下内部应为 3s，而不是被 10s 下限抬到外层之后
        // The internal wait cap must stay strictly below the outer guardrail
        // (tool-timeout-ms): otherwise the outer cancel(true) interrupts the pool
        // thread's join first and the "still running" summary degrades into a tool
        // failure. At a low timeout config (8s) the cap must be 3s, not lifted
        // past the outer timeout by a 10s floor
        ZhiMeshProperties properties = new ZhiMeshProperties();
        properties.getAgent().setToolTimeoutMs(8000);
        CharacterChatAgenticAssembler assembler = new CharacterChatAgenticAssembler(
                embeddingModel, workflowService, workflowNodeService, workflowStarter,
                null, properties, checkpointCoordinator);

        long internalMs = assembler.resolveRunWorkflowInternalTimeoutMs();

        assertThat(internalMs).isEqualTo(3000L);
    }

    /** 构造 blocking 输出 ObjectNode：{paramName: {type, title, value}} / Build the blocking outputs node */
    private static ObjectNode textOutputs(String paramName, String value) {
        ObjectNode content = JsonUtil.createObjectNode();
        content.put("type", 1);
        content.put("title", "输出");
        content.put("value", value);
        ObjectNode outputs = JsonUtil.createObjectNode();
        outputs.set(paramName, content);
        return outputs;
    }

    @Test
    void agenticToolContextCarriesMemoryIdWithContextAlwaysOn() {
        // 上下文恒启用（2026-09-24 产品决策：开关已下线，列保留不读）：
        // 存量"显式开开关"的用例保留，语义等价于恒接线
        // Context is always on (2026-09-24 product decision: the toggle is
        // retired, the column kept but never read): this legacy
        // "flag explicitly on" case stays, now equivalent to always wired
        character.setUnderstandContextEnable(true);
        runExecuteChat(Boolean.TRUE, true, "mem-1");

        SseAskParamCapture captured = captureAskParam();
        assertThat(captured.param.getToolContext()).isNotNull();
        assertThat(captured.param.getToolContext().getMemoryId()).isEqualTo("mem-1");
    }

    @Test
    void completedAnswerFillsToolCallsAndLightsRefFlagFromToolEvidence() {
        runExecuteChat(Boolean.TRUE, true, null);
        SseAskParamCapture captured = captureAskParam();
        ToolContext toolContext = captured.param.getToolContext();

        // 模拟工具循环的产出：一次 search_knowledge 轨迹 + 一条知识库向量命中
        // Simulate tool-loop output: one search_knowledge trace and one KB vector hit
        toolContext.getToolTraces().add(ToolCallTrace.builder()
                .seq(0).toolName("search_knowledge").args("{\"query\":\"对比A和B\"}")
                .resultSummary("[来源: KB-A] 片段").durationMs(120L).success(true).build());
        Map<String, Double> toolHits = new HashMap<>(Map.of("kb-emb-tool", 0.91D));
        RetrieverWrapper toolWrapper = kbWrapper(toolHits);
        toolContext.getRefCollector().add(toolWrapper);

        AnswerMeta meta = AnswerMeta.builder().build();
        captured.callback.accept(new LLMResponseContent(null, "answer", null),
                new PromptMeta(1, "q-uuid"), meta);

        // 工具命中点亮 is_ref_embedding；meta 携带轨迹
        // The tool hit lights is_ref_embedding; the meta carries the trace
        assertThat(meta.getIsRefEmbedding()).isTrue();
        assertThat(meta.getToolCalls()).extracting(ToolCallTrace::getToolName, ToolCallTrace::getSeq)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("search_knowledge", 0));

        // 落库收到合并后的证据集合与同一 ToolContext
        // Persistence receives the merged evidence set and the same ToolContext
        ArgumentCaptor<List> retrieversCaptor = ArgumentCaptor.forClass(List.class);
        verify(self).saveAfterAiResponse(any(), any(), retrieversCaptor.capture(), any(), any(), eq(meta),
                any(), any(), any(), eq(toolContext));
        assertThat(retrieversCaptor.getValue()).contains(toolWrapper);
        // 回调内不直接落引用，持久化统一走 saveAfterAiResponse
        // The callback itself never persists refs; persistence goes through saveAfterAiResponse only
        verify(characterMessageService, never()).createEmbeddingRefs(any(), any(), any());
    }

    // ==================== 轨迹落库 / Trace persistence ====================

    @Test
    void saveToolCallTracesPersistsAllTracesWithMessageIdAndSeqOrder() {
        ToolContext toolContext = ToolContext.builder().toolTraces(new ArrayList<>(List.of(
                ToolCallTrace.builder().seq(0).toolName("search_knowledge")
                        .args("{\"query\":\"a\"}").resultSummary("r0").durationMs(11L).success(true).build(),
                ToolCallTrace.builder().seq(1).toolName("search_knowledge")
                        .args("{\"query\":\"b\"}").resultSummary("r1").durationMs(22L).success(false).build())))
                .build();

        ReflectionTestUtils.invokeMethod(chatService, "saveToolCallTraces", toolContext, 99L);

        ArgumentCaptor<CharacterMessageToolCall> captor = ArgumentCaptor.forClass(CharacterMessageToolCall.class);
        verify(toolCallMapper, times(2)).insert(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(CharacterMessageToolCall::getMessageId, CharacterMessageToolCall::getSeq,
                        CharacterMessageToolCall::getToolName, CharacterMessageToolCall::getArgs,
                        CharacterMessageToolCall::getResultSummary, CharacterMessageToolCall::getDurationMs,
                        CharacterMessageToolCall::getSuccess)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(99L, 0, "search_knowledge",
                                "{\"query\":\"a\"}", "r0", 11L, true),
                        org.assertj.core.groups.Tuple.tuple(99L, 1, "search_knowledge",
                                "{\"query\":\"b\"}", "r1", 22L, false));
    }

    @Test
    void saveToolCallTracesSkipsQuietlyWithoutToolContextOrTraces() {
        ReflectionTestUtils.invokeMethod(chatService, "saveToolCallTraces", (Object) null, 99L);
        ReflectionTestUtils.invokeMethod(chatService, "saveToolCallTraces",
                ToolContext.builder().toolTraces(new ArrayList<>()).build(), 99L);

        verifyNoInteractions(toolCallMapper);
    }

    // ==================== refCollector 合并去重 / refCollector merge dedup ====================

    @Test
    void mergedToolRefsPersistEachFragmentExactlyOnce() {
        // 预检索命中 kb-emb-1；工具命中 kb-emb-1 + kb-emb-2 → 只补落 kb-emb-2
        // Pre-retrieval hit kb-emb-1; the tool hit kb-emb-1 + kb-emb-2 → only kb-emb-2 is persisted again
        Map<String, Double> preflightHits = new HashMap<>(Map.of("kb-emb-1", 0.9D));
        RetrieverWrapper preflight = kbWrapper(preflightHits);
        Map<String, Double> toolHits = new HashMap<>(Map.of("kb-emb-1", 0.8D, "kb-emb-2", 0.7D));
        RetrieverWrapper firstTool = kbWrapper(toolHits);
        // 第二次工具调用重复命中 kb-emb-2 + 全新 kb-emb-3 → 只补落 kb-emb-3
        // A second tool call repeats kb-emb-2 plus fresh kb-emb-3 → only kb-emb-3 is persisted again
        Map<String, Double> secondToolHits = new HashMap<>(Map.of("kb-emb-2", 0.6D, "kb-emb-3", 0.5D));
        RetrieverWrapper secondTool = kbWrapper(secondToolHits);

        ToolContext toolContext = ToolContext.builder()
                .refCollector(new ArrayList<>(List.of(firstTool, secondTool))).build();

        List<RetrieverWrapper> merged = retrievalService.mergeToolCollectedRefs(List.of(preflight), toolContext);

        assertThat(merged).containsExactly(preflight, firstTool, secondTool);
        ReflectionTestUtils.invokeMethod(chatService, "createRef", merged, user, 99L);

        verify(characterMessageService).createEmbeddingRefs(user, 99L, Map.of("kb-emb-1", 0.9D));
        verify(characterMessageService).createEmbeddingRefs(user, 99L, Map.of("kb-emb-2", 0.7D));
        verify(characterMessageService).createEmbeddingRefs(user, 99L, Map.of("kb-emb-3", 0.5D));
        verify(characterMessageService, times(3)).createEmbeddingRefs(any(), any(), any());
    }

    @Test
    void mergedToolRefsDeduplicateBm25HitsByChunkUuid() {
        List<KnowledgeTypedReferences.Bm25HitReference> preflightHits = new ArrayList<>(List.of(hit("chunk-1")));
        RetrieverWrapper preflight = bm25Wrapper(preflightHits);
        List<KnowledgeTypedReferences.Bm25HitReference> toolHits =
                new ArrayList<>(List.of(hit("chunk-1"), hit("chunk-2")));
        RetrieverWrapper toolWrapper = bm25Wrapper(toolHits);

        ToolContext toolContext = ToolContext.builder()
                .refCollector(new ArrayList<>(List.of(toolWrapper))).build();

        List<RetrieverWrapper> merged = retrievalService.mergeToolCollectedRefs(List.of(preflight), toolContext);
        ReflectionTestUtils.invokeMethod(chatService, "createRef", merged, user, 99L);

        // chunk-1 只落一次（预检索那次），工具侧仅补落 chunk-2
        // chunk-1 is persisted once (by pre-retrieval); the tool side only adds chunk-2
        verify(characterMessageService, times(2)).createBm25Refs(any(), any(), any(), any());
        verify(characterMessageService).createBm25Refs(eq(user), eq(99L), any(), eq(List.of(hit("chunk-2"))));
    }

    @Test
    void mergedToolRefsKeepChannelsIsolated() {
        // 同一 embeddingId 出现在不同通道（语义记忆 vs 情景记忆）不是重复：
        // 两个通道物理隔离，各落各的
        // The same embeddingId across different channels (semantic vs episodic
        // memory) is not a duplicate: the channels are physically isolated stores
        Map<String, Double> semanticHits = new HashMap<>(Map.of("mem-emb-1", 0.9D));
        RetrieverWrapper semantic = RetrieverWrapper.builder()
                .contentFrom(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY)
                .retriever(compositeOf(embeddingSource(semanticHits)))
                .build();
        Map<String, Double> episodicToolHits = new HashMap<>(Map.of("mem-emb-1", 0.8D));
        RetrieverWrapper episodicTool = RetrieverWrapper.builder()
                .contentFrom(ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC)
                .retriever(compositeOf(embeddingSource(episodicToolHits)))
                .build();
        ToolContext toolContext = ToolContext.builder()
                .refCollector(new ArrayList<>(List.of(episodicTool))).build();

        List<RetrieverWrapper> merged = retrievalService.mergeToolCollectedRefs(List.of(semantic), toolContext);
        ReflectionTestUtils.invokeMethod(chatService, "createRef", merged, user, 99L);

        verify(characterMessageService).createMemoryRefs(user, 99L, Map.of("mem-emb-1", 0.9D),
                com.pppp.zhimesh.common.chat.enums.MemoryType.SEMANTIC);
        verify(characterMessageService).createMemoryRefs(user, 99L, Map.of("mem-emb-1", 0.8D),
                com.pppp.zhimesh.common.chat.enums.MemoryType.EPISODIC);
    }

    @Test
    void mergeWithoutToolContextReturnsPreflightListUnchanged() {
        List<RetrieverWrapper> preflight = new ArrayList<>();
        List<RetrieverWrapper> mergedWithoutContext = retrievalService.mergeToolCollectedRefs(preflight, null);
        assertThat(mergedWithoutContext).isSameAs(preflight);
        List<RetrieverWrapper> mergedWithoutRefs = retrievalService.mergeToolCollectedRefs(
                preflight, ToolContext.builder().refCollector(new ArrayList<>()).build());
        assertThat(mergedWithoutRefs).isSameAs(preflight);
    }

    // ==================== 构造与桩 / Construction and stubs ====================

    /**
     * 运行 executeChat：isAgentic/知识库可用性/记忆ID 三参决定分支走向（无可调用工作流）
     * Run executeChat with the branch-deciding inputs, no runnable workflows.
     */
    private void runExecuteChat(Boolean isAgentic, boolean withKb, String shortTermMemoryId) {
        runExecuteChat(isAgentic, withKb, shortTermMemoryId, List.of(), Map.of());
    }

    /**
     * 运行 executeChat：isAgentic/知识库可用性/记忆ID/可调用工作流/起始节点输入定义
     * 共同决定分支走向
     * Run executeChat with all branch-deciding inputs: isAgentic / KB
     * availability / memory id / runnable workflows / start-node input defs.
     */
    private void runExecuteChat(Boolean isAgentic, boolean withKb, String shortTermMemoryId,
                                List<Workflow> workflows, Map<Long, WfNodeInputConfig> startInputConfigs) {
        character.setIsAgentic(isAgentic);
        List<KbInfoResp> kbList = withKb ? filteredKb : new ArrayList<>();
        AskReq askReq = askReq();
        when(characterService.filterEnableKb(user, character)).thenReturn(kbList);
        when(chatContextResolver.resolve(user, askReq))
                .thenReturn(new ChatContext(user, character, null, "req-uuid", shortTermMemoryId));
        when(workflowService.listRunnableForUser(user, 100)).thenReturn(workflows);
        when(workflowNodeService.getStartNodeInputConfigs(any())).thenReturn(startInputConfigs);

        ReflectionTestUtils.invokeMethod(chatService, "executeChat", SSE_UUID, user, askReq);
    }

    /** 可调用工作流 fixture：mine 工作流实体 / Runnable-workflow fixture: an owned workflow entity */
    private Workflow workflow(String title, String uuid, long id) {
        Workflow workflow = new Workflow();
        workflow.setId(id);
        workflow.setUuid(uuid);
        workflow.setTitle(title);
        workflow.setUserId(user.getId());
        workflow.setIsEnable(true);
        return workflow;
    }

    /** 起始节点输入定义：单个文本参数（name/maxLength 可指定）/ Start-node defs: one TEXT param */
    private WfNodeInputConfig textStartInputConfig(String paramName, Integer maxLength) {
        WfNodeIOText def = WfNodeIOText.builder()
                .uuid("def-uuid")
                .type(1)
                .name(paramName)
                .title(paramName)
                .required(false)
                .maxLength(maxLength)
                .build();
        WfNodeInputConfig config = new WfNodeInputConfig();
        config.setUserInputs(List.of(def));
        config.setRefInputs(new ArrayList<>());
        return config;
    }

    private AskReq askReq() {
        AskReq askReq = new AskReq();
        askReq.setCharacterUuid(character.getUuid());
        askReq.setPrompt("对比 A 库和 B 库里 X 的差异");
        askReq.setModelPlatform(MODEL_PLATFORM);
        askReq.setModelName(MODEL_NAME);
        return askReq;
    }

    @SuppressWarnings("unchecked")
    private SseAskParamCapture captureAskParam() {
        ArgumentCaptor<SseAskParam> paramCaptor = ArgumentCaptor.forClass(SseAskParam.class);
        ArgumentCaptor<TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta>> callbackCaptor =
                ArgumentCaptor.forClass((Class) TriConsumer.class);
        verify(sseManager).call(eq(llmService), paramCaptor.capture(), any(), callbackCaptor.capture());
        return new SseAskParamCapture(paramCaptor.getValue(), callbackCaptor.getValue());
    }

    /** 知识库向量通道 wrapper（Deduplicating 包装，贴近生产结构）/ KB vector-channel wrapper (dedup-wrapped, production-shaped) */
    private RetrieverWrapper kbWrapper(Map<String, Double> hits) {
        return RetrieverWrapper.builder()
                .contentFrom(ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE)
                .retriever(compositeOf(embeddingSource(hits)))
                .build();
    }

    /** BM25 通道 wrapper / BM25-channel wrapper */
    private RetrieverWrapper bm25Wrapper(List<KnowledgeTypedReferences.Bm25HitReference> hits) {
        return RetrieverWrapper.builder()
                .contentFrom(ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE)
                .retriever(compositeOf(bm25Source(hits)))
                .build();
    }

    private static CompositeContentRetriever compositeOf(dev.langchain4j.rag.content.retriever.ContentRetriever source) {
        CompositeContentRetriever merged = mock(CompositeContentRetriever.class);
        when(merged.getSourceRetrievers()).thenReturn(List.of(source));
        return merged;
    }

    /**
     * 桩一个向量源检索器：getRetrievedEmbeddingToScore 返回可变 map，
     * retainRetrievedEmbeddings 语义与真实实现一致（保留交集，空集即清空）
     * Stub a vector source retriever: a mutable hits map plus
     * retainRetrievedEmbeddings semantics identical to the real implementation
     * (retain the intersection; an empty set clears).
     */
    private static VectorEvidenceRetriever embeddingSource(Map<String, Double> hits) {
        VectorEvidenceRetriever source = mock(VectorEvidenceRetriever.class);
        when(source.getRetrievedEmbeddingToScore()).thenReturn(hits);
        doAnswer(invocation -> {
            Set<String> keep = invocation.getArgument(0);
            hits.keySet().retainAll(keep == null ? Set.of() : keep);
            return null;
        }).when(source).retainRetrievedEmbeddings(any());
        return source;
    }

    /** 桩一个 BM25 源检索器（retain 语义同真实实现）/ Stub a BM25 source retriever (real retain semantics) */
    private static Bm25EvidenceRetriever bm25Source(List<KnowledgeTypedReferences.Bm25HitReference> hits) {
        Bm25EvidenceRetriever source = mock(Bm25EvidenceRetriever.class);
        when(source.getRetrievedTerms()).thenReturn(List.of("term"));
        when(source.getRetrievedHits()).thenReturn(hits);
        doAnswer(invocation -> {
            Set<String> keep = invocation.getArgument(0);
            hits.removeIf(hit -> keep == null || !keep.contains(hit.chunkUuid()));
            return null;
        }).when(source).retainRetrievedHits(any());
        return source;
    }

    private static KnowledgeTypedReferences.Bm25HitReference hit(String chunkUuid) {
        return new KnowledgeTypedReferences.Bm25HitReference(chunkUuid, "kb-uuid-a", "item-1", "content", 0.9D, 1);
    }

    /** call() 捕获结果：请求参数 + 完成回调 / Captured call(): request params + completion callback */
    private record SseAskParamCapture(
            SseAskParam param,
            TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta> callback) {
    }
}
