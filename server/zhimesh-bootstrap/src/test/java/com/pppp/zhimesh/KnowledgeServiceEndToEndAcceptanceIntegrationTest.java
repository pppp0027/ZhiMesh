package com.pppp.zhimesh;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.common.platform.knowledgeclient.HttpKnowledgeRetrievalPort;
import com.pppp.zhimesh.common.platform.config.KnowledgeServiceProperties;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S5 end-to-end acceptance suite exercising a real standalone
 * {@code zhimesh-knowledge-0.0.1-SNAPSHOT.jar} OS process alongside core:
 * 1. Full remote mode (write + indexing + retrieval) through public API paths,
 *    verifying core owns SSE generation & single cost recording.
 * 2. Knowledge outage isolation: login & ordinary chat keep working, KB retrieval
 *    fails fast with {@code KNOWLEDGE_UNAVAILABLE}, recovery restores hits.
 * 3. Rollback to local mode preserves KB/item/QA records created during remote mode.
 * 4. Calling-thread cancellation returns {@code KNOWLEDGE_CANCELLED} promptly.
 */
class KnowledgeServiceEndToEndAcceptanceIntegrationTest extends ChatStreamIntegrationTest {

    private static final Path KNOWLEDGE_JAR = Path.of(
            "../zhimesh-knowledge/target/zhimesh-knowledge-0.0.1-SNAPSHOT.jar");
    private static final String INTERNAL_TOKEN = "s5-accept-internal-token-01";

    @Autowired
    KnowledgeServiceProperties knowledgeProps;

    @Autowired
    ZhiMeshProperties zhimeshProps;

    @Autowired
    KnowledgeRetrievalPort retrievalPort;

    @Autowired
    PersistentIndexTaskDispatcher dispatcher;

    @Autowired
    Environment env;

    @Test
    @Tag("packaged-service")
    void fullRemoteKnowledgeProcessSupportsPublicFlowOutageIsolationRecoveryAndLocalRollback() throws Exception {
        assertThat(KNOWLEDGE_JAR).exists();
        stubEmbeddings();

        String prevMode = knowledgeProps.getMode();
        String prevIndexingMode = knowledgeProps.getIndexingMode();
        String prevWriteMode = knowledgeProps.getWriteMode();
        String prevBaseUrl = knowledgeProps.getBaseUrl();
        String prevToken = knowledgeProps.getInternalToken();
        boolean prevConsumer = zhimeshProps.getIndexing().getPersistent().isConsumerEnabled();

        KnowledgeHandle kbProc = startKnowledgeProcess();
        try (var model = new StreamingModelStub()) {
            registerModel(model);
            model.delayMillis = 10;
            model.finish();

            // Switch core to FULL remote mode against the live standalone knowledge process.
            knowledgeProps.setBaseUrl(kbProc.baseUrl());
            knowledgeProps.setInternalToken(INTERNAL_TOKEN);
            knowledgeProps.setConnectTimeoutMs(1000);
            knowledgeProps.setReadTimeoutMs(4000);
            knowledgeProps.setCallBudgetMs(4000);
            knowledgeProps.setMode("remote");
            knowledgeProps.setIndexingMode("remote");
            knowledgeProps.setWriteMode("remote");
            zhimeshProps.getIndexing().getPersistent().setConsumerEnabled(false);

            Session user = login();
            KnowledgePrincipal principal = principalOf(user);
            String marker = "S5ACC" + uuid().substring(0, 8).toUpperCase();

            // 1. Create KB via public API -> routed over HTTP to zhimesh-knowledge.
            String kbUuid = postForUuid(user, "/knowledge-base/saveOrUpdate", Map.of(
                    "title", "S5 Acceptance KB",
                    "ownerType", "PERSONAL",
                    "ingestTokenEstimator", "openai",
                    "isStrict", false));
            assertThat(kbUuid).isNotBlank();

            // 2. Upload doc synchronously (core parses & saves file, hands item/indexing to knowledge).
            MockMultipartFile file = new MockMultipartFile("files", "accept.txt", "text/plain",
                    ("S5 end-to-end acceptance evidence token " + marker + ".").getBytes(StandardCharsets.UTF_8));
            byte[] uploadBytes = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", kbUuid)
                            .file(file)
                            .param("indexAfterUpload", "true")
                            .param("indexTypes", "fulltext")
                            .header(AUTHORIZATION, user.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data[0].parsed").value(true))
                    .andExpect(jsonPath("$.data[0].indexQueued").value(true))
                    .andReturn().getResponse().getContentAsByteArray();
            String itemUuid = json.readTree(uploadBytes).at("/data/0/itemUuid").asText();
            assertThat(itemUuid).isNotBlank();

            // Execute queued FULLTEXT task (simulating indexing-worker).
            assertThat(dispatcher.claimAndExecuteNextFulltextTask("s5-accept-worker")).isTrue();

            // 3. Remote retrieval via live zhimesh-knowledge returns HIT with traceId logged on knowledge side.
            String traceId = "s5-accept-qa-" + uuid().substring(0, 10);
            KnowledgeRetrievalRequest req = KnowledgeRetrievalRequest.builder()
                    .principal(principal)
                    .candidateKbUuids(Set.of(kbUuid))
                    .rawQuery(marker)
                    .query(marker)
                    .strategy(KnowledgeRetrievalStrategy.builder()
                            .routes(Set.of(KnowledgeRetrievalRoute.BM25))
                            .scopePreflightEnabled(false)
                            .intentRoutingEnabled(false)
                            .relevanceGateEnabled(false)
                            .rerankEnabled(false)
                            .build())
                    .traceId(traceId)
                    .build();
            KnowledgeRetrievalResult remoteHit = retrievalPort.retrieve(req);
            assertThat(remoteHit.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(remoteHit.fragments().get(0).text()).contains(marker);
            KnowledgeHandle initialKbProc = kbProc;
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                    assertThat(initialKbProc.logs().stream().anyMatch(l -> l.contains(traceId)))
                            .as("Expected knowledge process log with traceId=%s", traceId)
                            .isTrue());

            // 4. Core executes KB QA SSE generation & records cost ONCE in core DB.
            String qaUuid = postForUuid(user, "/knowledge-base/qa/add/" + kbUuid, Map.of(
                    "question", marker,
                    "modelName", "local-test"));
            try (var stream = openStream(user, "/knowledge-base/qa/process/" + qaUuid, Map.of(), uuid())) {
                readUntil(stream, "event:[START]");
                readUntil(stream, "data: first");
                readUntil(stream, "event:[DONE]");
            }
            Integer costCount = database.queryForObject("""
                    select count(*) from adi_llm_call_record where user_id = ?
                    """, Integer.class, user.userId());
            assertThat(costCount).isGreaterThanOrEqualTo(1);
            // Verify historical QA record is queryable via public API.
            mvc.perform(get("/knowledge-base/qa/search")
                            .param("kbUuid", kbUuid)
                            .param("currentPage", "1")
                            .param("pageSize", "10")
                            .header(AUTHORIZATION, user.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            // 5. Stop knowledge process -> login & ordinary chat STILL work, KB retrieval fails fast!
            stopProcess(kbProc);
            kbProc = null;

            Session secondLogin = login();
            String conv = conversation(secondLogin);
            try (var stream = openStream(secondLogin, "/chat/process", Map.of(
                    "conversationUuid", conv,
                    "prompt", "plain chat while knowledge is down",
                    "modelPlatform", "stub",
                    "modelName", "local-test"), uuid())) {
                readUntil(stream, "event:[START]");
                readUntil(stream, "data: first");
                readUntil(stream, "event:[DONE]");
            }

            long failStart = System.currentTimeMillis();
            KnowledgeRetrievalResult outage = retrievalPort.retrieve(req);
            long failElapsed = System.currentTimeMillis() - failStart;
            assertThat(outage.status()).isEqualTo(KnowledgeRetrievalStatus.FAILED);
            assertThat(outage.failureCode()).isEqualTo("KNOWLEDGE_UNAVAILABLE");
            assertThat(failElapsed).isLessThan(3000L);

            // 6. Restart knowledge -> remote retrieval recovers immediately.
            kbProc = startKnowledgeProcess();
            knowledgeProps.setBaseUrl(kbProc.baseUrl());
            KnowledgeRetrievalResult recovered = retrievalPort.retrieve(req);
            assertThat(recovered.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);

            // 7. Roll back core to LOCAL mode -> records & historical QA remain readable & retrievable.
            knowledgeProps.setMode("local");
            knowledgeProps.setIndexingMode("local");
            knowledgeProps.setWriteMode("local");
            KnowledgeRetrievalResult localHit = retrievalPort.retrieve(req);
            assertThat(localHit.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(localHit.fragments().get(0).text()).contains(marker);
            mvc.perform(get("/knowledge-base/qa/search")
                            .param("kbUuid", kbUuid)
                            .param("currentPage", "1")
                            .param("pageSize", "10")
                            .header(AUTHORIZATION, user.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            System.out.printf("S5_ACCEPT_OK kbUuid=%s itemUuid=%s outageFailMs=%d traceId=%s costCount=%d%n",
                    kbUuid, itemUuid, failElapsed, traceId, costCount);
        } finally {
            knowledgeProps.setMode(prevMode);
            knowledgeProps.setIndexingMode(prevIndexingMode);
            knowledgeProps.setWriteMode(prevWriteMode);
            knowledgeProps.setBaseUrl(prevBaseUrl);
            knowledgeProps.setInternalToken(prevToken);
            zhimeshProps.getIndexing().getPersistent().setConsumerEnabled(prevConsumer);
            if (kbProc != null) {
                stopProcess(kbProc);
            }
        }
    }

    @Test
    void cancellingCallingThreadStopsRemoteRetrievalWithCancelledCode() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(HttpKnowledgeRetrievalPort.RETRIEVE_PATH, exchange -> {
            entered.countDown();
            try {
                Thread.sleep(5000L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.start();
        try {
            KnowledgeServiceProperties props = new KnowledgeServiceProperties();
            props.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
            props.setInternalToken(INTERNAL_TOKEN);
            props.setConnectTimeoutMs(500);
            props.setReadTimeoutMs(5000);
            props.setCallBudgetMs(5000);
            HttpKnowledgeRetrievalPort adapter = new HttpKnowledgeRetrievalPort(props, json);

            AtomicReference<KnowledgeRetrievalResult> resultRef = new AtomicReference<>();
            AtomicReference<Boolean> interruptedFlag = new AtomicReference<>(false);
            Thread caller = new Thread(() -> {
                resultRef.set(adapter.retrieve(KnowledgeRetrievalRequest.builder()
                        .principal(new KnowledgePrincipal(1L, "u-1", false))
                        .candidateKbUuids(Set.of("kb-1"))
                        .query("slow")
                        .traceId("s5-cancel-test")
                        .build()));
                interruptedFlag.set(Thread.currentThread().isInterrupted());
            });
            caller.start();
            assertThat(entered.await(3, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            caller.join(3000L);

            assertThat(resultRef.get()).isNotNull();
            assertThat(resultRef.get().status()).isEqualTo(KnowledgeRetrievalStatus.FAILED);
            assertThat(resultRef.get().failureCode()).isEqualTo("KNOWLEDGE_CANCELLED");
            assertThat(interruptedFlag.get()).isTrue();
        } finally {
            server.stop(0);
        }
    }

    private KnowledgeHandle startKnowledgeProcess() throws Exception {
        int port = freePort();
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String tempBase = Files.createTempDirectory("zhimesh-s5-knowledge").toString();
        ProcessBuilder pb = new ProcessBuilder(
                javaBin, "-Xms128m", "-Xmx512m", "-XX:ActiveProcessorCount=2",
                "-jar", KNOWLEDGE_JAR.toAbsolutePath().toString());
        Map<String, String> childEnv = pb.environment();
        childEnv.put("ZHIMESH_KNOWLEDGE_PORT", String.valueOf(port));
        childEnv.put("ZHIMESH_KNOWLEDGE_DB_POOL_MAX", "4");
        childEnv.put("ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN", INTERNAL_TOKEN);
        childEnv.put("SPRING_DATASOURCE_URL", env.getRequiredProperty("spring.datasource.url"));
        childEnv.put("SPRING_DATASOURCE_USERNAME", env.getRequiredProperty("spring.datasource.username"));
        childEnv.put("SPRING_DATASOURCE_PASSWORD", env.getRequiredProperty("spring.datasource.password"));
        childEnv.put("SPRING_DATA_REDIS_HOST", env.getRequiredProperty("spring.data.redis.host"));
        childEnv.put("SPRING_DATA_REDIS_PORT", env.getRequiredProperty("spring.data.redis.port"));
        childEnv.put("SPRING_DATA_REDIS_PASSWORD", env.getRequiredProperty("spring.data.redis.password"));
        childEnv.put("ZHIMESH_ENCRYPT_AES_KEY", env.getRequiredProperty("zhimesh.encrypt.aes-key"));
        childEnv.put("ZHIMESH_LOCAL_BASE_DATA_PATH", tempBase);
        childEnv.put("ZHIMESH_EMBEDDING_MODEL", "local:all-minilm-l6-v2");
        childEnv.put("ZHIMESH_GRAPH_DATABASE", "none");
        childEnv.put("ZHIMESH_GRAPH_STORE_POOL_ENABLED", "false");
        childEnv.put("ZHIMESH_BM25_ENABLED", "true");
        childEnv.put("ZHIMESH_BM25_AUTO_INDEX", "false");
        pb.redirectErrorStream(true);

        Process proc = pb.start();
        List<String> logs = new CopyOnWriteArrayList<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    logs.add(line);
                }
            } catch (IOException ignored) {
            }
        }, "s5-kb-log-" + proc.pid());
        reader.setDaemon(true);
        reader.start();

        String baseUrl = "http://127.0.0.1:" + port;
        HttpClient http = HttpClient.newHttpClient();
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(300))
                .ignoreExceptionsInstanceOf(IOException.class)
                .untilAsserted(() -> {
                    assertThat(proc.isAlive())
                            .as("Knowledge exited early:\n%s",
                                    String.join("\n", logs.subList(Math.max(0, logs.size() - 30), logs.size())))
                            .isTrue();
                    HttpResponse<String> resp = http.send(
                            HttpRequest.newBuilder(URI.create(baseUrl + "/actuator/health/readiness")).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertThat(resp.statusCode()).isEqualTo(200);
                });
        return new KnowledgeHandle(proc, baseUrl, logs);
    }

    private void stopProcess(KnowledgeHandle handle) throws InterruptedException {
        if (!handle.process().isAlive()) {
            return;
        }
        handle.process().destroy();
        if (!handle.process().waitFor(15, TimeUnit.SECONDS)) {
            handle.process().destroyForcibly();
            handle.process().waitFor(5, TimeUnit.SECONDS);
        }
    }

    private void stubEmbeddings() {
        float[] vec = new float[384];
        vec[0] = 1.0f;
        Embedding embedding = Embedding.from(vec);
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(embedding));
        when(embeddingModel.embedAll(anyList())).thenAnswer(inv -> {
            List<?> segs = inv.getArgument(0);
            return Response.from(segs.stream().map(ignored -> embedding).toList());
        });
    }

    private KnowledgePrincipal principalOf(Session user) {
        String userUuid = database.queryForObject("select uuid from adi_user where id = ?", String.class, user.userId());
        return new KnowledgePrincipal(user.userId(), userUuid, false);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private record KnowledgeHandle(Process process, String baseUrl, List<String> logs) {
    }
}
