package com.pppp.zhimesh;

import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskStatus;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskType;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTask;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskConsumer;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskRepository;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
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
 * S4-03 end-to-end isolation, dual-worker kill/failover, and per-type rollback
 * tests using real packaged {@code zhimesh-indexing-worker} OS processes.
 */
class WorkerIsolationFailoverAndRollbackIntegrationTest extends ChatStreamIntegrationTest {

    private static final Path WORKER_JAR = Path.of(
            "../zhimesh-indexing-worker/target/zhimesh-indexing-worker-0.0.1-SNAPSHOT.jar");

    @Autowired
    IndexingTaskPort indexingTaskPort;

    @Autowired
    PersistentIndexTaskConsumer apiConsumer;

    @Autowired
    PersistentIndexTaskDispatcher dispatcher;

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
    void withAllWorkersStoppedApiStillChatsEnqueuesAndServesPublishedIndexThenWorkerDrainsBacklog() throws Exception {
        assertThat(WORKER_JAR).exists();
        stubEmbeddings();

        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        List<String> prevTypes = cfg.getClaimTypes();
        cfg.setClaimTypes(List.of());

        WorkerHandle worker = null;
        try (var model = new StreamingModelStub()) {
            registerModel(model);
            model.delayMillis = 10;
            model.finish();

            Session user = login();
            String conv = conversation(user);
            String kbUuid = createKb(user, "S4-03 Isolation KB");
            String doc1Marker = "S4ISOA" + uuid().substring(0, 8).toUpperCase();
            String doc2Marker = "S4ISOB" + uuid().substring(0, 8).toUpperCase();
            String doc1Uuid = uploadDoc(user, kbUuid, "doc1.txt", "Published doc before worker outage " + doc1Marker);

            KnowledgePrincipal principal = principalOf(user);
            // Publish doc1 first via worker.
            IndexingSubmissionResult first = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal)
                    .itemUuids(List.of(doc1Uuid))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .traceId("s4-03-iso-doc1")
                    .build());
            worker = startWorker("FULLTEXT", false, false, 60);
            WorkerHandle firstWorker = worker;
            await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
                PersistentIndexTask done = taskRepository.findByUuid(first.taskUuid()).orElseThrow();
                assertThat(done.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
                assertThat(done.workerId()).contains("-" + firstWorker.pid() + "-");
            });

            // Stop all workers!
            stopWorker(worker, true);
            worker = null;

            // Existing published doc1 remains searchable via BM25 while all workers are down.
            KnowledgeRetrievalResult hit1 = searchBm25(principal, kbUuid, doc1Marker);
            assertThat(hit1.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(hit1.fragments().get(0).text()).contains(doc1Marker);

            // Upload doc2 while zero workers are running -> backlog stays PENDING and queryable.
            String doc2Uuid = uploadDoc(user, kbUuid, "doc2.txt", "Queued doc during worker outage " + doc2Marker);
            IndexingSubmissionResult backlogSub = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal)
                    .itemUuids(List.of(doc2Uuid))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .traceId("s4-03-iso-doc2")
                    .build());
            Thread.sleep(600L);
            assertThat(taskRepository.findByUuid(backlogSub.taskUuid()).orElseThrow().status())
                    .isEqualTo(IndexTaskStatus.PENDING);
            assertThat(checkIndexingFinished(user.token(), kbUuid)).isFalse();

            // API still completes real SSE chat while all workers are down.
            try (var stream = openStream(user, "/chat/process", Map.of(
                    "conversationUuid", conv,
                    "prompt", "still alive without worker",
                    "modelPlatform", "stub",
                    "modelName", "local-test"), uuid())) {
                readUntil(stream, "event:[START]");
                readUntil(stream, "data: first");
                readUntil(stream, "event:[DONE]");
            }

            // Restore one worker -> backlog completes and both docs are searchable via BM25.
            worker = startWorker("FULLTEXT", false, false, 60);
            WorkerHandle restarted = worker;
            await().atMost(Duration.ofSeconds(25)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
                PersistentIndexTask done = taskRepository.findByUuid(backlogSub.taskUuid()).orElseThrow();
                assertThat(done.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
                assertThat(done.workerId()).contains("-" + restarted.pid() + "-");
            });
            assertThat(checkIndexingFinished(user.token(), kbUuid)).isTrue();
            KnowledgeRetrievalResult hit2 = searchBm25(principal, kbUuid, doc2Marker);
            assertThat(hit2.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(hit2.fragments().get(0).text()).contains(doc2Marker);

            System.out.printf("S4-03_ISOLATION_OK doc1WorkerPid=%d restartedPid=%d%n",
                    firstWorker.pid(), restarted.pid());
        } finally {
            cfg.setClaimTypes(prevTypes);
            if (worker != null) {
                stopWorker(worker, false);
            }
        }
    }

    @Test
    @Tag("packaged-service")
    void dualWorkerForceKillTransfersExpiredLeaseWithUniqueVersionAndBatchCloseout() throws Exception {
        assertThat(WORKER_JAR).exists();
        stubEmbeddings();

        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        List<String> prevTypes = cfg.getClaimTypes();
        cfg.setClaimTypes(List.of());

        WorkerHandle worker1 = null;
        WorkerHandle worker2 = null;
        try {
            Session user = login();
            String kbUuid = createKb(user, "S4-03 Failover KB");
            String marker = "S4FAIL" + uuid().substring(0, 8).toUpperCase();
            String itemUuid = uploadDoc(user, kbUuid, "failover.txt",
                    "Dual worker failover content " + marker);
            KnowledgePrincipal principal = principalOf(user);

            // Start worker1 (short 2s lease, NO recovery) and worker2 (takes over via recovery=true, reconcile=true).
            worker1 = startWorker("FULLTEXT", false, false, 2);
            worker2 = startWorker("FULLTEXT", true, true, 2);

            // Create a RUNNING task owned by worker1's epoch=1 with a short expiring lease, then SIGKILL worker1.
            Long kbId = database.queryForObject("select id from adi_knowledge_base where uuid = ?", Long.class, kbUuid);
            Long itemId = database.queryForObject("select id from adi_knowledge_base_item where uuid = ?", Long.class, itemUuid);
            String batchUuid = uuid();
            String taskUuid = uuid();
            String staleWorkerId = "killed-worker-" + worker1.pid();
            taskRepository.insertBatch(batchUuid, kbId, kbUuid, user.userId(),
                    user.userId(), principal.userUuid(), false, "s4-03-failover", "FULLTEXT", false, 0L, true, 1);
            database.update("""
                    insert into adi_knowledge_base_index_task (
                        uuid, batch_uuid, kb_id, kb_uuid, owner_id, kb_item_id, kb_item_uuid,
                        target_version, rebuild_generation, index_type, config_version,
                        requested_by_user_id, requested_by_user_uuid, requested_by_admin, trace_id,
                        status, attempt, max_attempts, worker_id, lease_expires_at, claim_epoch
                    ) values (
                        ?, ?, ?, ?, ?, ?, ?,
                        ?, 1, 'FULLTEXT', 'cfg-failover',
                        ?, ?, false, 's4-03-failover-trace',
                        'RUNNING', 1, 3, ?, CURRENT_TIMESTAMP + interval '1500 milliseconds', 1
                    )
                    """, taskUuid, batchUuid, kbId, kbUuid, user.userId(), itemId, itemUuid,
                    dispatcher.computeTargetVersion("Dual worker failover content " + marker),
                    user.userId(), principal.userUuid(), staleWorkerId);

            // Force-kill worker 1 (SIGKILL) mid-flight.
            stopWorker(worker1, false);
            worker1 = null;

            // Worker 2 must recover expired lease -> RETRY_WAIT -> re-claim (epoch=2, attempt=2) -> SUCCEEDED -> batch COMPLETED.
            WorkerHandle survivor = worker2;
            await().atMost(Duration.ofSeconds(25)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
                PersistentIndexTask done = taskRepository.findByUuid(taskUuid).orElseThrow();
                assertThat(done.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
                assertThat(done.claimEpoch()).isEqualTo(2L);
                assertThat(done.attempt()).isEqualTo(2);
                assertThat(done.workerId()).contains("-" + survivor.pid() + "-");
                assertThat(done.artifactBuildUuid()).isNotBlank();
            });

            // Stale worker 1 late write MUST be rejected by epoch fencing.
            assertThat(taskRepository.markSucceeded(taskUuid, staleWorkerId, 1L, "stale-build")).isFalse();

            String batchStatus = database.queryForObject(
                    "select status from adi_knowledge_base_index_batch where uuid = ?", String.class, batchUuid);
            assertThat(batchStatus).isEqualTo("COMPLETED");
            assertThat(taskRepository.countActiveTasksByOwner().getOrDefault(user.userId(), 0L)).isZero();

            Integer ftStatus = database.queryForObject(
                    "select fulltext_status from adi_knowledge_base_item where uuid = ?", Integer.class, itemUuid);
            assertThat(ftStatus).isEqualTo(FulltextStatusEnum.DONE.getValue());

            Integer bm25Builds = database.queryForObject("""
                    select count(distinct index_build_uuid) from adi_knowledge_base_bm25_document where kb_item_uuid = ?
                    """, Integer.class, itemUuid);
            assertThat(bm25Builds).isEqualTo(1);

            System.out.printf("S4-03_FAILOVER_OK taskUuid=%s survivorPid=%d epoch=2 attempt=2 batch=COMPLETED uniqueBuilds=%d%n",
                    taskUuid, survivor.pid(), bm25Builds);
        } finally {
            cfg.setClaimTypes(prevTypes);
            if (worker1 != null) stopWorker(worker1, false);
            if (worker2 != null) stopWorker(worker2, false);
        }
    }

    @Test
    void perTypeRollbackFromWorkerToApiHandlesBacklogAndNewSubmissions() throws Exception {
        stubEmbeddings();
        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        List<String> prevTypes = cfg.getClaimTypes();
        try {
            Session user = login();
            String kbUuid = createKb(user, "S4-03 Rollback KB");
            String ftDoc1 = uploadDoc(user, kbUuid, "rb-ft1.txt", "Rollback FULLTEXT backlog " + uuid());
            String ftDoc2 = uploadDoc(user, kbUuid, "rb-ft2.txt", "Rollback FULLTEXT fresh " + uuid());
            String embDoc1 = uploadDoc(user, kbUuid, "rb-emb1.txt", "Rollback EMBEDDING backlog " + uuid());
            String embDoc2 = uploadDoc(user, kbUuid, "rb-emb2.txt", "Rollback EMBEDDING fresh " + uuid());
            KnowledgePrincipal principal = principalOf(user);

            // Step 1: pause claiming (simulate worker paused for FULLTEXT) and enqueue backlog.
            cfg.setClaimTypes(List.of());
            IndexingSubmissionResult ftBacklog = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal).itemUuids(List.of(ftDoc1)).indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true).traceId("s4-03-rb-ft-backlog").build());
            Thread.sleep(400L);
            assertThat(taskRepository.findByUuid(ftBacklog.taskUuid()).orElseThrow().status())
                    .isEqualTo(IndexTaskStatus.PENDING);

            // Roll back FULLTEXT to API in-process consumer.
            long ftStart = System.currentTimeMillis();
            cfg.setClaimTypes(List.of("FULLTEXT"));
            apiConsumer.nudge();
            IndexingSubmissionResult ftFresh = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal).itemUuids(List.of(ftDoc2)).indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true).traceId("s4-03-rb-ft-fresh").build());

            await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
                assertThat(taskRepository.findByUuid(ftBacklog.taskUuid()).orElseThrow().status())
                        .isEqualTo(IndexTaskStatus.SUCCEEDED);
                assertThat(taskRepository.findByUuid(ftFresh.taskUuid()).orElseThrow().status())
                        .isEqualTo(IndexTaskStatus.SUCCEEDED);
            });
            long ftElapsedMs = System.currentTimeMillis() - ftStart;
            assertThat(taskRepository.findByUuid(ftBacklog.taskUuid()).orElseThrow().workerId())
                    .isEqualTo(apiConsumer.workerId());
            assertThat(taskRepository.findByUuid(ftFresh.taskUuid()).orElseThrow().workerId())
                    .isEqualTo(apiConsumer.workerId());

            // Step 2: roll back EMBEDDING to API in-process consumer (FULLTEXT already on API).
            IndexingSubmissionResult embBacklog = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal).itemUuids(List.of(embDoc1)).indexTypes(List.of("embedding"))
                    .userWorkspaceOnly(true).traceId("s4-03-rb-emb-backlog").build());
            Thread.sleep(400L);
            assertThat(taskRepository.findByUuid(embBacklog.taskUuid()).orElseThrow().status())
                    .isEqualTo(IndexTaskStatus.PENDING);

            long embStart = System.currentTimeMillis();
            cfg.setClaimTypes(List.of("FULLTEXT", "EMBEDDING"));
            apiConsumer.nudge();
            IndexingSubmissionResult embFresh = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal).itemUuids(List.of(embDoc2)).indexTypes(List.of("embedding"))
                    .userWorkspaceOnly(true).traceId("s4-03-rb-emb-fresh").build());

            await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
                assertThat(taskRepository.findByUuid(embBacklog.taskUuid()).orElseThrow().status())
                        .isEqualTo(IndexTaskStatus.SUCCEEDED);
                assertThat(taskRepository.findByUuid(embFresh.taskUuid()).orElseThrow().status())
                        .isEqualTo(IndexTaskStatus.SUCCEEDED);
            });
            long embElapsedMs = System.currentTimeMillis() - embStart;

            System.out.printf("S4-03_ROLLBACK_OK fulltextMs=%d embeddingMs=%d apiWorker=%s%n",
                    ftElapsedMs, embElapsedMs, apiConsumer.workerId());
        } finally {
            cfg.setClaimTypes(prevTypes);
        }
    }

    private WorkerHandle startWorker(String claimTypes, boolean recovery, boolean reconcile,
                                     long leaseSeconds) throws Exception {
        int port = freePort();
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String tempBase = Files.createTempDirectory("zhimesh-s403-worker").toString();
        ProcessBuilder pb = new ProcessBuilder(
                javaBin, "-Xms128m", "-Xmx512m", "-XX:ActiveProcessorCount=2",
                "-jar", WORKER_JAR.toAbsolutePath().toString());
        Map<String, String> childEnv = pb.environment();
        childEnv.put("ZHIMESH_WORKER_PORT", String.valueOf(port));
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
        childEnv.put("ZHIMESH_INDEXING_PERSISTENT_CLAIM_TYPES", claimTypes);
        childEnv.put("ZHIMESH_INDEXING_PERSISTENT_RECOVERY_ENABLED", String.valueOf(recovery));
        childEnv.put("ZHIMESH_INDEXING_PERSISTENT_RECONCILE_ENABLED", String.valueOf(reconcile));
        childEnv.put("ZHIMESH_INDEXING_PERSISTENT_LEASE_SECONDS", String.valueOf(leaseSeconds));
        childEnv.put("ZHIMESH_INDEXING_PERSISTENT_LEASE_RENEW_INTERVAL_MS", "500");
        childEnv.put("ZHIMESH_INDEXING_PERSISTENT_LEASE_EXPIRED_RETRY_DELAY_SECONDS", "0");
        childEnv.put("ZHIMESH_INDEXING_PERSISTENT_POLL_INTERVAL_MS", "200");
        childEnv.put("ZHIMESH_BM25_ENABLED", "true");
        childEnv.put("ZHIMESH_BM25_AUTO_INDEX", "false");
        pb.redirectErrorStream(true);

        Process process = pb.start();
        List<String> logs = new CopyOnWriteArrayList<>();
        Thread reader = new Thread(() -> {
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    logs.add(line);
                }
            } catch (IOException ignored) {
            }
        }, "s403-worker-log-" + process.pid());
        reader.setDaemon(true);
        reader.start();

        HttpClient http = HttpClient.newHttpClient();
        String url = "http://127.0.0.1:" + port + "/actuator/health/readiness";
        await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(300))
                .ignoreExceptionsInstanceOf(IOException.class)
                .untilAsserted(() -> {
                    assertThat(process.isAlive())
                            .as("Worker exited early:\n%s", String.join("\n", logs.subList(Math.max(0, logs.size() - 30), logs.size())))
                            .isTrue();
                    HttpResponse<String> resp = http.send(
                            HttpRequest.newBuilder(URI.create(url)).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
                    assertThat(resp.statusCode()).isEqualTo(200);
                });
        return new WorkerHandle(process, process.pid(), logs);
    }

    private void stopWorker(WorkerHandle handle, boolean graceful) throws InterruptedException {
        if (!handle.process().isAlive()) {
            return;
        }
        if (graceful) {
            handle.process().destroy();
            if (!handle.process().waitFor(15, TimeUnit.SECONDS)) {
                handle.process().destroyForcibly();
                handle.process().waitFor(5, TimeUnit.SECONDS);
            }
        } else {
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

    private KnowledgeRetrievalResult searchBm25(KnowledgePrincipal principal, String kbUuid, String query) {
        return retrievalPort.retrieve(KnowledgeRetrievalRequest.builder()
                .principal(principal)
                .candidateKbUuids(Set.of(kbUuid))
                .rawQuery(query)
                .query(query)
                .strategy(KnowledgeRetrievalStrategy.builder()
                        .routes(Set.of(KnowledgeRetrievalRoute.BM25))
                        .scopePreflightEnabled(false)
                        .intentRoutingEnabled(false)
                        .relevanceGateEnabled(false)
                        .rerankEnabled(false)
                        .build())
                .build());
    }

    private String createKb(Session user, String title) throws Exception {
        byte[] bytes = mvc.perform(post("/knowledge-base/saveOrUpdate")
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
        return json.readTree(bytes).at("/data/uuid").asText();
    }

    private String uploadDoc(Session user, String kbUuid, String fileName, String content) throws Exception {
        MockMultipartFile file = new MockMultipartFile("files", fileName, "text/plain",
                content.getBytes(StandardCharsets.UTF_8));
        byte[] bytes = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", kbUuid)
                        .file(file)
                        .param("indexAfterUpload", "false")
                        .header(AUTHORIZATION, user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(bytes).at("/data/0/itemUuid").asText();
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

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private record WorkerHandle(Process process, long pid, List<String> logs) {
    }
}
