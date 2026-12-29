package com.pppp.zhimesh.common.platform.knowledgeclient;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;
import com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.common.platform.config.KnowledgeServiceProperties;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeFragment;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeSourceRef;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HttpAndRoutingKnowledgeRetrievalPortTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void tokenCompareRejectsBlankAndMismatch() {
        assertThat(InternalKnowledgeHeaders.tokenMatches("", "")).isFalse();
        assertThat(InternalKnowledgeHeaders.tokenMatches("secret", "")).isFalse();
        assertThat(InternalKnowledgeHeaders.tokenMatches(null, "secret")).isFalse();
        assertThat(InternalKnowledgeHeaders.tokenMatches("secret", "wrong")).isFalse();
        assertThat(InternalKnowledgeHeaders.tokenMatches("secret-token-1", "secret-token-1")).isTrue();
    }

    @Test
    void routingPortSwitchesPerCallerAndSupportsGlobalRollback() {
        KnowledgeRetrievalPort local = mock(KnowledgeRetrievalPort.class);
        HttpKnowledgeRetrievalPort remote = mock(HttpKnowledgeRetrievalPort.class);
        KnowledgeServiceProperties props = new KnowledgeServiceProperties();
        props.setMode("local");
        props.getRetrievalCallers().setCharacterChat("remote");
        props.getRetrievalCallers().setEvaluation("remote");

        KnowledgeRetrievalResult localRes = KnowledgeRetrievalResult.noHit(List.of(), true);
        KnowledgeRetrievalResult remoteRes = KnowledgeRetrievalResult.hit(
                List.of(new AuthorizedKnowledgeBase(1L, "kb-1", "KB", "", false, 3, false, 1)),
                List.of(), KnowledgeTypedReferences.empty());
        KnowledgeEvaluationResult evalRes = KnowledgeEvaluationResult.unauthorized();

        when(local.retrieve(any())).thenReturn(localRes);
        when(remote.retrieve(any())).thenReturn(remoteRes);
        when(remote.evaluate(any())).thenReturn(evalRes);

        RoutingKnowledgeRetrievalPort router = new RoutingKnowledgeRetrievalPort(local, remote, props);
        KnowledgeRetrievalRequest req = KnowledgeRetrievalRequest.builder()
                .principal(new KnowledgePrincipal(1L, "u-1", false))
                .candidateKbUuids(Set.of("kb-1"))
                .query("hi")
                .build();

        assertThat(router.retrieveFor(KnowledgeRetrievalCaller.CHARACTER_CHAT, req)).isSameAs(remoteRes);
        assertThat(router.retrieveFor(KnowledgeRetrievalCaller.TOOL, req)).isSameAs(localRes);
        assertThat(router.retrieveFor(KnowledgeRetrievalCaller.WORKFLOW, req)).isSameAs(localRes);
        assertThat(router.retrieveFor(KnowledgeRetrievalCaller.QA, req)).isSameAs(localRes);
        assertThat(router.evaluate(KnowledgeEvaluationRequest.builder()
                .principal(new KnowledgePrincipal(1L, "u-1", true))
                .kbUuid("kb-1").question("q").build())).isSameAs(evalRes);

        // Rollback single caller back to local
        props.setMode("remote");
        props.getRetrievalCallers().setCharacterChat("local");
        assertThat(router.retrieveFor(KnowledgeRetrievalCaller.CHARACTER_CHAT, req)).isSameAs(localRes);
        assertThat(router.retrieveFor(KnowledgeRetrievalCaller.QA, req)).isSameAs(remoteRes);
        verify(local, org.mockito.Mockito.times(4)).retrieve(req);
    }

    @Test
    void httpAdapterPropagatesHeadersHandlesAuthTimeoutAndUnavailable() throws Exception {
        AtomicReference<String> seenToken = new AtomicReference<>();
        AtomicReference<String> seenVersion = new AtomicReference<>();
        AtomicReference<String> seenTrace = new AtomicReference<>();
        AtomicReference<String> seenUserId = new AtomicReference<>();
        AtomicReference<String> seenBudget = new AtomicReference<>();
        AtomicReference<Integer> statusCode = new AtomicReference<>(200);
        AtomicReference<Long> sleepMs = new AtomicReference<>(0L);

        KnowledgeRetrievalResult okResult = KnowledgeRetrievalResult.hit(
                List.of(new AuthorizedKnowledgeBase(7L, "kb-7", "Docs", "", false, 3, false, 1)),
                List.of(new KnowledgeFragment(
                        "evidence text", 1, KnowledgeFragment.CONTENT_TYPE_ORIGINAL_SEGMENT, false,
                        new KnowledgeSourceRef("kb-7", "Docs", "item-7", "chunk-7", "emb-7", List.of(), List.of()),
                        null, List.of("bm25"), List.of())),
                KnowledgeTypedReferences.empty());
        byte[] okJson = mapper.writeValueAsBytes(okResult);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(HttpKnowledgeRetrievalPort.RETRIEVE_PATH, exchange -> {
            seenToken.set(exchange.getRequestHeaders().getFirst(InternalKnowledgeHeaders.SERVICE_TOKEN));
            seenVersion.set(exchange.getRequestHeaders().getFirst(InternalKnowledgeHeaders.CONTRACT_VERSION_HEADER));
            seenTrace.set(exchange.getRequestHeaders().getFirst(InternalKnowledgeHeaders.TRACE_ID));
            seenUserId.set(exchange.getRequestHeaders().getFirst(InternalKnowledgeHeaders.CALLER_USER_ID));
            seenBudget.set(exchange.getRequestHeaders().getFirst(InternalKnowledgeHeaders.REMAINING_BUDGET_MS));
            long delay = sleepMs.get();
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            int status = statusCode.get();
            byte[] resp = status == 200 ? okJson : "{\"status\":\"FAILED\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });
        server.start();
        try {
            KnowledgeServiceProperties props = new KnowledgeServiceProperties();
            props.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            props.setInternalToken("test-s501-token");
            props.setConnectTimeoutMs(500);
            props.setReadTimeoutMs(400);
            props.setCallBudgetMs(400);
            HttpKnowledgeRetrievalPort adapter = new HttpKnowledgeRetrievalPort(props, mapper);

            KnowledgeRetrievalRequest req = KnowledgeRetrievalRequest.builder()
                    .principal(new KnowledgePrincipal(42L, "uuid-42", false))
                    .candidateKbUuids(Set.of("kb-7"))
                    .rawQuery("hello")
                    .query("hello")
                    .traceId("trace-s501-1")
                    .build();

            KnowledgeRetrievalResult hit = adapter.retrieve(req);
            assertThat(hit.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(hit.fragments()).hasSize(1);
            assertThat(hit.fragments().get(0).text()).isEqualTo("evidence text");
            assertThat(seenToken.get()).isEqualTo("test-s501-token");
            assertThat(seenVersion.get()).isEqualTo("v1");
            assertThat(seenTrace.get()).isEqualTo("trace-s501-1");
            assertThat(seenUserId.get()).isEqualTo("42");
            assertThat(seenBudget.get()).isEqualTo("400");

            statusCode.set(401);
            assertThat(adapter.retrieve(req).status()).isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);

            statusCode.set(200);
            sleepMs.set(1200L);
            KnowledgeRetrievalResult timedOut = adapter.retrieve(req);
            assertThat(timedOut.status()).isEqualTo(KnowledgeRetrievalStatus.FAILED);
            assertThat(timedOut.failureCode()).isEqualTo("KNOWLEDGE_TIMEOUT");

            // Unreachable port returns KNOWLEDGE_UNAVAILABLE
            props.setBaseUrl("http://127.0.0.1:1");
            sleepMs.set(0L);
            KnowledgeRetrievalResult unavailable = adapter.retrieve(req);
            assertThat(unavailable.status()).isEqualTo(KnowledgeRetrievalStatus.FAILED);
            assertThat(unavailable.failureCode()).isEqualTo("KNOWLEDGE_UNAVAILABLE");
        } finally {
            server.stop(0);
        }
    }
}
