package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.Conversation;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.common.chat.service.CharacterService;
import com.pppp.zhimesh.common.chat.service.ChatContextResolver;
import com.pppp.zhimesh.common.chat.service.PendingCheckpointService;
import com.pppp.zhimesh.common.chat.service.WorkflowNodeService;
import com.pppp.zhimesh.common.chat.service.WorkflowService;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.chat.workflow.WorkflowStarter;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.helper.QuotaHelper;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SSEEventData;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SSEEventName;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.util.TriConsumer;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.service.ModelHealthService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.mockito.MockedStatic;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * R4 PR2 SSE equivalence tests for {@link CharacterChatService}: locks event order
 * (STATE_QUESTION_ANALYSING -> STATE_RESPONDING -> sendComplete BEFORE saveAfterAiResponse),
 * executor rejection release, quota rejection release, turn-lease failure release, and
 * streaming exception lease + SSE cleanup.
 */
class CharacterChatSseEquivalenceTest {

    private static final String SSE_UUID = "sse-eq-1";
    private static final String MODEL_PLATFORM = "eq-platform";
    private static final String MODEL_NAME = "eq-model";

    private ApplicationContext previousContext;
    private List<AbstractLLMService> previousLlmServices;

    private CharacterChatService chatService;
    private CharacterChatService selfProxy;
    private ChatContextResolver chatContextResolver;
    private ShortTermMemoryTurnCoordinator turnCoordinator;
    private ShortTermMemoryTurnCoordinator.TurnLease turnLease;
    private QuotaHelper quotaHelper;
    private SseManager sseManager;
    private CharacterService characterService;
    private CharacterChatPersistenceService persistenceService;
    private AbstractLLMService llmService;
    private AiModel aiModel;

    private User user;
    private Character character;
    private Conversation conversation;

    @BeforeEach
    void setUp() {
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.getBean(SseManager.class)).thenReturn(new SseManager());
        MemoryRetrievalPolicy memoryPolicy = mock(MemoryRetrievalPolicy.class);
        when(memoryPolicy.isTrivialTurn(anyString())).thenReturn(true);
        when(context.getBean(MemoryRetrievalPolicy.class)).thenReturn(memoryPolicy);
        when(context.getBean(ZhiMeshProperties.class)).thenReturn(new ZhiMeshProperties());
        ModelHealthService healthService = mock(ModelHealthService.class);
        when(healthService.isHealthy(anyString(), anyString())).thenReturn(true);
        when(context.getBean(ModelHealthService.class)).thenReturn(healthService);
        MessageSource messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(anyString(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        when(context.getBean(MessageSource.class)).thenReturn(messageSource);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);

        llmService = mock(AbstractLLMService.class);
        ModelPlatform platform = new ModelPlatform();
        platform.setName(MODEL_PLATFORM);
        when(llmService.getPlatform()).thenReturn(platform);
        aiModel = new AiModel();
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

        chatContextResolver = mock(ChatContextResolver.class);
        turnCoordinator = mock(ShortTermMemoryTurnCoordinator.class);
        turnLease = mock(ShortTermMemoryTurnCoordinator.TurnLease.class);
        when(turnCoordinator.acquire(anyString(), anyString())).thenReturn(turnLease);
        quotaHelper = mock(QuotaHelper.class);
        sseManager = mock(SseManager.class);
        characterService = mock(CharacterService.class);
        when(characterService.filterEnableKb(any(), any(Character.class))).thenReturn(List.of());
        persistenceService = mock(CharacterChatPersistenceService.class);
        selfProxy = mock(CharacterChatService.class);

        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        CharacterChatRetrievalService retrievalService =
                new CharacterChatRetrievalService(characterService, embeddingModel, null);
        CharacterChatCheckpointCoordinator checkpointCoordinator =
                new CharacterChatCheckpointCoordinator(mock(PendingCheckpointService.class), null, null);
        CharacterChatAgenticAssembler agenticAssembler = new CharacterChatAgenticAssembler(
                embeddingModel, mock(WorkflowService.class), mock(WorkflowNodeService.class),
                mock(WorkflowStarter.class), null, null, checkpointCoordinator);

        chatService = new CharacterChatService(
                chatContextResolver, turnCoordinator, null, quotaHelper, sseManager, null, null,
                retrievalService, checkpointCoordinator, agenticAssembler, persistenceService);
        ReflectionTestUtils.setField(chatService, "self", selfProxy);

        user = new User();
        user.setId(42L);
        user.setUuid("user-uuid-42");
        user.setLocale("zh-CN");

        character = new Character();
        character.setId(77L);
        character.setUuid("char-uuid-77");
        character.setAiSystemMessage("Helpful assistant.");
        character.setAnswerContentType(0);
        character.setIsAgentic(Boolean.FALSE);

        conversation = new Conversation();
        conversation.setId(100L);
        conversation.setUuid("conv-uuid-100");
        conversation.setUserId(42L);
        conversation.setCharacterId(77L);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unload();
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
        ReflectionTestUtils.setField(LLMContext.class, "LLM_SERVICES", previousLlmServices);
        ReflectionTestUtils.setField(LLMContext.class, "healthService", null);
    }

    @Test
    void sseAskShortCircuitsWhenConcurrencyGuardRejects() {
        ThreadContext.setCurrentUser(user);
        when(sseManager.checkOrComplete(eq(user), anyString(), any(SseEmitter.class))).thenReturn(false);

        SseEmitter emitter = chatService.sseAsk(askReq());

        assertThat(emitter).isNotNull();
        verify(sseManager, never()).startSse(any(), anyString(), any(), any());
        verifyNoInteractions(selfProxy);
    }

    @Test
    void sseAskReleasesSseSlotWhenAsyncExecutorRejectsTask() {
        ThreadContext.setCurrentUser(user);
        when(sseManager.checkOrComplete(eq(user), anyString(), any(SseEmitter.class))).thenReturn(true);
        doThrow(new TaskRejectedException("pool saturated"))
                .when(selfProxy).asyncCheckAndChat(anyString(), eq(user), any(AskReq.class));

        chatService.sseAsk(askReq());

        verify(sseManager).startSse(eq(user), anyString(), any(SseEmitter.class), isNull());
        verify(sseManager).sendErrorAndComplete(eq(42L), anyString(), anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void normalCompletionPreservesStateOrderAndSendsCompleteBeforePersistence() {
        AskReq req = askReq();
        when(chatContextResolver.resolve(user, req))
                .thenReturn(new ChatContext(user, character, conversation, "req-1", "mem-1"));
        doAnswer(invocation -> {
            TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta> callback = invocation.getArgument(3);
            callback.accept(new LLMResponseContent(null, "hello", null),
                    new PromptMeta(5, "q-1"),
                    AnswerMeta.builder().inputTokens(5).outputTokens(3).uuid("a-1").build());
            return null;
        }).when(sseManager).call(eq(llmService), any(SseAskParam.class), any(), any());

        try (MockedStatic<SseManager> staticSse = mockStatic(SseManager.class)) {
            chatService.executeChat(SSE_UUID, user, req);

            InOrder order = inOrder(sseManager, turnLease, persistenceService);
            staticSse.verify(() -> SseManager.sendPartial(
                    SSE_UUID, SSEEventName.STATE_CHANGED, SSEEventData.STATE_QUESTION_ANALYSING));
            staticSse.verify(() -> SseManager.sendPartial(
                    SSE_UUID, SSEEventName.STATE_CHANGED, SSEEventData.STATE_RESPONDING));
            order.verify(sseManager).call(eq(llmService), any(SseAskParam.class), any(), any());
            order.verify(turnLease).requireValid();
            order.verify(sseManager).sendComplete(eq(42L), eq(SSE_UUID), any(), any(), isNull(), eq("conv-uuid-100"));
            order.verify(persistenceService).saveAfterAiResponse(any(), eq(req), any(), any(), any(), any(),
                    isNull(), eq(llmService), any(), isNull());
            verify(sseManager, never()).sendErrorAndComplete(anyLong(), anyString(), any());
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void persistenceFailureAfterSendCompleteIsSwallowedWithoutSecondErrorEvent() {
        AskReq req = askReq();
        when(chatContextResolver.resolve(user, req))
                .thenReturn(new ChatContext(user, character, conversation, "req-2", "mem-2"));
        doAnswer(invocation -> {
            TriConsumer<LLMResponseContent, PromptMeta, AnswerMeta> callback = invocation.getArgument(3);
            callback.accept(new LLMResponseContent(null, "hello", null),
                    new PromptMeta(5, "q-2"),
                    AnswerMeta.builder().inputTokens(5).outputTokens(3).uuid("a-2").build());
            return null;
        }).when(sseManager).call(eq(llmService), any(SseAskParam.class), any(), any());
        doThrow(new RuntimeException("db connection lost")).when(persistenceService)
                .saveAfterAiResponse(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        chatService.executeChat(SSE_UUID, user, req);

        verify(sseManager).sendComplete(eq(42L), eq(SSE_UUID), any(), any(), isNull(), eq("conv-uuid-100"));
        verify(sseManager, never()).sendErrorAndComplete(anyLong(), anyString(), any());
        verify(turnLease, never()).close();
    }

    @Test
    void turnLeaseAcquireFailureReleasesSseWithError() {
        AskReq req = askReq();
        when(chatContextResolver.resolve(user, req))
                .thenReturn(new ChatContext(user, character, conversation, "req-3", "mem-3"));
        when(turnCoordinator.acquire("mem-3", SSE_UUID))
                .thenThrow(new IllegalStateException("concurrent turn active"));

        chatService.executeChat(SSE_UUID, user, req);

        verify(sseManager).sendErrorAndComplete(42L, SSE_UUID, "concurrent turn active");
        verify(sseManager, never()).call(any(), any(), any(), any());
    }

    @Test
    void streamingCallExceptionClosesTurnLeaseAndReleasesSse() {
        AskReq req = askReq();
        when(chatContextResolver.resolve(user, req))
                .thenReturn(new ChatContext(user, character, conversation, "req-4", "mem-4"));
        doThrow(new RuntimeException("dispatch failure"))
                .when(sseManager).call(eq(llmService), any(SseAskParam.class), any(), any());

        chatService.executeChat(SSE_UUID, user, req);

        InOrder order = inOrder(turnLease, sseManager);
        order.verify(turnLease).close();
        order.verify(sseManager).sendErrorAndComplete(42L, SSE_UUID, "dispatch failure");
    }

    @Test
    void paidModelQuotaExceededReleasesSseWithoutAcquiringTurnLease() {
        aiModel.setIsFree(false);
        when(quotaHelper.checkTextQuota(user)).thenReturn(ErrorEnum.B_DAILY_QUOTA_USED);
        AskReq req = askReq();
        when(chatContextResolver.resolve(user, req))
                .thenReturn(new ChatContext(user, character, conversation, "req-5", "mem-5"));

        chatService.executeChat(SSE_UUID, user, req);

        verify(sseManager).sendErrorAndComplete(eq(42L), eq(SSE_UUID), anyString());
        verifyNoInteractions(turnCoordinator);
        verify(sseManager, never()).call(any(), any(), any(), any());
    }

    private AskReq askReq() {
        AskReq req = new AskReq();
        req.setCharacterUuid(character.getUuid());
        req.setPrompt("你好");
        req.setModelPlatform(MODEL_PLATFORM);
        req.setModelName(MODEL_NAME);
        return req;
    }
}
