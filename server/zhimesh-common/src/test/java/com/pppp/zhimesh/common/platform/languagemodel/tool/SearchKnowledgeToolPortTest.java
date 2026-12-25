package com.pppp.zhimesh.common.platform.languagemodel.tool;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragmentScores;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeSourceRef;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.pppp.zhimesh.common.knowledge.vo.RetrieverWrapper;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * S2-03a tests for SearchKnowledgeTool backed by KnowledgeRetrievalPort:
 * verifies authorized narrowing, non-escalation, typed reference flow-back and
 * deduplication, and distinct behavior/logs for UNAUTHORIZED, TIMEOUT/FAILED, and NO_HIT.
 */
class SearchKnowledgeToolPortTest {

    private KnowledgeRetrievalPort port;
    private User user;
    private AuthorizedKnowledgeBase manualKb;
    private AuthorizedKnowledgeBase teamKb;

    @BeforeEach
    void setUp() {
        port = mock(KnowledgeRetrievalPort.class);
        user = new User();
        user.setId(7L);
        user.setUuid("user-uuid-7");
        user.setIsAdmin(false);

        manualKb = new AuthorizedKnowledgeBase(10L, "kb-manual", "Product Manual", "Warranty", false, 3, false, 2);
        teamKb = new AuthorizedKnowledgeBase(20L, "kb-team", "Team Vault", "Shared", false, 3, false, 2);
    }

    @Test
    void narrowsByKbHintCollectsTypedRefsAndFormatsSourcePrefix() throws Exception {
        KnowledgeFragment hit = new KnowledgeFragment(
                "Warranty covers 24 months.", 1, KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT, false,
                new KnowledgeSourceRef("kb-manual", "Product Manual", "item-1", "chunk-1", "emb-1",
                        List.of("item-1"), List.of("chunk-1")),
                new KnowledgeFragmentScores(0.93D, null, 0.016D, null, Map.of("vector", 1)),
                List.of("vector"), List.of());
        KnowledgeTypedReferences refs = new KnowledgeTypedReferences(
                List.of(new KnowledgeTypedReferences.VectorReference("emb-1", 0.93D, "kb-manual", "item-1", "chunk-1")),
                KnowledgeTypedReferences.GraphReference.empty(),
                KnowledgeTypedReferences.Bm25Reference.empty());
        when(port.retrieve(any(KnowledgeRetrievalRequest.class)))
                .thenReturn(KnowledgeRetrievalResult.hit(List.of(manualKb), List.of(hit), refs));

        List<KnowledgeTypedReferences> collected = new ArrayList<>();
        SearchKnowledgeTool tool = new SearchKnowledgeTool() {
            @Override
            List<RetrieverWrapper> retrieveMemoryForTool(Long characterId,
                                                         com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService llmService,
                                                         dev.langchain4j.model.embedding.EmbeddingModel embeddingModel,
                                                         String query) {
                return List.of();
            }
        };

        String output = tool.execute(
                ToolExecutionRequest.builder().id("call-1").name(SearchKnowledgeTool.NAME)
                        .arguments("{\"query\":\"warranty period\",\"kbHint\":\"manual\"}").build(),
                ToolContext.builder()
                        .user(user)
                        .characterId(55L)
                        .knowledgeRefCollector(collected)
                        .ragContext(ToolRagContext.builder()
                                .knowledgeRetrievalPort(port)
                                .authorizedKnowledgeBases(List.of(manualKb, teamKb))
                                .allowedSystemKbIds(Set.of())
                                .build())
                        .build());

        ArgumentCaptor<KnowledgeRetrievalRequest> reqCaptor = ArgumentCaptor.forClass(KnowledgeRetrievalRequest.class);
        verify(port).retrieve(reqCaptor.capture());
        assertThat(reqCaptor.getValue().principal().userId()).isEqualTo(7L);
        assertThat(reqCaptor.getValue().candidateKbIds()).containsExactly(10L);
        assertThat(output).isEqualTo("[来源: Product Manual] Warranty covers 24 months.");
        assertThat(collected).containsExactly(refs);
    }

    @Test
    void unmatchedKbHintNeverCallsPortAndNeverEscalates() throws Exception {
        SearchKnowledgeTool tool = new SearchKnowledgeTool();
        String output = tool.execute(
                ToolExecutionRequest.builder().id("call-2").name(SearchKnowledgeTool.NAME)
                        .arguments("{\"query\":\"salaries\",\"kbHint\":\"Executive Vault\"}").build(),
                ToolContext.builder()
                        .user(user)
                        .characterId(55L)
                        .knowledgeRefCollector(new ArrayList<>())
                        .ragContext(ToolRagContext.builder()
                                .knowledgeRetrievalPort(port)
                                .authorizedKnowledgeBases(List.of(manualKb))
                                .build())
                        .build());

        assertThat(output).isEqualTo(SearchKnowledgeTool.EMPTY_RESULT_TEXT);
        verifyNoInteractions(port);
    }

    @Test
    void distinguishesUnauthorizedTimeoutFailureAndNoHitInLogsAndCollector() throws Exception {
        List<String> logs = new CopyOnWriteArrayList<>();
        Logger logger = (Logger) LoggerFactory.getLogger(SearchKnowledgeTool.class);
        var appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                logs.add(event.getFormattedMessage());
            }
        };
        appender.start();
        logger.addAppender(appender);
        try {
            SearchKnowledgeTool tool = new SearchKnowledgeTool();
            List<KnowledgeTypedReferences> collected = new ArrayList<>();
            ToolContext ctx = ToolContext.builder()
                    .user(user)
                    .characterId(55L)
                    .knowledgeRefCollector(collected)
                    .ragContext(ToolRagContext.builder()
                            .knowledgeRetrievalPort(port)
                            .authorizedKnowledgeBases(List.of(teamKb))
                            .build())
                    .build();
            ToolExecutionRequest req = ToolExecutionRequest.builder()
                    .id("call-3").name(SearchKnowledgeTool.NAME)
                    .arguments("{\"query\":\"revoked team doc\"}").build();

            when(port.retrieve(any())).thenReturn(KnowledgeRetrievalResult.unauthorized());
            assertThat(tool.execute(req, ctx)).isEqualTo(SearchKnowledgeTool.EMPTY_RESULT_TEXT);

            when(port.retrieve(any())).thenReturn(KnowledgeRetrievalResult.failed(
                    List.of(teamKb), "TIMEOUT", "knowledge backend timed out"));
            assertThat(tool.execute(req, ctx)).isEqualTo(SearchKnowledgeTool.EMPTY_RESULT_TEXT);

            when(port.retrieve(any())).thenReturn(KnowledgeRetrievalResult.noHit(List.of(teamKb), true));
            assertThat(tool.execute(req, ctx)).isEqualTo(SearchKnowledgeTool.EMPTY_RESULT_TEXT);

            assertThat(collected).isEmpty();
            assertThat(logs).anyMatch(msg -> msg.contains("denied"));
            assertThat(logs).anyMatch(msg -> msg.contains("TIMEOUT") && msg.contains("failed"));
            assertThat(logs).anyMatch(msg -> msg.contains("zero hits"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }
}
