package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskStatus;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskType;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTask;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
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
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
 * S3-01 end-to-end integration tests on PostgreSQL 16 + Redis:
 * 1. Incremental migration 049 idempotency and verify_schema.sql check.
 * 2. Rollback before commit leaves no task row, no batch row, and no business status change.
 * 3. Committed task survives simulated process exit before execution, is claimed on restart,
 *    publishes BM25 build, and serves queryable BM25 citations.
 * 4. Concurrent duplicate submissions deduplicate into one active task and one publication;
 *    identical idempotency key returns existing task; explicit rebuild after completion allocates
 *    a new rebuild generation.
 */
class PersistentBm25IndexingIntegrationTest extends ApplicationIntegrationTest {

    @Autowired
    IndexingTaskPort indexingTaskPort;

    @Autowired
    PersistentIndexTaskDispatcher dispatcher;

    @Autowired
    PersistentIndexTaskRepository taskRepository;

    @Autowired
    KnowledgeRetrievalPort retrievalPort;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    ZhiMeshProperties properties;

    @Test
    void incrementalMigration049IsIdempotentAndPassesSchemaVerification() throws Exception {
        String migrationSql = Files.readString(Path.of("../db_migration/049_add_indexing_task_schema.sql"));
        database.execute(migrationSql);

        Integer tableCount = database.queryForObject("""
                select count(*) from information_schema.tables
                where table_schema = 'public'
                  and table_name in ('adi_knowledge_base_index_batch', 'adi_knowledge_base_index_task')
                """, Integer.class);
        assertThat(tableCount).isEqualTo(2);

        Integer indexCount = database.queryForObject("""
                select count(*) from pg_indexes
                where schemaname = 'public'
                  and indexname in (
                    'uk_kb_index_batch_uuid',
                    'uk_kb_index_task_uuid',
                    'uk_kb_index_task_active_dedup',
                    'uk_kb_index_task_idempotency',
                    'idx_kb_index_task_claimable',
                    'idx_kb_index_task_lease_recovery'
                  )
                """, Integer.class);
        assertThat(indexCount).isEqualTo(6);
    }

    @Test
    void rollbackBeforeCommitLeavesNoTaskOrBusinessStateChange() throws Exception {
        Session user = login();
        KbItemFixture fixture = createKbAndUploadWithoutIndexing(
                user, "S3-01 Rollback KB", "rollback.txt", "Rollback test content ZMS3ROLLBACK");
        KnowledgePrincipal principal = principalOf(user);

        Long generationBefore = database.queryForObject(
                "select route_profile_generation from adi_knowledge_base where uuid = ?",
                Long.class, fixture.kbUuid());
        database.update("update adi_knowledge_base_item set fulltext_status = 4 where uuid = ?", fixture.itemUuid());

        transactionTemplate.executeWithoutResult(status -> {
            IndexingSubmissionResult insideTx = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal)
                    .itemUuids(List.of(fixture.itemUuid()))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .traceId("s301-rollback-trace")
                    .build());
            assertThat(insideTx.submitted()).isTrue();
            assertThat(taskRepository.findByUuid(insideTx.taskUuid())).isPresent();
            status.setRollbackOnly();
        });

        assertThat(taskRepository.listByItemAndType(fixture.itemUuid(), IndexTaskType.FULLTEXT)).isEmpty();
        Integer batchCount = database.queryForObject(
                "select count(*) from adi_knowledge_base_index_batch where kb_uuid = ?",
                Integer.class, fixture.kbUuid());
        assertThat(batchCount).isZero();
        Integer fulltextStatus = database.queryForObject(
                "select fulltext_status from adi_knowledge_base_item where uuid = ?",
                Integer.class, fixture.itemUuid());
        assertThat(fulltextStatus).isEqualTo(FulltextStatusEnum.FAIL.getValue());
        Long generationAfter = database.queryForObject(
                "select route_profile_generation from adi_knowledge_base where uuid = ?",
                Long.class, fixture.kbUuid());
        assertThat(generationAfter).isEqualTo(generationBefore);
    }

    @Test
    void committedTaskSurvivesExitBeforeExecutionAndServesBm25CitationsAfterRestartClaim() throws Exception {
        Session user = login();
        KbItemFixture fixture = createKbAndUploadWithoutIndexing(
                user, "S3-01 Restart KB", "restart.txt",
                "S3-01 durable BM25 archive token ZMS3DURABLE991 with persistent scheduling.");

        boolean previousConsumerEnabled = properties.getIndexing().getPersistent().isConsumerEnabled();
        properties.getIndexing().getPersistent().setConsumerEnabled(false);
        try {
            // Submit via real HTTP manual single-document fulltext endpoint while consumer is stopped
            mvc.perform(post("/knowledge-base/item/indexing-list")
                            .param("uuids", fixture.itemUuid())
                            .param("indexTypes", "fulltext")
                            .header(AUTHORIZATION, user.token())
                            .header(TraceContext.HEADER, "s301-restart-trace"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data").value(true));

            // Task is durably persisted in PENDING with trace/principal/version metadata; progress reports unfinished
            List<PersistentIndexTask> tasks = taskRepository.listByItemAndType(
                    fixture.itemUuid(), IndexTaskType.FULLTEXT);
            assertThat(tasks).hasSize(1);
            PersistentIndexTask pending = tasks.get(0);
            assertThat(pending.status()).isEqualTo(IndexTaskStatus.PENDING);
            assertThat(pending.traceId()).isEqualTo("s301-restart-trace");
            assertThat(pending.requestedByUserId()).isEqualTo(user.userId());
            assertThat(pending.rebuildGeneration()).isEqualTo(1L);
            assertThat(pending.attempt()).isZero();
            assertThat(pending.claimEpoch()).isZero();
            assertThat(checkIndexingFinished(user.token(), fixture.kbUuid())).isFalse();

            // Simulate restart: a new worker claims and executes the durable PENDING task
            boolean claimed = dispatcher.claimAndExecuteNextFulltextTask("restarted-worker-B");
            assertThat(claimed).isTrue();

            PersistentIndexTask completed = taskRepository.findByUuid(pending.uuid()).orElseThrow();
            assertThat(completed.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
            assertThat(completed.workerId()).isEqualTo("restarted-worker-B");
            assertThat(completed.claimEpoch()).isEqualTo(1L);
            assertThat(completed.attempt()).isEqualTo(1);
            assertThat(completed.artifactBuildUuid()).isNotBlank();

            String batchStatus = database.queryForObject(
                    "select status from adi_knowledge_base_index_batch where uuid = ?",
                    String.class, completed.batchUuid());
            assertThat(batchStatus).isEqualTo("COMPLETED");
            assertThat(checkIndexingFinished(user.token(), fixture.kbUuid())).isTrue();

            Integer fulltextStatus = database.queryForObject(
                    "select fulltext_status from adi_knowledge_base_item where uuid = ?",
                    Integer.class, fixture.itemUuid());
            assertThat(fulltextStatus).isEqualTo(FulltextStatusEnum.DONE.getValue());

            // Verify BM25 retrieval & citations are queryable via KnowledgeRetrievalPort
            float[] vector = new float[384];
            vector[0] = 1.0f;
            when(embeddingModel.embed(anyString())).thenReturn(Response.from(Embedding.from(vector)));
            KnowledgeRetrievalResult retrieved = retrievalPort.retrieve(KnowledgeRetrievalRequest.builder()
                    .principal(principalOf(user))
                    .candidateKbUuids(Set.of(fixture.kbUuid()))
                    .rawQuery("ZMS3DURABLE991")
                    .query("ZMS3DURABLE991")
                    .strategy(KnowledgeRetrievalStrategy.builder()
                            .routes(Set.of(KnowledgeRetrievalRoute.BM25))
                            .scopePreflightEnabled(false)
                            .intentRoutingEnabled(false)
                            .relevanceGateEnabled(false)
                            .rerankEnabled(false)
                            .build())
                    .build());
            assertThat(retrieved.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(retrieved.fragments()).hasSize(1);
            assertThat(retrieved.fragments().get(0).text()).contains("ZMS3DURABLE991");
            assertThat(retrieved.references().bm25Ref().hits()).isNotEmpty();
        } finally {
            properties.getIndexing().getPersistent().setConsumerEnabled(previousConsumerEnabled);
        }
    }

    @Test
    void concurrentDuplicateSubmissionsDeduplicateAndExplicitRebuildAllocatesNewGeneration() throws Exception {
        Session user = login();
        KbItemFixture fixture = createKbAndUploadWithoutIndexing(
                user, "S3-01 Dedup KB", "dedup.txt",
                "S3-01 concurrent deduplication test token ZMS3DEDUP777.");
        KnowledgePrincipal principal = principalOf(user);

        boolean previousConsumerEnabled = properties.getIndexing().getPersistent().isConsumerEnabled();
        properties.getIndexing().getPersistent().setConsumerEnabled(false);
        try {
            int concurrency = 6;
            CountDownLatch ready = new CountDownLatch(concurrency);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(concurrency);
            List<Future<IndexingSubmissionResult>> futures = new ArrayList<>();
            try {
                for (int i = 0; i < concurrency; i++) {
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        start.await(5, TimeUnit.SECONDS);
                        return indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                                .principal(principal)
                                .itemUuids(List.of(fixture.itemUuid()))
                                .indexTypes(List.of("fulltext"))
                                .userWorkspaceOnly(true)
                                .traceId("s301-concurrent-trace")
                                .build());
                    }));
                }
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                start.countDown();

                List<IndexingSubmissionResult> results = new ArrayList<>();
                for (Future<IndexingSubmissionResult> future : futures) {
                    results.add(future.get(10, TimeUnit.SECONDS));
                }
                assertThat(results).allMatch(IndexingSubmissionResult::submitted);
                Set<String> distinctTaskUuids = results.stream()
                        .map(IndexingSubmissionResult::taskUuid)
                        .collect(java.util.stream.Collectors.toSet());
                assertThat(distinctTaskUuids).hasSize(1);
                assertThat(results.stream().filter(r -> !r.deduplicated()).count()).isEqualTo(1L);
            } finally {
                pool.shutdownNow();
            }

            // Re-enable consumer and let the single active task execute to completion
            properties.getIndexing().getPersistent().setConsumerEnabled(true);
            String firstTaskUuid = taskRepository.listByItemAndType(fixture.itemUuid(), IndexTaskType.FULLTEXT)
                    .get(0).uuid();
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                PersistentIndexTask task = taskRepository.findByUuid(firstTaskUuid).orElseThrow();
                assertThat(task.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
            });

            Integer activeBuilds = database.queryForObject("""
                    select count(*) from adi_knowledge_base_index_build
                    where kb_item_uuid = ? and index_type = 'FULLTEXT' and is_active = true
                    """, Integer.class, fixture.itemUuid());
            assertThat(activeBuilds).isEqualTo(1);

            // Explicit rebuild with idempotency key allocates generation 2; repeating same key returns generation 2
            properties.getIndexing().getPersistent().setConsumerEnabled(false);
            IndexingSubmissionResult gen2First = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal)
                    .itemUuids(List.of(fixture.itemUuid()))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .idempotencyKey("explicit-rebuild-req-1")
                    .build());
            assertThat(gen2First.deduplicated()).isFalse();
            assertThat(taskRepository.findByUuid(gen2First.taskUuid()).orElseThrow().rebuildGeneration())
                    .isEqualTo(2L);

            assertThat(dispatcher.claimAndExecuteNextFulltextTask("worker-gen2")).isTrue();
            assertThat(taskRepository.findByUuid(gen2First.taskUuid()).orElseThrow().status())
                    .isEqualTo(IndexTaskStatus.SUCCEEDED);

            IndexingSubmissionResult gen2Repeat = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal)
                    .itemUuids(List.of(fixture.itemUuid()))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .idempotencyKey("explicit-rebuild-req-1")
                    .build());
            assertThat(gen2Repeat.deduplicated()).isTrue();
            assertThat(gen2Repeat.taskUuid()).isEqualTo(gen2First.taskUuid());

            // Another explicit rebuild (new request) allocates generation 3
            IndexingSubmissionResult gen3 = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principal)
                    .itemUuids(List.of(fixture.itemUuid()))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .idempotencyKey("explicit-rebuild-req-2")
                    .build());
            assertThat(gen3.deduplicated()).isFalse();
            assertThat(taskRepository.findByUuid(gen3.taskUuid()).orElseThrow().rebuildGeneration())
                    .isEqualTo(3L);
            assertThat(dispatcher.claimAndExecuteNextFulltextTask("worker-gen3")).isTrue();
            assertThat(taskRepository.findByUuid(gen3.taskUuid()).orElseThrow().status())
                    .isEqualTo(IndexTaskStatus.SUCCEEDED);
        } finally {
            properties.getIndexing().getPersistent().setConsumerEnabled(previousConsumerEnabled);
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
}
