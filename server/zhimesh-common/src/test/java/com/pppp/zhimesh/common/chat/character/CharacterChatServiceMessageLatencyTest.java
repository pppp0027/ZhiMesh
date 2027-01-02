package com.pppp.zhimesh.common.chat.character;

import com.pppp.zhimesh.common.chat.service.CharacterMessageService;
import com.pppp.zhimesh.common.platform.service.LLMCallRecordService;
import com.pppp.zhimesh.common.platform.service.UserDayCostService;

import com.baomidou.mybatisplus.core.toolkit.support.SFunction;
import com.baomidou.mybatisplus.extension.conditions.query.LambdaQueryChainWrapper;
import com.pppp.zhimesh.common.chat.dto.AskReq;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.common.chat.entity.Character;
import com.pppp.zhimesh.common.chat.entity.CharacterMessage;
import com.pppp.zhimesh.common.platform.entity.LLMCallRecord;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.ChatMessageRoleEnum;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMResponseContent;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.MemoryRetrievalPolicy;
import com.pppp.zhimesh.platform.util.SpringUtil;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.ChatContext;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.model.TokenCountEstimator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 每消息耗时落库（046 列）的聚焦单测：saveAfterAiResponse 是唯一的助手消息
 * 持久化点，验证 AnswerMeta.duration（毫秒）原值传入 CharacterMessage.durationMs，
 * 且用户问题行不携带耗时、调用级 adi_llm_call_record.duration 同值（既有行为回归锁）。
 * <p>
 * Focused test for per-message latency persistence (column 046):
 * saveAfterAiResponse is the single persistence point for assistant messages;
 * verify AnswerMeta.duration (ms) reaches CharacterMessage.durationMs unchanged,
 * the user question row carries no duration, and the call-level
 * adi_llm_call_record.duration keeps the same value (existing-behavior lock).
 */
class CharacterChatServiceMessageLatencyTest {

    private static final String MODEL_PLATFORM = "test-platform";
    private static final String MODEL_NAME = "test-model";

    private ApplicationContext context;
    private ApplicationContext previousContext;
    private List<AbstractLLMService> previousLlmServices;

    private CharacterChatPersistenceService persistenceService;
    private CharacterMessageService characterMessageService;
    private LLMCallRecordService llmCallRecordService;
    private AbstractLLMService llmService;

    private User user;
    private Character character;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        // ===== SpringUtil 上下文桩：长期记忆抽取走 trivial 短路（saveAfterAiResponse 尾段提前返回） =====
        // SpringUtil context stub: long-term memory extraction takes the trivial
        // shortcut (the tail of saveAfterAiResponse returns early)
        context = mock(ApplicationContext.class);
        MemoryRetrievalPolicy memoryPolicy = mock(MemoryRetrievalPolicy.class);
        when(memoryPolicy.isTrivialTurn(anyString())).thenReturn(true);
        when(context.getBean(MemoryRetrievalPolicy.class)).thenReturn(memoryPolicy);
        previousContext = (ApplicationContext) ReflectionTestUtils.getField(SpringUtil.class, "applicationContext");
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", context);

        // ===== LLM 静态注册表：挂入一个可用 mock 服务，结束后还原快照 =====
        // Static LLM registry: register one usable mock service, restore the snapshot afterwards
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
        var caps = new com.pppp.zhimesh.platform.model.ModelCapabilities();
        caps.setContextWindow(8192);
        aiModel.setCapabilities(caps);
        when(llmService.getAiModel()).thenReturn(aiModel);
        when(llmService.resolveTokenCountEstimator()).thenReturn(trivialEstimator());
        previousLlmServices = List.copyOf(LLMContext.getAllServices());
        ReflectionTestUtils.setField(LLMContext.class, "healthService", null);
        LLMContext.addLLMService(llmService);

        // ===== 被测服务与依赖（conversation 为 null，对话分支与工具轨迹分支自然短路） =====
        // Service under test and its dependencies (conversation is null, so the
        // conversation branch and the tool-trace branch short-circuit naturally)
        characterMessageService = mock(CharacterMessageService.class);
        llmCallRecordService = mock(LLMCallRecordService.class);
        persistenceService = new CharacterChatPersistenceService(
                characterMessageService,
                null,
                mock(ShortTermMemoryService.class),
                mock(UserDayCostService.class),
                null,
                llmCallRecordService,
                null);

        user = new User();
        user.setId(7L);

        character = new Character();
        character.setId(55L);
        character.setUuid("char-uuid");
    }

    @AfterEach
    void tearDown() {
        ReflectionTestUtils.setField(SpringUtil.class, "applicationContext", previousContext);
        // 还原静态 LLM 注册表快照与健康缓存，避免污染其它测试类
        // Restore the static LLM registry snapshot and health cache to avoid leaking into other test classes
        ReflectionTestUtils.setField(LLMContext.class, "LLM_SERVICES", previousLlmServices);
        ReflectionTestUtils.setField(LLMContext.class, "healthService", null);
    }

    @Test
    void persistsAnswerDurationMsOnAssistantMessage() {
        // 问题消息回读链：lambdaQuery().eq(uuid).one() → 已有 promptMsg
        // Question-message read-back chain: lambdaQuery().eq(uuid).one() → the existing promptMsg
        CharacterMessage promptMsg = new CharacterMessage();
        promptMsg.setId(123L);
        LambdaQueryChainWrapper<CharacterMessage> chain = mock(LambdaQueryChainWrapper.class);
        when(chain.eq(any(SFunction.class), any())).thenReturn(chain);
        when(chain.one()).thenReturn(promptMsg);
        when(characterMessageService.lambdaQuery()).thenReturn(chain);

        // duration=229_800 毫秒（UI 显示 229.8s 是前端换算），落库须原值毫秒、不得再换算
        // duration=229_800 ms (the UI's 229.8s is a frontend conversion); it must
        // be persisted as-is in milliseconds, with no further conversion
        PromptMeta questionMeta = new PromptMeta(10, "q-uuid");
        AnswerMeta answerMeta = AnswerMeta.builder()
                .inputTokens(10)
                .outputTokens(20)
                .reasoningTokens(12)
                .reasoningEffort("medium")
                .duration(229_800)
                .uuid("a-uuid")
                .build();
        ChatContext chatContext = new ChatContext(user, character, null, "req-uuid", "mem-latency");
        AskReq askReq = new AskReq();
        askReq.setPrompt("你好");
        askReq.setModelPlatform(MODEL_PLATFORM);
        askReq.setModelName(MODEL_NAME);

        persistenceService.saveAfterAiResponse(chatContext, askReq, new ArrayList<>(),
                new LLMResponseContent(null, "answer"), questionMeta, answerMeta,
                llmService, null, null);

        // 两条 save：先用户问题、后助手回答；耗时只落在助手行
        // Two saves: the user question first, then the assistant answer; the
        // duration lands on the assistant row only
        ArgumentCaptor<CharacterMessage> messageCaptor = ArgumentCaptor.forClass(CharacterMessage.class);
        verify(characterMessageService, times(2)).save(messageCaptor.capture());
        CharacterMessage savedQuestion = messageCaptor.getAllValues().get(0);
        CharacterMessage savedAnswer = messageCaptor.getAllValues().get(1);

        assertThat(savedAnswer.getMessageRole()).isEqualTo(ChatMessageRoleEnum.ASSISTANT.getValue());
        assertThat(savedAnswer.getDurationMs())
                .as("answer duration (ms) must be persisted unchanged on the assistant row")
                .isEqualTo(229_800L);
        assertThat(savedAnswer.getReasoningEffort()).isEqualTo("medium");
        assertThat(savedAnswer.getParentMessageId()).isEqualTo(123L);
        assertThat(savedQuestion.getMessageRole()).isEqualTo(ChatMessageRoleEnum.USER.getValue());
        assertThat(savedQuestion.getDurationMs())
                .as("the user question row must not carry a duration")
                .isNull();

        // 调用级记录同值落 adi_llm_call_record.duration（既有行为回归锁）并同步落 aiModelId/reasoningEffort/reasoningTokens
        // The call-level record keeps the same value (existing-behavior lock) and persists R5-D fields
        ArgumentCaptor<LLMCallRecord> recordCaptor = ArgumentCaptor.forClass(LLMCallRecord.class);
        verify(llmCallRecordService).saveRecord(recordCaptor.capture());
        assertThat(recordCaptor.getValue().getDuration()).isEqualTo(229_800);
        assertThat(recordCaptor.getValue().getAiModelId()).isEqualTo(1L);
        assertThat(recordCaptor.getValue().getReasoningEffort()).isEqualTo("medium");
        assertThat(recordCaptor.getValue().getReasoningTokens()).isEqualTo(12);
    }

    /** 恒定小值的 token 估算器（窗口足够容纳测试消息）/ Constantly small token estimator (window fits the test messages) */
    private static TokenCountEstimator trivialEstimator() {
        return new TokenCountEstimator() {
            @Override
            public int estimateTokenCountInText(String text) {
                return null == text ? 0 : 1;
            }

            @Override
            public int estimateTokenCountInMessage(ChatMessage message) {
                return 1;
            }

            @Override
            public int estimateTokenCountInMessages(Iterable<ChatMessage> messages) {
                return 2;
            }
        };
    }
}
