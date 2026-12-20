package com.pppp.zhimesh.common.knowledge.retrieval;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.cosntant.ZhiMeshConstant;
import com.pppp.zhimesh.common.dto.KbInfoResp;
import com.pppp.zhimesh.common.dto.RefGraphDto;
import com.pppp.zhimesh.common.entity.User;
import com.pppp.zhimesh.common.rag.DeduplicatingContentRetriever;
import com.pppp.zhimesh.common.rag.GraphStoreContentRetriever;
import com.pppp.zhimesh.common.rag.ZhiMeshEmbeddingStoreContentRetriever;
import com.pppp.zhimesh.common.rag.bm25.Bm25ContentRetriever;
import com.pppp.zhimesh.common.rag.bm25.Bm25ReadinessService;
import com.pppp.zhimesh.common.rag.intent.IntentRoutingService;
import com.pppp.zhimesh.common.rag.intent.KnowledgeScopePreflightGate;
import com.pppp.zhimesh.common.service.AiModelService;
import com.pppp.zhimesh.common.service.KnowledgeBaseAccessService;
import com.pppp.zhimesh.common.service.KnowledgeBaseService;
import com.pppp.zhimesh.common.service.ModelPlatformService;
import com.pppp.zhimesh.common.vo.GraphEdge;
import com.pppp.zhimesh.common.vo.GraphVertex;
import com.pppp.zhimesh.common.vo.RetrieverCreateParam;
import com.pppp.zhimesh.common.vo.RetrieverWrapper;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.rag.content.Content;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LocalKnowledgeRetrievalPortTest {

    private KnowledgeBaseService knowledgeBaseService;
    private KnowledgeBaseAccessService knowledgeBaseAccessService;
    private EmbeddingModel embeddingModel;
    private KnowledgeScopePreflightGate scopePreflightGate;
    private IntentRoutingService intentRoutingService;
    private Bm25ReadinessService bm25ReadinessService;
    private AiModelService aiModelService;
    private ModelPlatformService modelPlatformService;
    private ZhiMeshProperties properties;

    @BeforeEach
    void setUp() {
        knowledgeBaseService = mock(KnowledgeBaseService.class);
        knowledgeBaseAccessService = mock(KnowledgeBaseAccessService.class);
        embeddingModel = mock(EmbeddingModel.class);
        scopePreflightGate = mock(KnowledgeScopePreflightGate.class);
        intentRoutingService = mock(IntentRoutingService.class);
        bm25ReadinessService = mock(Bm25ReadinessService.class);
        aiModelService = mock(AiModelService.class);
        modelPlatformService = mock(ModelPlatformService.class);
        properties = new ZhiMeshProperties();
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(Embedding.from(new float[]{1f, 0f})));
        when(aiModelService.listEnabledByType(anyString())).thenReturn(List.of());
    }

    @Test
    void emptyCandidatesReturnNoHitWithoutTouchingStorageOrEmbeddings() {
        LocalKnowledgeRetrievalPort port = portReturning(List.of());

        KnowledgeRetrievalResult result = port.retrieve(KnowledgeRetrievalRequest.builder()
                .principal(new KnowledgePrincipal(1L, "u-1", false))
                .query("anything")
                .build());

        assertThat(result.status()).isEqualTo(KnowledgeRetrievalStatus.NO_HIT);
        assertThat(result.retrievalExecuted()).isFalse();
        assertThat(result.authorizedKnowledgeBases()).isEmpty();
        assertThat(result.fragments()).isEmpty();
        verifyNoInteractions(knowledgeBaseService, knowledgeBaseAccessService, embeddingModel);
    }

    @Test
    void allUnauthorizedCandidatesReturnUnauthorizedWithoutEmbeddingOrLeak() {
        KbInfoResp secretKb = kb(20L, "kb-secret-uuid", "Restricted Secret Vault", "TOP-SECRET", false, true);
        when(knowledgeBaseService.listByIds(anyList())).thenReturn(List.of(secretKb));
        when(knowledgeBaseAccessService.canRead(any(User.class), eq(secretKb))).thenReturn(false);

        List<String> logs = new CopyOnWriteArrayList<>();
        Logger logger = (Logger) LoggerFactory.getLogger(LocalKnowledgeRetrievalPort.class);
        var appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                logs.add(event.getFormattedMessage());
            }
        };
        appender.start();
        logger.addAppender(appender);
        try {
            LocalKnowledgeRetrievalPort port = portReturning(List.of());
            KnowledgeRetrievalResult result = port.retrieve(KnowledgeRetrievalRequest.builder()
                    .principal(new KnowledgePrincipal(1L, "u-1", false))
                    .candidateKbIds(List.of(20L))
                    .query("secret query")
                    .strategy(KnowledgeRetrievalStrategy.builder().scopePreflightEnabled(false).build())
                    .build());

            assertThat(result.status()).isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);
            assertThat(result.authorizedKnowledgeBases()).isEmpty();
            assertThat(result.fragments()).isEmpty();
            assertThat(result.retrievalExecuted()).isFalse();
            verifyNoInteractions(embeddingModel);
            assertThat(logs).noneSatisfy(line ->
                    assertThat(line).containsAnyOf("Restricted Secret Vault", "TOP-SECRET", "kb-secret-uuid"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    @Test
    void intersectsCandidateKbsAndExtractsOrderedFragmentsAndTypedReferences() {
        KbInfoResp authorizedKb = kb(10L, "kb-auth-uuid", "Observatory KB", "Public", false, true);
        KbInfoResp unauthorizedKb = kb(20L, "kb-unauth-uuid", "Secret KB", "Hidden", false, true);
        KbInfoResp allowedSystemKb = kb(30L, "kb-sys-uuid", "System Policy", "Preset", true, true);
        when(knowledgeBaseService.listByIds(anyList())).thenReturn(List.of(authorizedKb, unauthorizedKb, allowedSystemKb));
        when(knowledgeBaseAccessService.canRead(any(User.class), eq(authorizedKb))).thenReturn(true);
        when(knowledgeBaseAccessService.canRead(any(User.class), eq(unauthorizedKb))).thenReturn(false);

        Map<String, Object> meta1 = new LinkedHashMap<>();
        meta1.put(ZhiMeshConstant.MetadataKey.KB_UUID, "kb-auth-uuid");
        meta1.put(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, "item-1");
        meta1.put(ZhiMeshConstant.MetadataKey.CHUNK_UUID, "chunk-1");
        meta1.put("embedding_id", "emb-1");
        meta1.put("retrieval_routes", "vector,bm25");
        meta1.put("vector_score", 0.96D);
        meta1.put("bm25_score", 8.5D);
        meta1.put("vector_rank", 1);
        meta1.put("bm25_rank", 1);
        meta1.put("graph_element_ids", "v-1,e-1");

        Map<String, Object> meta2 = new LinkedHashMap<>();
        meta2.put(ZhiMeshConstant.MetadataKey.KB_UUID, "kb-auth-uuid");
        meta2.put(ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, "item-2");
        meta2.put(ZhiMeshConstant.MetadataKey.CHUNK_UUID, "chunk-2");
        meta2.put("embedding_id", "emb-2");
        meta2.put("retrieval_routes", "vector");
        meta2.put("vector_score", 0.81D);
        meta2.put("vector_rank", 2);

        Content content1 = Content.from(TextSegment.from("Alpha fragment text", new Metadata(meta1)));
        Content content2 = Content.from(TextSegment.from("Beta fragment text", new Metadata(meta2)));

        ZhiMeshEmbeddingStoreContentRetriever vectorSource = mock(ZhiMeshEmbeddingStoreContentRetriever.class);
        Map<String, Double> embScores = new LinkedHashMap<>();
        embScores.put("emb-2", 0.81D);
        embScores.put("emb-1", 0.96D);
        when(vectorSource.getRetrievedEmbeddingToScore()).thenReturn(embScores);

        GraphStoreContentRetriever graphSource = mock(GraphStoreContentRetriever.class);
        GraphVertex vertex = GraphVertex.builder().id("v-1").name("Observatory").build();
        GraphEdge edge = GraphEdge.builder().id("e-1").sourceName("Observatory").targetName("Vault").build();
        when(graphSource.getGraphRef()).thenReturn(RefGraphDto.builder()
                .entitiesFromQuestion(List.of("Observatory"))
                .vertices(List.of(vertex))
                .edges(List.of(edge))
                .build());

        Bm25ContentRetriever bm25Source = mock(Bm25ContentRetriever.class);
        when(bm25Source.getRetrievedTerms()).thenReturn(List.of("observatory", "archive"));
        when(bm25Source.getRetrievedHits()).thenReturn(List.of(
                new Bm25ContentRetriever.Bm25RetrievedHit(
                        "chunk-1", "kb-auth-uuid", "item-1", "Alpha fragment text", 8.5D, 1)));

        DeduplicatingContentRetriever mergedRetriever = new DeduplicatingContentRetriever(
                List.of(vectorSource, graphSource, bm25Source),
                null, 3, false, null, new ZhiMeshProperties.Retrieval());
        RetrieverWrapper wrapper = RetrieverWrapper.builder()
                .contentFrom(ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE)
                .retriever(mergedRetriever)
                .response(List.of(content1, content2))
                .build();

        AtomicReference<RetrieverCreateParam> capturedParam = new AtomicReference<>();
        LocalKnowledgeRetrievalPort port = new LocalKnowledgeRetrievalPort(
                knowledgeBaseService, knowledgeBaseAccessService, embeddingModel,
                scopePreflightGate, intentRoutingService, bm25ReadinessService,
                aiModelService, modelPlatformService, properties) {
            @Override
            protected List<RetrieverWrapper> executeRetrieval(RetrieverCreateParam param, String queryText) {
                capturedParam.set(param);
                return List.of(wrapper);
            }
        };

        KnowledgeRetrievalResult result = port.retrieve(KnowledgeRetrievalRequest.builder()
                .principal(new KnowledgePrincipal(1L, "u-1", false))
                .candidateKbIds(List.of(10L, 20L))
                .allowedSystemKbIds(Set.of(30L))
                .query("observatory archive")
                .strategy(KnowledgeRetrievalStrategy.builder()
                        .routes(Set.of(KnowledgeRetrievalRoute.VECTOR))
                        .scopePreflightEnabled(false)
                        .intentRoutingEnabled(false)
                        .maxResults(3)
                        .build())
                .build());

        assertThat(result.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
        // System KB sorts first, unauthorized KB is completely absent
        assertThat(result.authorizedKnowledgeBases())
                .extracting(AuthorizedKnowledgeBase::uuid)
                .containsExactly("kb-sys-uuid", "kb-auth-uuid");
        assertThat(capturedParam.get().getKnowledgeBaseUuids())
                .containsExactlyInAnyOrder("kb-sys-uuid", "kb-auth-uuid")
                .doesNotContain("kb-unauth-uuid");

        assertThat(result.fragments()).hasSize(2);
        assertThat(result.fragments().get(0).text()).isEqualTo("Alpha fragment text");
        assertThat(result.fragments().get(0).rank()).isEqualTo(1);
        assertThat(result.fragments().get(0).source().kbTitle()).isEqualTo("Observatory KB");
        assertThat(result.fragments().get(0).source().embeddingId()).isEqualTo("emb-1");
        assertThat(result.fragments().get(0).scores().vectorScore()).isEqualTo(0.96D);
        assertThat(result.fragments().get(0).graphElementIds()).containsExactly("v-1", "e-1");

        // Vector refs preserve fragment rank order (emb-1 before emb-2)
        assertThat(result.references().vectorRefs())
                .extracting(KnowledgeTypedReferences.VectorReference::embeddingId)
                .containsExactly("emb-1", "emb-2");
        assertThat(result.references().graphRef().entitiesFromQuestion()).containsExactly("Observatory");
        assertThat(result.references().graphRef().vertices()).hasSize(1);
        assertThat(result.references().bm25Ref().queryTerms()).containsExactly("observatory", "archive");
        assertThat(result.references().bm25Ref().hits()).hasSize(1);
    }

    @Test
    void distinguishesNoHitFromRetrievalFailure() {
        KbInfoResp authorizedKb = kb(10L, "kb-auth-uuid", "Observatory KB", "Public", false, true);
        when(knowledgeBaseService.listByIds(anyList())).thenReturn(List.of(authorizedKb));
        when(knowledgeBaseAccessService.canRead(any(User.class), eq(authorizedKb))).thenReturn(true);

        LocalKnowledgeRetrievalPort noHitPort = portReturning(List.of(
                RetrieverWrapper.builder()
                        .contentFrom(ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE)
                        .response(List.of())
                        .build()));

        KnowledgeRetrievalRequest request = KnowledgeRetrievalRequest.builder()
                .principal(new KnowledgePrincipal(1L, "u-1", false))
                .candidateKbIds(List.of(10L))
                .query("something absent")
                .strategy(KnowledgeRetrievalStrategy.builder().scopePreflightEnabled(false).build())
                .build();

        KnowledgeRetrievalResult noHit = noHitPort.retrieve(request);
        assertThat(noHit.status()).isEqualTo(KnowledgeRetrievalStatus.NO_HIT);
        assertThat(noHit.retrievalExecuted()).isTrue();
        assertThat(noHit.authorizedKnowledgeBases()).hasSize(1);

        LocalKnowledgeRetrievalPort failingPort = new LocalKnowledgeRetrievalPort(
                knowledgeBaseService, knowledgeBaseAccessService, embeddingModel,
                scopePreflightGate, intentRoutingService, bm25ReadinessService,
                aiModelService, modelPlatformService, properties) {
            @Override
            protected List<RetrieverWrapper> executeRetrieval(RetrieverCreateParam param, String queryText) {
                throw new IllegalStateException("vector store unavailable");
            }
        };

        KnowledgeRetrievalResult failed = failingPort.retrieve(request);
        assertThat(failed.status()).isEqualTo(KnowledgeRetrievalStatus.FAILED);
        assertThat(failed.failureCode()).isEqualTo("RETRIEVAL_ERROR");
        assertThat(failed.failureMessage()).contains("vector store unavailable");
    }

    private LocalKnowledgeRetrievalPort portReturning(List<RetrieverWrapper> wrappers) {
        return new LocalKnowledgeRetrievalPort(
                knowledgeBaseService, knowledgeBaseAccessService, embeddingModel,
                scopePreflightGate, intentRoutingService, bm25ReadinessService,
                aiModelService, modelPlatformService, properties) {
            @Override
            protected List<RetrieverWrapper> executeRetrieval(RetrieverCreateParam param, String queryText) {
                return wrappers;
            }
        };
    }

    private static KbInfoResp kb(long id, String uuid, String title, String remark, boolean system, boolean enabled) {
        KbInfoResp kb = new KbInfoResp();
        kb.setId(id);
        kb.setUuid(uuid);
        kb.setTitle(title);
        kb.setRemark(remark);
        kb.setIsSystem(system);
        kb.setIsEnabled(enabled);
        kb.setRerankTopN(3);
        return kb;
    }
}
