package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.kernel.enums.GraphicalStatusEnum;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.GraphWriteLockCoordinator;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexBatchStatus;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskStatus;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskType;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexBatch;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTask;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskRepository;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PublishedIndexBuildLookup;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.common.service.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingStore;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_ACTIVE_SSE_COUNT;
import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_INDEXING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S3-03 end-to-end integration tests on real PostgreSQL 16 + Redis:
 * 1. Migration 050 idempotency and graph lock table verification.
 * 2. Versioned vector writes: unpublished/crashed build is invisible to readers,
 *    expired worker cleans up ONLY its own temporary build, and retry publishes
 *    exactly one active version.
 * 3. Cross-process graph write lock: FULL_WIPE vs DOC_BUILD mutual exclusion,
 *    expiry takeover with fencing token, and stale holder rejection.
 * 4. Mixed batch (fulltext + embedding + graph), partial failure reconciliation,
 *    multi-team-member concurrent submissions, interrupted batch closeout, and
 *    Redis owner-counter recovery from PostgreSQL durable state.
 */
class PersistentBatchAndArtifactVersioningIntegrationTest extends ApplicationIntegrationTest {

    @Autowired
    IndexingTaskPort indexingTaskPort;

    @Autowired
    PersistentIndexTaskDispatcher dispatcher;

    @Autowired
    PersistentIndexTaskRepository taskRepository;

    @Autowired
    PublishedIndexBuildLookup publishedBuildLookup;

    @Autowired
    GraphWriteLockCoordinator graphWriteLockCoordinator;

    @Autowired
    IKnowledgeEmbeddingService embeddingService;

    @Autowired
    @Qualifier("kbEmbeddingStore")
    EmbeddingStore<TextSegment> kbEmbeddingStore;

    @Autowired
    KnowledgeRetrievalPort retrievalPort;

    @Autowired
    ZhiMeshProperties properties;

    @Test
    void migration050IsIdempotentAndInstallsGraphWriteLockTable() throws Exception {
        String migrationSql = Files.readString(Path.of("../db_migration/050_add_graph_write_lock.sql"));
        database.execute(migrationSql);

        Integer tableCount = database.queryForObject("""
                select count(*) from information_schema.tables
                where table_schema = 'public' and table_name = 'adi_knowledge_base_graph_lock'
                """, Integer.class);
        assertThat(tableCount).isEqualTo(1);

        Integer indexCount = database.queryForObject("""
                select count(*) from pg_indexes
                where schemaname = 'public' and indexname = 'idx_kb_graph_lock_expiry'
                """, Integer.class);
        assertThat(indexCount).isEqualTo(1);
    }

    @Test
    void unpublishedVectorVersionIsHiddenAndStaleWorkerCannotDeletePublishedBuild() throws Exception {
        stubDeterministicEmbeddings();
        Session user = login();
        KbItemFixture fixture = createKbAndUpload(
                user, "S3-03 Vector Versioning KB", "vec.txt",
                "S3-03 published vector content ZMS3VECLIVE");

        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        boolean prevConsumer = cfg.isConsumerEnabled();
        cfg.setConsumerEnabled(false);
        try {
            database.update("update adi_knowledge_base_index_task set status = 'CANCELLED' where status in ('PENDING', 'RUNNING', 'RETRY_WAIT')");
            // Submit a persistent EMBEDDING task and run it to publish build-live
            IndexingSubmissionResult submitted = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principalOf(user))
                    .itemUuids(List.of(fixture.itemUuid()))
                    .indexTypes(List.of("embedding"))
                    .userWorkspaceOnly(true)
                    .traceId("s303-vec-live")
                    .build());
            assertThat(submitted.submitted()).isTrue();
            assertThat(dispatcher.claimAndExecuteNextTask("vec-worker-B")).isTrue();

            PersistentIndexTask completed = taskRepository.findByUuid(submitted.taskUuid()).orElseThrow();
            assertThat(completed.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
            String liveBuildUuid = completed.artifactBuildUuid();
            assertThat(liveBuildUuid).isNotBlank();
            assertThat(embeddingService.countByItemUuidAndBuildUuid(fixture.itemUuid(), liveBuildUuid)).isEqualTo(1);

            // Simulate a stale/crashed worker A having written vectors for an uncommitted build-stale
            String staleBuildUuid = UuidUtil.createShort();
            taskRepository.insertBuildingIndexBuild(
                    staleBuildUuid, fixture.kbId(), fixture.kbUuid(), fixture.itemId(), fixture.itemUuid(),
                    "chunk-set-stale", IndexTaskType.EMBEDDING, 0L, "stub",
                    "stale-hash-" + staleBuildUuid, 1, "", "");
            float[] vec = new float[384];
            vec[0] = 1.0f;
            Metadata staleMd = new Metadata(Map.of(
                    ZhiMeshConstant.MetadataKey.KB_UUID, fixture.kbUuid(),
                    ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, fixture.itemUuid(),
                    ZhiMeshConstant.MetadataKey.CHUNK_SET_UUID, "chunk-set-stale",
                    ZhiMeshConstant.MetadataKey.INDEX_BUILD_UUID, staleBuildUuid));
            kbEmbeddingStore.add(Embedding.from(vec),
                    TextSegment.from("STALE-UNPUBLISHED-VECTOR-ZMS3BAD", staleMd));
            assertThat(embeddingService.countByItemUuidAndBuildUuid(fixture.itemUuid(), staleBuildUuid)).isEqualTo(1);

            // Reader MUST return ONLY the published live build and NEVER the stale build
            KnowledgeRetrievalResult retrieved = retrievalPort.retrieve(KnowledgeRetrievalRequest.builder()
                    .principal(principalOf(user))
                    .candidateKbUuids(Set.of(fixture.kbUuid()))
                    .rawQuery("ZMS3VECLIVE")
                    .query("ZMS3VECLIVE")
                    .strategy(KnowledgeRetrievalStrategy.builder()
                            .routes(Set.of(KnowledgeRetrievalRoute.VECTOR))
                            .scopePreflightEnabled(false)
                            .intentRoutingEnabled(false)
                            .relevanceGateEnabled(false)
                            .rerankEnabled(false)
                            .build())
                    .build());
            assertThat(retrieved.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(retrieved.fragments()).hasSize(1);
            assertThat(retrieved.fragments().get(0).text()).contains("ZMS3VECLIVE");
            assertThat(retrieved.fragments().get(0).text()).doesNotContain("STALE-UNPUBLISHED-VECTOR-ZMS3BAD");

            // Stale worker cleanup removes ONLY its own buildUuid and leaves liveBuildUuid untouched
            embeddingService.deleteByItemUuidAndBuildUuid(fixture.itemUuid(), staleBuildUuid);
            taskRepository.failIndexBuild(staleBuildUuid, "STALE_EPOCH", "expired before publish");
            assertThat(embeddingService.countByItemUuidAndBuildUuid(fixture.itemUuid(), staleBuildUuid)).isZero();
            assertThat(embeddingService.countByItemUuidAndBuildUuid(fixture.itemUuid(), liveBuildUuid)).isEqualTo(1);
            assertThat(publishedBuildLookup.findActiveBuildUuids(Set.of(fixture.kbUuid()), IndexTaskType.EMBEDDING))
                    .containsEntry(fixture.itemUuid(), liveBuildUuid);

            Integer embStatus = database.queryForObject(
                    "select embedding_status from adi_knowledge_base_item where uuid = ?",
                    Integer.class, fixture.itemUuid());
            assertThat(embStatus).isEqualTo(EmbeddingStatusEnum.DONE.getValue());
        } finally {
            cfg.setConsumerEnabled(prevConsumer);
        }
    }

    @Test
    void crossProcessGraphWriteLockEnforcesMutualExclusionAndFencingTokenTakeover() {
        String kbUuid = "lockkb" + uuid().substring(0, 12);

        // Worker A acquires FULL_WIPE lock (fencing=1)
        GraphWriteLockCoordinator.GraphWriteLease wipeLease = graphWriteLockCoordinator
                .tryAcquire(kbUuid, "worker-wipe-A", GraphWriteLockCoordinator.MODE_FULL_WIPE, 2L)
                .orElseThrow();
        assertThat(wipeLease.fencingToken()).isEqualTo(1L);
        assertThat(graphWriteLockCoordinator.isLocked(kbUuid)).isTrue();

        // Worker B cannot acquire DOC_BUILD on the same KB while FULL_WIPE is held
        assertThat(graphWriteLockCoordinator.tryAcquire(
                kbUuid, "worker-doc-B", GraphWriteLockCoordinator.MODE_DOC_BUILD, 10L)).isEmpty();

        // Unrelated KB is NOT blocked
        String otherKbUuid = "other" + uuid().substring(0, 12);
        GraphWriteLockCoordinator.GraphWriteLease otherLease = graphWriteLockCoordinator
                .tryAcquire(otherKbUuid, "worker-doc-B", GraphWriteLockCoordinator.MODE_DOC_BUILD, 10L)
                .orElseThrow();
        assertThat(graphWriteLockCoordinator.release(otherLease)).isTrue();

        // Wait for A's DB lease to expire, then B takes over (fencing=2)
        await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(100)).until(() ->
                Boolean.TRUE.equals(database.queryForObject("""
                        select lease_expires_at <= CURRENT_TIMESTAMP
                        from adi_knowledge_base_graph_lock where kb_uuid = ?
                        """, Boolean.class, kbUuid)));

        GraphWriteLockCoordinator.GraphWriteLease docLeaseB = graphWriteLockCoordinator
                .tryAcquire(kbUuid, "worker-doc-B", GraphWriteLockCoordinator.MODE_DOC_BUILD, 30L)
                .orElseThrow();
        assertThat(docLeaseB.fencingToken()).isEqualTo(2L);

        // Stale holder A cannot renew or release B's lock
        assertThat(graphWriteLockCoordinator.renew(wipeLease, 30L)).isFalse();
        assertThat(graphWriteLockCoordinator.release(wipeLease)).isFalse();
        assertThat(graphWriteLockCoordinator.isLocked(kbUuid)).isTrue();

        // Current holder B renews and releases cleanly
        assertThat(graphWriteLockCoordinator.renew(docLeaseB, 30L)).isTrue();
        assertThat(graphWriteLockCoordinator.release(docLeaseB)).isTrue();
        assertThat(graphWriteLockCoordinator.isLocked(kbUuid)).isFalse();
    }

    @Test
    void mixedBatchPartialFailureConcurrentTeamSubmissionsAndRedisRecovery() throws Exception {
        stubDeterministicEmbeddings();
        Session owner = login();
        Session contributor = login();
        String teamUuid = uuid();
        Long teamId = database.queryForObject("""
                insert into adi_team(uuid, name, remark, creator_id) values (?, 'S3-03 Team', 'batch', ?) returning id
                """, Long.class, teamUuid, owner.userId());
        database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'OWNER')", teamId, owner.userId());
        database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'CONTRIBUTOR')", teamId, contributor.userId());

        JsonNode kbData = postForData(owner.token(), "/knowledge-base/saveOrUpdate", Map.of(
                "title", "S3-03 Mixed Batch Team KB",
                "ownerType", "TEAM",
                "teamUuid", teamUuid,
                "ingestTokenEstimator", "openai",
                "isStrict", false));
        long kbId = kbData.path("id").asLong();
        String kbUuid = kbData.path("uuid").asText();

        String item1 = uploadWithoutIndexing(owner, kbUuid, "doc-1.txt", "S3-03 team doc one alpha.");
        String item2 = uploadWithoutIndexing(contributor, kbUuid, "doc-2.txt", "S3-03 team doc two beta.");

        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        boolean prevConsumer = cfg.isConsumerEnabled();
        cfg.setConsumerEnabled(false);
        try {
            // 1. Two team members concurrently submit mixed fulltext + embedding batches
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            ExecutorService pool = Executors.newFixedThreadPool(2);
            List<Future<IndexingSubmissionResult>> futures = new ArrayList<>();
            try {
                for (Session actor : List.of(owner, contributor)) {
                    KnowledgePrincipal principal = principalOf(actor);
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        start.await(5, TimeUnit.SECONDS);
                        return indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                                .principal(principal)
                                .itemUuids(List.of(item1, item2))
                                .indexTypes(List.of("fulltext", "embedding"))
                                .userWorkspaceOnly(true)
                                .traceId("s303-team-race")
                                .build());
                    }));
                }
                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                start.countDown();
                for (Future<IndexingSubmissionResult> f : futures) {
                    assertThat(f.get(10, TimeUnit.SECONDS).submitted()).isTrue();
                }
            } finally {
                pool.shutdownNow();
            }

            // Exactly 4 active tasks (2 items x 2 types) thanks to DB unique dedup index
            Integer activeCount = database.queryForObject("""
                    select count(*) from adi_knowledge_base_index_task
                    where kb_uuid = ? and status in ('PENDING', 'RUNNING', 'RETRY_WAIT')
                    """, Integer.class, kbUuid);
            assertThat(activeCount).isEqualTo(4);

            // 2. Redis USER_INDEXING recovery from PostgreSQL durable task counts
            String ownerLockKey = MessageFormat.format(USER_INDEXING, owner.userId());
            redis.delete(ownerLockKey);
            dispatcher.reconcileOwnerIndexingRedisCounters();
            assertThat(redis.opsForValue().get(ownerLockKey)).isEqualTo("4");
            redis.delete(ownerLockKey);

            // 3. Drain all 4 tasks -> all SUCCEEDED and queryable by batch
            while (dispatcher.claimAndExecuteNextTask("batch-worker")) {
                // drain
            }
            Integer succeededCount = database.queryForObject("""
                    select count(*) from adi_knowledge_base_index_task
                    where kb_uuid = ? and status = 'SUCCEEDED'
                    """, Integer.class, kbUuid);
            assertThat(succeededCount).isEqualTo(4);
            assertThat(database.queryForObject("select fulltext_status from adi_knowledge_base_item where uuid = ?",
                    Integer.class, item1)).isEqualTo(FulltextStatusEnum.DONE.getValue());
            assertThat(database.queryForObject("select embedding_status from adi_knowledge_base_item where uuid = ?",
                    Integer.class, item2)).isEqualTo(EmbeddingStatusEnum.DONE.getValue());

            // 4. Mixed fulltext + graph batch with simulated partial failure & interrupted batch closeout
            String partialBatchUuid = UuidUtil.createShort();
            taskRepository.insertBatch(
                    partialBatchUuid, kbId, kbUuid, owner.userId(),
                    owner.userId(), "owner", false, "s303-partial",
                    "FULLTEXT,GRAPH", false, 0L, true, 2);
            taskRepository.tryInsertTask(
                    UuidUtil.createShort(), partialBatchUuid, kbId, kbUuid, owner.userId(),
                    1L, item1, "v1", 99L, IndexTaskType.FULLTEXT, "cfg", "p1",
                    owner.userId(), "owner", false, "s303-partial", 1);
            String failedTaskUuid = UuidUtil.createShort();
            taskRepository.tryInsertTask(
                    failedTaskUuid, partialBatchUuid, kbId, kbUuid, owner.userId(),
                    2L, item2, "v1", 99L, IndexTaskType.GRAPH, "cfg", "p2",
                    owner.userId(), "owner", false, "s303-partial", 1);
            database.update("update adi_knowledge_base_index_task set status = 'SUCCEEDED' where batch_uuid = ? and index_type = 'FULLTEXT'",
                    partialBatchUuid);
            database.update("update adi_knowledge_base_index_task set status = 'FAILED', error_type = 'LLM_TIMEOUT' where uuid = ?",
                    failedTaskUuid);

            // Batch is still OPEN (simulating crash before closeout) -> reconcileOpenBatches closes as PARTIAL_FAILED
            assertThat(dispatcher.reconcileOpenBatches()).isGreaterThanOrEqualTo(1);
            PersistentIndexBatch closedBatch = taskRepository.findBatchByUuid(partialBatchUuid).orElseThrow();
            assertThat(closedBatch.status()).isEqualTo(IndexBatchStatus.PARTIAL_FAILED);
            assertThat(closedBatch.completedTaskCount()).isEqualTo(1);
            assertThat(closedBatch.failedTaskCount()).isEqualTo(1);
            assertThat(taskRepository.listTasksByBatchUuid(partialBatchUuid)).hasSize(2);
            assertThat(database.queryForObject(
                    "select graphical_status from adi_knowledge_base_item where uuid = ?",
                    Integer.class, item2)).isNotEqualTo(GraphicalStatusEnum.DOING.getValue());

            // Full-KB rebuild via IndexingTaskPort routes cleanly through persistent batch
            IndexingSubmissionResult fullRebuild = indexingTaskPort.submitKnowledgeBase(
                    KnowledgeBaseIndexingCommand.builder()
                            .principal(principalOf(owner))
                            .kbUuid(kbUuid)
                            .indexTypes(List.of("fulltext", "embedding"))
                            .userWorkspaceOnly(true)
                            .traceId("s303-full-rebuild")
                            .build());
            assertThat(fullRebuild.submitted()).isTrue();
            assertThat(fullRebuild.batchUuid()).isNotBlank();
            assertThat(taskRepository.listTasksByBatchUuid(fullRebuild.batchUuid())).hasSize(4);
            // Cancel the unexecuted full-rebuild tasks before restoring consumerEnabled so
            // Mockito's @MockitoBean reset between test methods never triggers background NPE retries.
            dispatcher.cancelActiveTasksForKnowledgeBase(kbUuid, "Test cleanup");
        } finally {
            cfg.setConsumerEnabled(prevConsumer);
        }
    }

    private KbItemFixture createKbAndUpload(Session user, String title,
                                              String fileName, String content) throws Exception {
        JsonNode kbData = postForData(user.token(), "/knowledge-base/saveOrUpdate", Map.of(
                "title", title,
                "ownerType", "PERSONAL",
                "ingestTokenEstimator", "openai",
                "isStrict", false));
        long kbId = kbData.path("id").asLong();
        String kbUuid = kbData.path("uuid").asText();
        String itemUuid = uploadWithoutIndexing(user, kbUuid, fileName, content);
        long itemId = database.queryForObject(
                "select id from adi_knowledge_base_item where uuid = ?", Long.class, itemUuid);
        return new KbItemFixture(kbId, kbUuid, itemId, itemUuid);
    }

    private String uploadWithoutIndexing(Session user, String kbUuid, String fileName, String content)
            throws Exception {
        MockMultipartFile file = new MockMultipartFile("files", fileName, "text/plain",
                content.getBytes(StandardCharsets.UTF_8));
        byte[] uploadBytes = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", kbUuid)
                        .file(file)
                        .param("indexAfterUpload", "false")
                        .header(AUTHORIZATION, user.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(uploadBytes).at("/data/0/itemUuid").asText();
    }

    private JsonNode postForData(String token, String path, Map<String, ?> body) throws Exception {
        byte[] response = mvc.perform(post(path)
                        .header(AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(response).path("data");
    }

    private KnowledgePrincipal principalOf(Session user) {
        String userUuid = database.queryForObject("select uuid from adi_user where id = ?", String.class, user.userId());
        return new KnowledgePrincipal(user.userId(), userUuid, false);
    }

    private void stubDeterministicEmbeddings() {
        float[] vector = new float[384];
        vector[0] = 1.0f;
        Embedding embedding = Embedding.from(vector);
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(embedding));
        when(embeddingModel.embedAll(anyList())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream().map(ignored -> embedding).toList());
        });
    }

    private record KbItemFixture(long kbId, String kbUuid, long itemId, String itemUuid) {
    }
}
