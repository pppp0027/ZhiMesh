package com.pppp.zhimesh.common.knowledge.service;
import com.pppp.zhimesh.common.chat.service.KnowledgeBaseQaService;
import com.pppp.zhimesh.common.platform.service.AiModelService;
import com.pppp.zhimesh.common.platform.service.LLMCallRecordService;
import com.pppp.zhimesh.common.platform.service.ModelHealthService;
import com.pppp.zhimesh.common.platform.service.UserDayCostService;

import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.chat.dto.KbQaDto;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.common.chat.entity.KnowledgeBaseQa;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.chat.helper.SseManager;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragmentScores;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeSourceRef;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.common.knowledge.rag.intent.ContextualQueryRewriter;
import com.pppp.zhimesh.common.knowledge.rag.intent.RuleIntentRecognizer;
import com.pppp.zhimesh.common.platform.util.LocalCache;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.ChatResponseMetadata;
import dev.langchain4j.model.output.TokenUsage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S2-03c unit tests for KnowledgeBaseService QA (blockingAsk & external API path)
 * via KnowledgeRetrievalPort: verifies HIT, strict NO_HIT, UNAUTHORIZED, and TIMEOUT/FAILED.
 */
class KnowledgeBaseServiceQaPortTest {

    private ApplicationContext previousContext;
    private List<AbstractLLMService> previousLlmServices;

    private KnowledgeBaseService service;
    private KnowledgeBaseQaService qaService;
    private KnowledgeRetrievalPort retrievalPort;
    private AiModelService aiModelService;
    private LLMCallRecordService llmCallRecordService;
    private UserDayCostService userDayCostService;
    private AbstractLLMService llmService;

    private User user;
    private KnowledgeBase kb;
    private KnowledgeBaseQa qaRecord;
    private KbQaDto qaDto;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ApplicationContext context = mock(ApplicationContext.class);
        MessageSource messageSource = mock(MessageSource.class);
        when(messageSource.getMessage(any(), any(), any())).thenReturn("Data not found");
        when(context.getBean(MessageSource.class)).thenReturn(messageSource);
        ModelHealthService healthService = mock(ModelHealthService.class);
        when(healthService.isHealthy(anyString(), anyString())).thenReturn(true);
        when(context.getBean(ModelHealthService.class)).thenReturn(healthService);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);

        llmService = mock(AbstractLLMService.class);
        ModelPlatform platform = new ModelPlatform();
        platform.setName("stub");
        AiModel aiModel = new AiModel();
        aiModel.setId(1L);
        aiModel.setName("local-test");
        aiModel.setPlatform("stub");
        aiModel.setIsEnable(true);
        aiModel.setIsFree(true);
        aiModel.setMaxInputTokens(8192);
        when(llmService.getPlatform()).thenReturn(platform);
        when(llmService.getAiModel()).thenReturn(aiModel);
        when(llmService.resolveTokenCountEstimator()).thenReturn(mock(TokenCountEstimator.class));
        previousLlmServices = List.copyOf(LLMContext.getAllServices());
        ReflectionTestUtils.setField(LLMContext.class, "healthService", null);
        LLMContext.addLLMService(llmService);

        service = new KnowledgeBaseService();
        qaService = mock(KnowledgeBaseQaService.class);
        retrievalPort = mock(KnowledgeRetrievalPort.class);
        aiModelService = mock(AiModelService.class);
        llmCallRecordService = mock(LLMCallRecordService.class);
        userDayCostService = mock(UserDayCostService.class);

        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        ContextualQueryRewriter rewriter = mock(ContextualQueryRewriter.class);
        when(rewriter.resolve(anyString(), any(), any())).thenAnswer(invocation -> {
            String q = invocation.getArgument(0);
            return new ContextualQueryRewriter.Result(q, q, false, false, "standalone");
        });
        RuleIntentRecognizer recognizer = mock(RuleIntentRecognizer.class);
        when(recognizer.isDefiniteNoRag(anyString())).thenReturn(false);

        ReflectionTestUtils.setField(service, "knowledgeBaseQaRecordService", qaService);
        ReflectionTestUtils.setField(service, "knowledgeRetrievalPort", retrievalPort);
        ReflectionTestUtils.setField(service, "aiModelService", aiModelService);
        ReflectionTestUtils.setField(service, "llmCallRecordService", llmCallRecordService);
        ReflectionTestUtils.setField(service, "userDayCostService", userDayCostService);
        ReflectionTestUtils.setField(service, "stringRedisTemplate", redisTemplate);
        ReflectionTestUtils.setField(service, "shortTermMemoryService", mock(ShortTermMemoryService.class));
        ReflectionTestUtils.setField(service, "shortTermMemoryTurnCoordinator",
                new ShortTermMemoryTurnCoordinator(redisTemplate, new ZhiMeshProperties(),
                        mock(ScheduledExecutorService.class)));
        ReflectionTestUtils.setField(service, "contextualQueryRewriter", rewriter);
        ReflectionTestUtils.setField(service, "ruleIntentRecognizer", recognizer);
        ReflectionTestUtils.setField(service, "adiProperties", new ZhiMeshProperties());
        ReflectionTestUtils.setField(service, "sseManager", mock(SseManager.class));

        when(aiModelService.getByIdOrThrow(1L)).thenReturn(aiModel);

        user = new User();
        user.setId(7L);
        user.setUuid("user-uuid-7");
        user.setName("Tester");
        user.setIsAdmin(false);
        ThreadContext.setCurrentUser(user);
        LocalCache.CONFIGS.put(ZhiMeshConstant.SysConfigKey.QUOTA_BY_QA_ASK_DAILY, "100");

        kb = new KnowledgeBase();
        kb.setId(10L);
        kb.setUuid("kb-qa-1");
        kb.setTitle("QA KB");
        kb.setIsStrict(true);
        kb.setRetrieveMaxResults(3);
        kb.setRetrieveMinScore(0.5D);
        kb.setRerankTopN(5);
        kb.setIngestTokenEstimator("openai");
        kb.setQueryLlmTemperature(0.2D);

        qaRecord = new KnowledgeBaseQa();
        qaRecord.setId(88L);
        qaRecord.setUuid("qa-uuid-88");
        qaRecord.setKbUuid("kb-qa-1");
        qaRecord.setAiModelId(1L);
        qaRecord.setQuestion("What is the observatory archive number?");

        qaDto = new KbQaDto();
        qaDto.setUuid("qa-uuid-88");

        when(qaService.getOwnedOrThrow("qa-uuid-88", 7L)).thenReturn(qaRecord);
    }

    @AfterEach
    void tearDown() {
        ThreadContext.unload();
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
        ReflectionTestUtils.setField(LLMContext.class, "LLM_SERVICES", previousLlmServices);
        ReflectionTestUtils.setField(LLMContext.class, "healthService", null);
    }

    @Test
    void blockingAskDelegatesToKnowledgePortAndDistinguishesHitNoHitUnauthorizedAndTimeout() {
        AuthorizedKnowledgeBase authKb = new AuthorizedKnowledgeBase(
                10L, "kb-qa-1", "QA KB", "", false, 5, true, 1);
        KnowledgeFragment hitFragment = new KnowledgeFragment(
                "Observatory archive code ZM-67931.", 1, KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT, false,
                new KnowledgeSourceRef("kb-qa-1", "QA KB", "item-1", "chunk-1", "emb-1",
                        List.of("item-1"), List.of("chunk-1")),
                new KnowledgeFragmentScores(0.95D, null, 0.016D, null, Map.of("vector", 1)),
                List.of("vector"), List.of());
        when(retrievalPort.retrieve(any(KnowledgeRetrievalRequest.class)))
                .thenReturn(KnowledgeRetrievalResult.hit(List.of(authKb), List.of(hitFragment),
                        KnowledgeTypedReferences.empty()));
        when(llmService.chat(any())).thenReturn(ChatResponse.builder()
                .aiMessage(AiMessage.from("ZM-67931"))
                .metadata(ChatResponseMetadata.builder().tokenUsage(new TokenUsage(10, 4)).build())
                .build());

        Map<String, Object> hitResp = service.blockingAsk(user, kb, qaDto);

        ArgumentCaptor<KnowledgeRetrievalRequest> reqCaptor = ArgumentCaptor.forClass(KnowledgeRetrievalRequest.class);
        verify(retrievalPort).retrieve(reqCaptor.capture());
        assertThat(reqCaptor.getValue().principal().userId()).isEqualTo(7L);
        assertThat(reqCaptor.getValue().candidateKbUuids()).containsExactly("kb-qa-1");
        assertThat(reqCaptor.getValue().strategy().dedicatedSingleKbScope()).isTrue();
        assertThat(hitResp.get("answer")).isEqualTo("ZM-67931");

        // Strict NO_HIT -> fixed no-evidence response without LLM call
        when(retrievalPort.retrieve(any())).thenReturn(KnowledgeRetrievalResult.noHit(List.of(authKb), true));
        Map<String, Object> noHitResp = service.blockingAsk(user, kb, qaDto);
        assertThat(noHitResp.get("answer")).isEqualTo("根据当前知识库无法确定。");

        // UNAUTHORIZED -> A_DATA_NOT_FOUND
        when(retrievalPort.retrieve(any())).thenReturn(KnowledgeRetrievalResult.unauthorized());
        assertThatThrownBy(() -> service.blockingAsk(user, kb, qaDto))
                .isInstanceOf(BaseException.class)
                .extracting(ex -> ((BaseException) ex).getCode())
                .isEqualTo(ErrorEnum.A_DATA_NOT_FOUND.getCode());

        // FAILED (TIMEOUT) -> distinguishable IllegalStateException
        when(retrievalPort.retrieve(any())).thenReturn(KnowledgeRetrievalResult.failed(
                List.of(authKb), "TIMEOUT", "knowledge service timed out"));
        assertThatThrownBy(() -> service.blockingAsk(user, kb, qaDto))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TIMEOUT");
    }
}
