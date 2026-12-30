package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.service.CharacterMessageService;
import com.pppp.zhimesh.common.chat.service.CharacterService;
import com.pppp.zhimesh.common.chat.service.ChatContextResolver;
import com.pppp.zhimesh.common.chat.service.WorkflowNodeService;
import com.pppp.zhimesh.common.chat.service.WorkflowService;
import com.pppp.zhimesh.platform.service.ModelHealthService;

import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.kernel.util.TriConsumer;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragmentScores;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeSourceRef;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.languagemodel.tool.SearchKnowledgeTool;
import com.pppp.zhimesh.common.platform.languagemodel.tool.ToolContext;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.common.chat.helper.ContextualQueryRewriter;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.contract.knowledge.dto.GraphEdge;
import com.pppp.zhimesh.contract.knowledge.dto.GraphVertex;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * S2-01 contract tests for ordinary character-chat vector retrieval through KnowledgeRetrievalPort:
 * verifies port delegation, prompt formatting, status mapping (HIT / NO_HIT / UNAUTHORIZED / FAILED),
 * citation flag + persistence, and zero-KB short-circuiting.
 */
class CharacterChatServiceKnowledgePortTest {

    private static final String SSE_UUID = "sse-s2-01";
    private static final String MODEL_PLATFORM = "stub";
    private static final String MODEL_NAME = "local-test";

    private ApplicationContext previousContext;
    private List<AbstractLLMService> previousLlmServices;

    private CharacterChatService chatService;
    private CharacterChatRetrievalService retrievalService;
    private ChatContextResolver chatContextResolver;
    private CharacterService characterService;
    private CharacterMessageService characterMessageService;
    private KnowledgeRetrievalPort knowledgeRetrievalPort;
    private SseManager sseManager;
    private CharacterChatService self;
    private EmbeddingModel embeddingModel;
    private AbstractLLMService llmService;

    private User user;
    private Character character;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean(SseManager.class)).thenReturn(new SseManager());
        MemoryRetrievalPolicy memoryPolicy = new MemoryRetrievalPolicy();
        when(context.getBean(MemoryRetrievalPolicy.class)).thenReturn(memoryPolicy);
        when(context.getBean(ZhiMeshProperties.class)).thenReturn(new ZhiMeshProperties());
        ContextualQueryRewriter queryRewriter = mock(ContextualQueryRewriter.class);
        when(queryRewriter.resolve(anyString(), any(), any())).thenAnswer(invocation -> {
            String q = invocation.getArgument(0);
            return new ContextualQueryRewriter.Result(q, q, false, false, "standalone");
        });
        when(context.getBean(ContextualQueryRewriter.class)).thenReturn(queryRewriter);
        ModelHealthService healthService = mock(ModelHealthService.class);
        when(healthService.isHealthy(anyString(), anyString())).thenReturn(true);
        when(context.getBean(ModelHealthService.class)).thenReturn(healthService);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);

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

        chatService = new CharacterChatService();
        chatContextResolver = mock(ChatContextResolver.class);
        characterService = mock(CharacterService.class);
        characterMessageService = mock(CharacterMessageService.class);
        knowledgeRetrievalPort = mock(KnowledgeRetrievalPort.class);
        sseManager = mock(SseManager.class);
        self = mock(CharacterChatService.class);
        embeddingModel = mock(EmbeddingModel.class);

        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        retrievalService = new CharacterChatRetrievalService(characterService, embeddingModel, knowledgeRetrievalPort);
        CharacterChatCheckpointCoordinator checkpointCoordinator =
                new CharacterChatCheckpointCoordinator(null, null, null);
        CharacterChatAgenticAssembler agenticAssembler = new CharacterChatAgenticAssembler(
                embeddingModel, mock(WorkflowService.class), mock(WorkflowNodeService.class),
                mock(com.pppp.zhimesh.common.chat.workflow.WorkflowStarter.class),
                knowledgeRetrievalPort, null, checkpointCoordinator);
        ReflectionTestUtils.setField(chatService, "retrievalService", retrievalService);
        ReflectionTestUtils.setField(chatService, "checkpointCoordinator", checkpointCoordinator);
        ReflectionTestUtils.setField(chatService, "agenticAssembler", agenticAssembler);
        ReflectionTestUtils.setField(chatService, "chatContextResolver", chatContextResolver);
        ReflectionTestUtils.setField(chatService, "characterMessageService", characterMessageService);
        ReflectionTestUtils.setField(chatService, "sseManager", sseManager);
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
        character.setUuid("char-uuid-55");
        character.setAiSystemMessage("You are helpful.");
        character.setAnswerContentType(0);
        character.setIsAgentic(Boolean.FALSE);
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
        ReflectionTestUtils.setField(LLMContext.class, "LLM_SERVICES", previousLlmServices);
        ReflectionTestUtils.setField(LLMContext.class, "healthService", null);
    }

    @Test
    void zeroKbOrdinaryCharacterSkipsKnowledgePortAndEmbeddings() {
        when(characterService.resolveCandidateKbBinding(character))
                .thenReturn(new CharacterService.CandidateKbBinding(List.of(), Set.of()));
        AskReq askReq = askReq("Explain consensus briefly.");
        when(chatContextResolver.resolve(user, askReq))
                .thenReturn(new ChatContext(user, character, null, "req-1", "mem-1"));

        ReflectionTestUtils.invokeMethod(chatService, "executeChat", SSE_UUID, user, askReq);

        verifyNoInteractions(knowledgeRetrievalPort, embeddingModel);
        verify(characterService, never()).filterEnableKb(any(), any(Character.class));
    }

    @Test
    void ordinaryCharacterChatUsesKnowledgePortForPromptAndTypedRefs() {
        when(characterService.resolveCandidateKbBinding(character))
                .thenReturn(new CharacterService.CandidateKbBinding(List.of(10L, 20L), Set.of(30L)));
        AuthorizedKnowledgeBase authKb = new AuthorizedKnowledgeBase(
                10L, "kb-10", "Observatory KB", "Public", false, 3, false, 2);
        KnowledgeFragment fragment = new KnowledgeFragment(
                "Archive code DOC-ALPHA-1001", 1, KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT, false,
                new KnowledgeSourceRef("kb-10", "Observatory KB", "item-1", "chunk-1", "emb-1",
                        List.of("item-1"), List.of("chunk-1")),
                new KnowledgeFragmentScores(0.95D, null, 0.016D, null, Map.of("vector", 1)),
                List.of("vector"), List.of());
        KnowledgeTypedReferences refs = new KnowledgeTypedReferences(
                List.of(new KnowledgeTypedReferences.VectorReference("emb-1", 0.95D, "kb-10", "item-1", "chunk-1")),
                KnowledgeTypedReferences.GraphReference.empty(),
                KnowledgeTypedReferences.Bm25Reference.empty());
        when(knowledgeRetrievalPort.retrieve(any(KnowledgeRetrievalRequest.class)))
                .thenReturn(KnowledgeRetrievalResult.hit(List.of(authKb), List.of(fragment), refs));

        AskReq askReq = askReq("What is the archive code?");
        when(chatContextResolver.resolve(user, askReq))
                .thenReturn(new ChatContext(user, character, null, "req-2", "mem-2"));

        AnswerMeta answerMeta = AnswerMeta.builder().inputTokens(10).outputTokens(5).uuid("ans-1").build();
        ArgumentCaptor<SseAskParam> sseParamCaptor = ArgumentCaptor.forClass(SseAskParam.class);
        doAnswer(invocation -> {
            TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta> callback = invocation.getArgument(3);
            callback.accept(new LLMResponseContent(null, "Answer", null), new PromptMeta(10, "q-1"), answerMeta);
            return null;
        }).when(sseManager).call(eq(llmService), sseParamCaptor.capture(), any(), any());

        ReflectionTestUtils.invokeMethod(chatService, "executeChat", SSE_UUID, user, askReq);

        ArgumentCaptor<KnowledgeRetrievalRequest> reqCaptor = ArgumentCaptor.forClass(KnowledgeRetrievalRequest.class);
        verify(knowledgeRetrievalPort).retrieve(reqCaptor.capture());
        assertThat(reqCaptor.getValue().principal().userId()).isEqualTo(7L);
        assertThat(reqCaptor.getValue().candidateKbIds()).containsExactly(10L, 20L);
        assertThat(reqCaptor.getValue().allowedSystemKbIds()).containsExactly(30L);
        assertThat(reqCaptor.getValue().strategy().routes()).isEmpty();
        assertThat(reqCaptor.getValue().strategy().intentRoutingEnabled()).isTrue();
        assertThat(reqCaptor.getValue().strategy().scopePreflightEnabled()).isTrue();

        String userPrompt = sseParamCaptor.getValue().getHttpRequestParams().getUserMessage();
        assertThat(userPrompt).contains("[Attached knowledge bases]");
        assertThat(userPrompt).contains("Observatory KB");
        assertThat(userPrompt).contains("[1]【文档片段】\nArchive code DOC-ALPHA-1001");
        assertThat(answerMeta.getIsRefEmbedding()).isTrue();
        assertThat(answerMeta.getIsRefGraph()).isFalse();
        assertThat(answerMeta.getIsRefBm25()).isFalse();

        verify(self).saveAfterAiResponse(any(), eq(askReq), any(), any(), any(), eq(answerMeta),
                any(), eq(llmService), any(), any(), eq(refs));

        // Verify createKnowledgeRefs persists the typed vector references
        ReflectionTestUtils.invokeMethod(chatService, "createKnowledgeRefs", refs, user, 99L);
        verify(characterMessageService).createEmbeddingRefs(user, 99L, Map.of("emb-1", 0.95D));
    }

    @Test
    void unauthorizedAndFailedStatusesDegradeCleanlyWithoutCatalogLeakOrCrash() {
        when(characterService.resolveCandidateKbBinding(character))
                .thenReturn(new CharacterService.CandidateKbBinding(List.of(20L), Set.of()));

        when(knowledgeRetrievalPort.retrieve(any(KnowledgeRetrievalRequest.class)))
                .thenReturn(KnowledgeRetrievalResult.unauthorized());
        AskReq unauthReq = askReq("Tell me the secret.");
        when(chatContextResolver.resolve(user, unauthReq))
                .thenReturn(new ChatContext(user, character, null, "req-3", "mem-3"));

        ArgumentCaptor<SseAskParam> unauthCaptor = ArgumentCaptor.forClass(SseAskParam.class);
        ReflectionTestUtils.invokeMethod(chatService, "executeChat", SSE_UUID, user, unauthReq);
        verify(sseManager).call(eq(llmService), unauthCaptor.capture(), any(), any());
        assertThat(unauthCaptor.getValue().getHttpRequestParams().getUserMessage())
                .doesNotContain("[Attached knowledge bases]");

        when(knowledgeRetrievalPort.retrieve(any(KnowledgeRetrievalRequest.class)))
                .thenReturn(KnowledgeRetrievalResult.failed(List.of(), "RETRIEVAL_ERROR", "backend timeout"));
        AskReq failReq = askReq("Try again.");
        when(chatContextResolver.resolve(user, failReq))
                .thenReturn(new ChatContext(user, character, null, "req-4", "mem-4"));

        ReflectionTestUtils.invokeMethod(chatService, "executeChat", SSE_UUID, user, failReq);
        verify(sseManager, org.mockito.Mockito.times(2)).call(eq(llmService), any(), any(), any());
    }

    @Test
    void hybridToolCollectedKnowledgeRefsMergeAndDeduplicateAcrossTurns() {
        KnowledgeTypedReferences preflight = new KnowledgeTypedReferences(
                List.of(new KnowledgeTypedReferences.VectorReference("emb-1", 0.91D, "kb-10", "item-1", "chunk-1")),
                new KnowledgeTypedReferences.GraphReference(
                        List.of("Observatory"),
                        List.of(GraphVertex.builder().id("v-1").name("Observatory").build()),
                        List.of(GraphEdge.builder().id("e-1").startId("v-1").endId("v-2").description("USES").build())),
                new KnowledgeTypedReferences.Bm25Reference(
                        List.of("observatory"),
                        List.of(new KnowledgeTypedReferences.Bm25HitReference(
                                "chunk-1", "kb-10", "item-1", "Alpha", 9.0D, 1))));

        KnowledgeTypedReferences toolTurn1 = new KnowledgeTypedReferences(
                List.of(
                        new KnowledgeTypedReferences.VectorReference("emb-1", 0.80D, "kb-10", "item-1", "chunk-1"),
                        new KnowledgeTypedReferences.VectorReference("emb-2", 0.85D, "kb-10", "item-2", "chunk-2")),
                new KnowledgeTypedReferences.GraphReference(
                        List.of("Observatory", "Vault"),
                        List.of(
                                GraphVertex.builder().id("v-1").name("Observatory").build(),
                                GraphVertex.builder().id("v-2").name("Vault").build()),
                        List.of(GraphEdge.builder().id("e-1").startId("v-1").endId("v-2").description("USES").build())),
                new KnowledgeTypedReferences.Bm25Reference(
                        List.of("observatory", "vault"),
                        List.of(
                                new KnowledgeTypedReferences.Bm25HitReference(
                                        "chunk-1", "kb-10", "item-1", "Alpha", 7.0D, 1),
                                new KnowledgeTypedReferences.Bm25HitReference(
                                        "chunk-2", "kb-10", "item-2", "Beta", 6.5D, 2))));

        ToolContext toolContext = ToolContext.builder()
                .knowledgeRefCollector(List.of(toolTurn1))
                .build();

        KnowledgeTypedReferences merged = retrievalService.mergeToolCollectedKnowledgeRefs(preflight, toolContext);

        assertThat(merged.vectorRefs())
                .extracting(KnowledgeTypedReferences.VectorReference::embeddingId)
                .containsExactly("emb-1", "emb-2");
        assertThat(merged.toEmbeddingScoreMap()).containsEntry("emb-1", 0.91D).containsEntry("emb-2", 0.85D);
        assertThat(merged.bm25Ref().queryTerms()).containsExactly("observatory", "vault");
        assertThat(merged.bm25Ref().hits())
                .extracting(KnowledgeTypedReferences.Bm25HitReference::chunkUuid)
                .containsExactly("chunk-1", "chunk-2");
        assertThat(merged.graphRef().entitiesFromQuestion()).containsExactly("Observatory", "Vault");
        assertThat(merged.graphRef().vertices()).hasSize(2);
        assertThat(merged.graphRef().edges()).hasSize(1);

        ReflectionTestUtils.invokeMethod(chatService, "createKnowledgeRefs", merged, user, 101L);
        verify(characterMessageService).createEmbeddingRefs(user, 101L, merged.toEmbeddingScoreMap());
        verify(characterMessageService).createGraphRefs(eq(user), eq(101L), any());
        verify(characterMessageService).createBm25Refs(eq(user), eq(101L),
                eq(List.of("observatory", "vault")), any());
    }

    @Test
    void agenticCharacterUsesPortAndDropsSearchToolWhenPermissionRevoked() {
        character.setIsAgentic(Boolean.TRUE);
        when(characterService.resolveCandidateKbBinding(character))
                .thenReturn(new CharacterService.CandidateKbBinding(List.of(20L), Set.of()));
        when(knowledgeRetrievalPort.retrieve(any(KnowledgeRetrievalRequest.class)))
                .thenReturn(KnowledgeRetrievalResult.unauthorized());

        AskReq req = askReq("Search the revoked team KB.");
        when(chatContextResolver.resolve(user, req))
                .thenReturn(new ChatContext(user, character, null, "req-5", "mem-5"));

        ArgumentCaptor<SseAskParam> sseParamCaptor = ArgumentCaptor.forClass(SseAskParam.class);
        ReflectionTestUtils.invokeMethod(chatService, "executeChat", SSE_UUID, user, req);

        verify(sseManager).call(eq(llmService), sseParamCaptor.capture(), any(), any());
        verify(characterService, never()).filterEnableKb(any(), any(Character.class));
        assertThat(sseParamCaptor.getValue().getHttpRequestParams().getBuiltinTools())
                .extracting(tool -> tool.spec().name())
                .doesNotContain(SearchKnowledgeTool.NAME);
    }

    private static AskReq askReq(String prompt) {
        AskReq req = new AskReq();
        req.setPrompt(prompt);
        req.setModelPlatform(MODEL_PLATFORM);
        req.setModelName(MODEL_NAME);
        return req;
    }
}
