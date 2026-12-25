package com.pppp.zhimesh.common.chat.helper;

import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryService;
import com.pppp.zhimesh.common.chat.memory.shortterm.ShortTermMemoryTurnCoordinator;
import com.pppp.zhimesh.common.chat.vo.AnswerMeta;
import com.pppp.zhimesh.common.chat.vo.PromptMeta;
import com.pppp.zhimesh.common.chat.vo.SseAskParam;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.helper.LabeledEvidenceContentInjector;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.TriConsumer;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.memory.chat.ChatMemoryProvider;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.rag.DefaultRetrievalAugmentor;
import dev.langchain4j.rag.RetrievalAugmentor;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.rag.query.router.DefaultQueryRouter;
import dev.langchain4j.rag.query.router.QueryRouter;
import dev.langchain4j.rag.query.transformer.CompressingQueryTransformer;
import dev.langchain4j.rag.query.transformer.QueryTransformer;
import dev.langchain4j.service.AiServices;
import dev.langchain4j.service.TokenStream;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.List;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_BREAK_SEARCH;
import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_LLM_SERVICE_DISABLED;

/**
 * Chat-domain streaming RAG orchestration extracted from CompositeRag so the
 * knowledge domain does not depend on chat SSE/short-term-memory components.
 */
@Slf4j
public final class RagChatHelper {

    private RagChatHelper() {
    }

    /**
     * 使用RAG处理提问
     *
     * @param retrievers  ContentRetriever列表
     * @param sseAskParam 请求参数
     * @param consumer    回调
     */
    public static void ragChat(List<ContentRetriever> retrievers,
                               SseAskParam sseAskParam,
                               TriConsumer<String, PromptMeta, AnswerMeta> consumer) {
        SseManager sseManager = SpringUtil.getBean(SseManager.class);
        AsyncTaskExecutor completionExecutor = SpringUtil.getBean("chatExecutor", AsyncTaskExecutor.class);
        User user = sseAskParam.getUser();
        String memoryId = sseAskParam.getHttpRequestParams() == null
                ? null : sseAskParam.getHttpRequestParams().getMemoryId();
        ShortTermMemoryTurnCoordinator.TurnLease turnLease =
                SpringUtil.getBean(ShortTermMemoryTurnCoordinator.class)
                        .acquire(memoryId, sseAskParam.getSseUuid());
        try {
            // 重新生成复用同一 uuid（如知识库 QA 记录 uuid）：先清上次尝试的累计，否则
            // calculateToken 读回时新旧累加，updateQaRecord 按双重数字计费
            LLMTokenUtil.resetTokenUsage(SpringUtil.getBean(StringRedisTemplate.class), sseAskParam.getUuid());
            sseManager.registerEventStreamListener(sseAskParam);
            query(retrievers, sseAskParam, turnLease, (response, promptMeta, answerMeta) -> {
                try {
                    completionExecutor.execute(() -> {
                        try {
                            turnLease.requireValid();
                            consumer.accept(response, promptMeta, answerMeta);
                        } catch (Exception e) {
                            log.error("ragProcess error", e);
                            SseManager.errorAndShutdown(e, sseAskParam.getSseUuid());
                        } finally {
                            turnLease.close();
                        }
                    });
                } catch (RuntimeException submissionError) {
                    turnLease.close();
                    log.warn("RAG completion task rejected, sseUuid:{}",
                            sseAskParam.getSseUuid(), submissionError);
                    SseManager.errorAndShutdown(
                            new IllegalStateException(SpringUtil.getMessage("A_SYSTEM_BUSY"), submissionError),
                            sseAskParam.getSseUuid());
                }
            });
        } catch (Exception baseException) {
            turnLease.close();
            if (isBreakSearch(baseException)) {
                completeWithoutEvidence(sseAskParam, consumer);
            } else {
                log.error("ragProcess error", baseException);
                sseManager.sendErrorAndComplete(user.getId(), sseAskParam.getSseUuid(), baseException.getMessage());
            }
        }
    }

    private static void query(List<ContentRetriever> retrievers, SseAskParam params,
                              ShortTermMemoryTurnCoordinator.TurnLease turnLease,
                              TriConsumer<String, PromptMeta, AnswerMeta> consumer) {
        AbstractLLMService llmService = LLMContext.getServiceOrDefault(params.getModelPlatform(), params.getModelName());
        if (!llmService.isEnabled()) {
            log.error("llm service is disabled");
            throw new BaseException(B_LLM_SERVICE_DISABLED);
        }

        QueryRouter queryRouter = new DefaultQueryRouter(retrievers);
        TokenStream tokenStream;
        ChatModelRequest chatModelRequest = params.getHttpRequestParams();
        if (StringUtils.isNotBlank(chatModelRequest.getMemoryId())) {
            ChatMemoryStore memoryStore = leaseGuardedStore(
                    SpringUtil.getBean(ShortTermMemoryService.class), turnLease);
            ChatMemoryProvider chatMemoryProvider = memoryId -> MessageWindowChatMemory.builder()
                    .id(memoryId)
                    .maxMessages(2)
                    .chatMemoryStore(memoryStore)
                    .build();
            QueryTransformer queryTransformer = StringUtils.isNotBlank(chatModelRequest.getRetrievalQuery())
                    ? ignored -> List.of(Query.from(chatModelRequest.getRetrievalQuery()))
                    : new CompressingQueryTransformer(llmService.buildChatLLM(params.getModelProperties()));
            RetrievalAugmentor retrievalAugmentor = retrievalAugmentor(queryRouter, queryTransformer);
            IStreamingChatAssistant assistant = AiServices.builder(IStreamingChatAssistant.class)
                    .streamingChatModel(llmService.buildStreamingChatModel(params.getModelProperties()))
                    .retrievalAugmentor(retrievalAugmentor)
                    .chatMemoryProvider(chatMemoryProvider)
                    .build();
            if (StringUtils.isNotBlank(chatModelRequest.getSystemMessage())) {
                tokenStream = assistant.chatWithSystem(chatModelRequest.getMemoryId(), chatModelRequest.getSystemMessage(), chatModelRequest.getUserMessage(), new ArrayList<>());
            } else {
                tokenStream = assistant.chat(chatModelRequest.getMemoryId(), chatModelRequest.getUserMessage(), new ArrayList<>());
            }
        } else {
            ITempStreamingChatAssistant assistant = AiServices.builder(ITempStreamingChatAssistant.class)
                    .streamingChatModel(llmService.buildStreamingChatModel(params.getModelProperties()))
                    .retrievalAugmentor(retrievalAugmentor(queryRouter, null))
                    .build();
            if (StringUtils.isNotBlank(chatModelRequest.getSystemMessage())) {
                tokenStream = assistant.chatWithSystem(chatModelRequest.getSystemMessage(), chatModelRequest.getUserMessage(), new ArrayList<>());
            } else {
                tokenStream = assistant.chatSimple(chatModelRequest.getUserMessage(), new ArrayList<>());
            }
        }
        String traceId = TraceContext.current();
        tokenStream
                .onPartialResponseWithContext((response, context) -> {
                    try (var scope = TraceContext.open(traceId)) {
                        SseManager.forwardWhileConnected(
                                params.getSseUuid(), context.streamingHandle(),
                                () -> SseManager.parseAndSendPartialMsg(params.getSseUuid(), response.text()),
                                () -> {
                                });
                    }
                })
                .onCompleteResponse(response -> {
                    try (var scope = TraceContext.open(traceId)) {
                        Pair<PromptMeta, AnswerMeta> pair = SseManager.calculateToken(response, params.getUuid());
                        consumer.accept(response.aiMessage().text(), pair.getLeft(), pair.getRight());
                    }
                })
                .onError(error -> {
                    try (var scope = TraceContext.open(traceId)) {
                        if (isBreakSearch(error)) {
                            completeWithoutEvidence(params, consumer);
                        } else {
                            SseManager.errorAndShutdown(error, params.getSseUuid());
                        }
                    }
                })
                .start();
    }

    private static RetrievalAugmentor retrievalAugmentor(QueryRouter queryRouter,
                                                         QueryTransformer queryTransformer) {
        var builder = DefaultRetrievalAugmentor.builder().queryRouter(queryRouter);
        if (queryTransformer != null) {
            builder = builder.queryTransformer(queryTransformer);
        }
        if (SpringUtil.getBean(ZhiMeshProperties.class)
                .getRetrieval().isEvidenceLabelingEnabled()) {
            builder = builder.contentInjector(new LabeledEvidenceContentInjector());
        }
        return builder.build();
    }

    private static ChatMemoryStore leaseGuardedStore(ChatMemoryStore delegate,
                                                     ShortTermMemoryTurnCoordinator.TurnLease turnLease) {
        return new ChatMemoryStore() {
            @Override
            public List<ChatMessage> getMessages(Object memoryId) {
                turnLease.requireValid();
                return delegate.getMessages(memoryId);
            }

            @Override
            public void updateMessages(Object memoryId, List<ChatMessage> messages) {
                turnLease.requireValid();
                delegate.updateMessages(memoryId, messages);
            }

            @Override
            public void deleteMessages(Object memoryId) {
                turnLease.requireValid();
                delegate.deleteMessages(memoryId);
            }
        };
    }

    private static boolean isBreakSearch(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof BaseException baseException
                    && B_BREAK_SEARCH.getCode().equals(baseException.getCode())) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static void completeWithoutEvidence(SseAskParam params,
                                                TriConsumer<String, PromptMeta, AnswerMeta> consumer) {
        String noEvidenceAnswer = "根据当前知识库无法确定";
        SseManager.parseAndSendPartialMsg(params.getSseUuid(), noEvidenceAnswer);
        consumer.accept(noEvidenceAnswer,
                PromptMeta.builder().inputTokens(0).build(),
                AnswerMeta.builder().outputTokens(0).build());
    }
}
