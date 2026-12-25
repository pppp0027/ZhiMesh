package com.pppp.zhimesh;

import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskStatus;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTask;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskConsumer;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskRepository;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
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
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S4-01 cross-process verification: API stops claiming FULLTEXT, enqueues a
 * persistent BM25 task with an explicit traceId, a real standalone OS process
 * running the repackaged {@code zhimesh-indexing-worker} fat jar starts,
 * reports {@code /actuator/health/readiness=UP}, claims and publishes the
 * backlog task, and the API subsequently serves BM25 citations from it.
 */
class StandaloneWorkerProcessIntegrationTest extends ApplicationIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(StandaloneWorkerProcessIntegrationTest.class);

    @Autowired
    IndexingTaskPort indexingTaskPort;

    @Autowired
    PersistentIndexTaskConsumer apiConsumer;

    @Autowired
    PersistentIndexTaskRepository taskRepository;

    @Autowired
    KnowledgeRetrievalPort retrievalPort;

    @Autowired
    ZhiMeshProperties properties;

    @Autowired
    Environment env;

    @Test
    @Tag("packaged-service")
    void packagedWorkerProcessDrainsBackloggedFulltextAndApiServesBm25Hit() throws Exception {
        Path workerJar = Path.of("../zhimesh-indexing-worker/target/zhimesh-indexing-worker-0.0.1-SNAPSHOT.jar");
        assertThat(workerJar).exists();

        // Pause API from claiming FULLTEXT while keeping enqueue and query active.
        List<String> previousClaimTypes = properties.getIndexing().getPersistent().getClaimTypes();
        properties.getIndexing().getPersistent().setClaimTypes(List.of("EMBEDDING", "GRAPH"));
        float[] stubVector = new float[384];
        stubVector[0] = 1.0f;
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(Embedding.from(stubVector)));

        Process workerProcess = null;
        try {
            Session user = login();
            String marker = "S4XPROC" + uuid().substring(0, 8).toUpperCase();
            KbItemFixture fixture = createKbAndUploadWithoutIndexing(
                    user, "S4-01 Cross-Process KB", "cross-proc.txt",
                    "Standalone indexing worker handoff verification token " + marker + ".");
            String traceId = "s4-xproc-" + uuid().substring(0, 12);

            KnowledgePrincipal principal = principalOf(user);
            IndexingSubmissionResult submitted;
            try (TraceContext ignored = TraceContext.open(traceId)) {
                submitted = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                        .principal(principal)
                        .itemUuids(List.of(fixture.itemUuid()))
                        .indexTypes(List.of("fulltext"))
                        .userWorkspaceOnly(true)
                        .idempotencyKey("s4-xproc-idem-" + uuid())
                        .build());
            }
            assertThat(submitted.submitted()).isTrue();
            String taskUuid = submitted.taskUuid();
            assertThat(taskUuid).isNotBlank();

            // Prove API does NOT claim the FULLTEXT task while claim-types excludes FULLTEXT.
            Thread.sleep(1200L);
            PersistentIndexTask backlog = taskRepository.findByUuid(taskUuid).orElseThrow();
            assertThat(backlog.status()).isEqualTo(IndexTaskStatus.PENDING);
            assertThat(checkIndexingFinished(user.token(), fixture.kbUuid())).isFalse();

            int workerPort = freePort();
            String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
            String tempBase = Files.createTempDirectory("zhimesh-s4-worker").toString();
            ProcessBuilder pb = new ProcessBuilder(
                    javaBin, "-Xms128m", "-Xmx512m", "-XX:ActiveProcessorCount=2",
                    "-jar", workerJar.toAbsolutePath().toString());
            Map<String, String> childEnv = pb.environment();
            childEnv.put("ZHIMESH_WORKER_PORT", String.valueOf(workerPort));
            childEnv.put("ZHIMESH_WORKER_DB_POOL_MAX", "4");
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
            childEnv.put("ZHIMESH_INDEXING_PERSISTENT_CLAIM_TYPES", "FULLTEXT");
            childEnv.put("ZHIMESH_INDEXING_PERSISTENT_POLL_INTERVAL_MS", "200");
            childEnv.put("ZHIMESH_BM25_ENABLED", "true");
            childEnv.put("ZHIMESH_BM25_AUTO_INDEX", "false");
            pb.redirectErrorStream(true);

            workerProcess = pb.start();
            long workerPid = workerProcess.pid();
            List<String> workerLogs = new CopyOnWriteArrayList<>();
            Process startedProcess = workerProcess;
            Thread logReader = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(startedProcess.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        workerLogs.add(line);
                    }
                } catch (IOException ignored) {
                    // Process closed
                }
            }, "s4-worker-log-reader");
            logReader.setDaemon(true);
            logReader.start();

            HttpClient http = HttpClient.newHttpClient();
            String readinessUrl = "http://127.0.0.1:" + workerPort + "/actuator/health/readiness";
            await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(300))
                    .ignoreExceptionsInstanceOf(IOException.class)
                    .untilAsserted(() -> {
                        assertThat(startedProcess.isAlive())
                                .as("Worker exited early; tail logs:\n%s", tail(workerLogs, 40))
                                .isTrue();
                        HttpResponse<String> resp = http.send(
                                HttpRequest.newBuilder(URI.create(readinessUrl)).GET().build(),
                                HttpResponse.BodyHandlers.ofString());
                        assertThat(resp.statusCode()).isEqualTo(200);
                        assertThat(resp.body()).contains("\"UP\"");
                    });

            await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
                PersistentIndexTask done = taskRepository.findByUuid(taskUuid).orElseThrow();
                assertThat(done.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
                assertThat(done.workerId()).isNotEqualTo(apiConsumer.workerId());
                assertThat(done.workerId()).contains("-" + workerPid + "-");
                assertThat(done.traceId()).isEqualTo(traceId);
                assertThat(done.artifactBuildUuid()).isNotBlank();
            });

            PersistentIndexTask completed = taskRepository.findByUuid(taskUuid).orElseThrow();
            Integer ftStatus = database.queryForObject(
                    "select fulltext_status from adi_knowledge_base_item where uuid = ?",
                    Integer.class, fixture.itemUuid());
            assertThat(ftStatus).isEqualTo(FulltextStatusEnum.DONE.getValue());
            assertThat(checkIndexingFinished(user.token(), fixture.kbUuid())).isTrue();

            // Verify worker stdout logged the matching traceId & taskUuid.
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                    assertThat(workerLogs.stream().anyMatch(l -> l.contains(traceId) && l.contains(taskUuid)))
                            .as("Expected worker log with traceId=%s taskUuid=%s; tail:\n%s",
                                    traceId, taskUuid, tail(workerLogs, 30))
                            .isTrue());

            // Verify API serves BM25 hit published by the standalone worker process.
            KnowledgeRetrievalResult retrieved = retrievalPort.retrieve(KnowledgeRetrievalRequest.builder()
                    .principal(principal)
                    .candidateKbUuids(Set.of(fixture.kbUuid()))
                    .rawQuery(marker)
                    .query(marker)
                    .strategy(KnowledgeRetrievalStrategy.builder()
                            .routes(Set.of(KnowledgeRetrievalRoute.BM25))
                            .scopePreflightEnabled(false)
                            .intentRoutingEnabled(false)
                            .relevanceGateEnabled(false)
                            .rerankEnabled(false)
                            .build())
                    .build());
            assertThat(retrieved.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(retrieved.fragments()).isNotEmpty();
            assertThat(retrieved.fragments().get(0).text()).contains(marker);
            assertThat(retrieved.references().bm25Ref().hits()).isNotEmpty();

            log.info("S4-01_XPROC_DRILL traceId={} taskUuid={} apiWorker={} extWorker={} pid={} buildUuid={} bm25Hits={}",
                    traceId, taskUuid, apiConsumer.workerId(), completed.workerId(), workerPid,
                    completed.artifactBuildUuid(), retrieved.references().bm25Ref().hits().size());
        } finally {
            properties.getIndexing().getPersistent().setClaimTypes(previousClaimTypes);
            if (workerProcess != null && workerProcess.isAlive()) {
                workerProcess.destroy();
                if (!workerProcess.waitFor(15, TimeUnit.SECONDS)) {
                    workerProcess.destroyForcibly();
                }
            }
        }
    }

    private KbItemFixture createKbAndUploadWithoutIndexing(Session user, String title,
                                                           String fileName, String content) throws Exception {
        byte[] kbBytes = mvc.perform(post("/knowledge-base/saveOrUpdate")
                        .header(AUTHORIZATION, user.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of(
                                "title", title,
                                "ownerType", "PERSONAL",
                                "ingestTokenEstimator", "openai",
                                "isStrict", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        String kbUuid = json.readTree(kbBytes).at("/data/uuid").asText();

        MockMultipartFile file = new MockMultipartFile("files", fileName, "text/plain",
                content.getBytes(StandardCharsets.UTF_8));
        byte[] uploadBytes = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", kbUuid)
                        .file(file)
                        .param("indexAfterUpload", "false")
                        .header(AUTHORIZATION, user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        String itemUuid = json.readTree(uploadBytes).at("/data/0/itemUuid").asText();
        assertThat(itemUuid).isNotBlank();
        return new KbItemFixture(kbUuid, itemUuid);
    }

    private boolean checkIndexingFinished(String token, String kbUuid) throws Exception {
        byte[] bytes = mvc.perform(get("/knowledge-base/indexing/check")
                        .param("kbUuid", kbUuid)
                        .header(AUTHORIZATION, token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(bytes).path("data").asBoolean();
    }

    private KnowledgePrincipal principalOf(Session user) {
        String userUuid = database.queryForObject("select uuid from adi_user where id = ?", String.class, user.userId());
        return new KnowledgePrincipal(user.userId(), userUuid, false);
    }

    private record KbItemFixture(String kbUuid, String itemUuid) {
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String tail(List<String> lines, int maxLines) {
        int start = Math.max(0, lines.size() - maxLines);
        return String.join("\n", lines.subList(start, lines.size()));
    }
}
