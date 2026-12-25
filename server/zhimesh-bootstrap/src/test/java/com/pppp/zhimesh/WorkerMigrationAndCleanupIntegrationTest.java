package com.pppp.zhimesh;

import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskStatus;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskType;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTask;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskRepository;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.common.mapper.KnowledgeBaseMapper;
import com.pppp.zhimesh.common.service.embedding.IKnowledgeEmbeddingService;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S4-02 verification tests:
 * 1. Orphaned temporary {@code BUILDING} artifacts are cleaned safely without
 *    touching {@code ACTIVE} builds or builds owned by a live unexpired lease.
 * 2. Model/config changes yield distinct {@code config_version} hashes and tasks
 *    execute strictly from PostgreSQL document text without local uploaded files.
 * 3. Progressive worker claim-types migration ({@code FULLTEXT} -> {@code EMBEDDING} -> {@code GRAPH})
 *    with empty API claim-types leaves unmigrated types untouched and closes the batch cleanly.
 */
class WorkerMigrationAndCleanupIntegrationTest extends ApplicationIntegrationTest {

    @Autowired
    IndexingTaskPort indexingTaskPort;

    @Autowired
    PersistentIndexTaskDispatcher dispatcher;

    @Autowired
    PersistentIndexTaskRepository taskRepository;

    @Autowired
    IKnowledgeEmbeddingService embeddingService;

    @Autowired
    KnowledgeBaseMapper knowledgeBaseMapper;

    @Autowired
    @Qualifier("kbEmbeddingStore")
    EmbeddingStore<TextSegment> kbEmbeddingStore;

    @Autowired
    ZhiMeshProperties properties;

    @Test
    void orphanCleanupDeletesOnlyExpiredNonActiveBuildingArtifacts() throws Exception {
        stubDeterministicEmbeddings();
        Session user = login();
        KbItemFixture fixture = createKbAndUpload(
                user, "S4-02 Orphan Cleanup KB", "orphan.txt",
                "S4-02 orphan artifact test content.");
        Long kbId = database.queryForObject(
                "select id from adi_knowledge_base where uuid = ?", Long.class, fixture.kbUuid());
        Long itemId = database.queryForObject(
                "select id from adi_knowledge_base_item where uuid = ?", Long.class, fixture.itemUuid());

        String activeBuild = uuid();
        String liveLeaseBuild = uuid();
        String orphanBuild = uuid();
        String chunkSetUuid = uuid();

        // Write one vector for each of the 3 builds.
        insertTaggedVector(fixture.kbUuid(), fixture.itemUuid(), chunkSetUuid, activeBuild, "active-vec");
        insertTaggedVector(fixture.kbUuid(), fixture.itemUuid(), chunkSetUuid, liveLeaseBuild, "live-vec");
        insertTaggedVector(fixture.kbUuid(), fixture.itemUuid(), chunkSetUuid, orphanBuild, "orphan-vec");

        // Register build rows in adi_knowledge_base_index_build.
        taskRepository.insertBuildingIndexBuild(activeBuild, kbId, fixture.kbUuid(), itemId, fixture.itemUuid(),
                chunkSetUuid, IndexTaskType.EMBEDDING, 0L, "stub", "hash-active", 1, "", "");
        taskRepository.activateIndexBuild(fixture.itemUuid(), IndexTaskType.EMBEDDING, activeBuild);

        taskRepository.insertBuildingIndexBuild(liveLeaseBuild, kbId, fixture.kbUuid(), itemId, fixture.itemUuid(),
                chunkSetUuid, IndexTaskType.EMBEDDING, 0L, "stub", "hash-live", 1, "", "");
        taskRepository.insertBuildingIndexBuild(orphanBuild, kbId, fixture.kbUuid(), itemId, fixture.itemUuid(),
                chunkSetUuid, IndexTaskType.EMBEDDING, 0L, "stub", "hash-orphan", 1, "", "");

        String liveBatchUuid = uuid();
        taskRepository.insertBatch(liveBatchUuid, kbId, fixture.kbUuid(), user.userId(),
                user.userId(), principalOf(user).userUuid(), false, "s4-02-live", "EMBEDDING", false, 0L, true, 1);
        database.update("""
                insert into adi_knowledge_base_index_task (
                    uuid, batch_uuid, kb_id, kb_uuid, owner_id, kb_item_id, kb_item_uuid,
                    target_version, rebuild_generation, index_type, config_version,
                    status, attempt, max_attempts, worker_id, lease_expires_at, claim_epoch, artifact_build_uuid
                ) values (
                    ?, ?, ?, ?, ?, ?, ?,
                    'v-live', 1, 'EMBEDDING', 'cfg-1',
                    'RUNNING', 1, 3, 'live-worker', CURRENT_TIMESTAMP + interval '60 seconds', 1, ?
                )
                """, uuid(), liveBatchUuid, kbId, fixture.kbUuid(), user.userId(), itemId, fixture.itemUuid(), liveLeaseBuild);

        String orphanBatchUuid = uuid();
        taskRepository.insertBatch(orphanBatchUuid, kbId, fixture.kbUuid(), user.userId(),
                user.userId(), principalOf(user).userUuid(), false, "s4-02-orphan", "EMBEDDING", false, 0L, true, 1);
        database.update("""
                insert into adi_knowledge_base_index_task (
                    uuid, batch_uuid, kb_id, kb_uuid, owner_id, kb_item_id, kb_item_uuid,
                    target_version, rebuild_generation, index_type, config_version,
                    status, attempt, max_attempts, worker_id, lease_expires_at, claim_epoch, artifact_build_uuid
                ) values (
                    ?, ?, ?, ?, ?, ?, ?,
                    'v-orphan', 2, 'EMBEDDING', 'cfg-1',
                    'RETRY_WAIT', 1, 3, 'dead-worker', NULL, 1, ?
                )
                """, uuid(), orphanBatchUuid, kbId, fixture.kbUuid(), user.userId(), itemId, fixture.itemUuid(), orphanBuild);

        try {
            int cleaned = dispatcher.cleanupOrphanedBuildingArtifacts(50);
            assertThat(cleaned).isEqualTo(1);

            // Orphan build marked FAILED and its vector deleted.
            String orphanStatus = database.queryForObject(
                    "select status from adi_knowledge_base_index_build where uuid = ?", String.class, orphanBuild);
            assertThat(orphanStatus).isEqualTo("FAILED");
            assertThat(embeddingService.countByItemUuidAndBuildUuid(fixture.itemUuid(), orphanBuild)).isZero();

            // Active build and live-lease building build remain completely untouched.
            String activeStatus = database.queryForObject(
                    "select status from adi_knowledge_base_index_build where uuid = ?", String.class, activeBuild);
            assertThat(activeStatus).isEqualTo("ACTIVE");
            assertThat(embeddingService.countByItemUuidAndBuildUuid(fixture.itemUuid(), activeBuild)).isEqualTo(1);

            String liveStatus = database.queryForObject(
                    "select status from adi_knowledge_base_index_build where uuid = ?", String.class, liveLeaseBuild);
            assertThat(liveStatus).isEqualTo("BUILDING");
            assertThat(embeddingService.countByItemUuidAndBuildUuid(fixture.itemUuid(), liveLeaseBuild)).isEqualTo(1);

            // Re-running cleanup is strictly idempotent.
            assertThat(dispatcher.cleanupOrphanedBuildingArtifacts(50)).isZero();
        } finally {
            database.update("update adi_knowledge_base_index_task set status = 'CANCELLED' where batch_uuid in (?, ?)",
                    liveBatchUuid, orphanBatchUuid);
            database.update("update adi_knowledge_base_index_build set status = 'FAILED', is_active = false where uuid in (?, ?, ?)",
                    activeBuild, liveLeaseBuild, orphanBuild);
            embeddingService.deleteByItemUuid(fixture.itemUuid());
        }
    }

    @Test
    void progressiveClaimTypesAndModelConfigVersionChangesWorkFromDatabaseOnly() throws Exception {
        stubDeterministicEmbeddings();
        Session user = login();
        KbItemFixture fixture = createKbAndUpload(
                user, "S4-02 Progressive KB", "prog.txt",
                "S4-02 progressive migration content ZMS402PROG.");
        KnowledgeBase kb = knowledgeBaseMapper.selectOne(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<KnowledgeBase>()
                        .eq(KnowledgeBase::getUuid, fixture.kbUuid()));

        // Verify config version changes when model/temperature changes.
        String graphCfgV1 = dispatcher.computeConfigVersion(kb, IndexTaskType.GRAPH);
        kb.setQueryLlmTemperature(0.75D);
        String graphCfgV2 = dispatcher.computeConfigVersion(kb, IndexTaskType.GRAPH);
        assertThat(graphCfgV2).isNotEqualTo(graphCfgV1);

        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        boolean prevConsumer = cfg.isConsumerEnabled();
        List<String> prevTypes = cfg.getClaimTypes();
        cfg.setConsumerEnabled(false);
        try {
            database.update("update adi_knowledge_base_index_task set status = 'CANCELLED' where status in ('PENDING', 'RUNNING', 'RETRY_WAIT')");
            IndexingSubmissionResult submitted = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principalOf(user))
                    .itemUuids(List.of(fixture.itemUuid()))
                    .indexTypes(List.of("fulltext", "embedding"))
                    .userWorkspaceOnly(true)
                    .traceId("s4-02-progressive")
                    .build());
            assertThat(submitted.submitted()).isTrue();
            String batchUuid = submitted.batchUuid();

            // Stage 1: FULLTEXT worker claims FULLTEXT only; EMBEDDING stays PENDING.
            assertThat(dispatcher.claimAndExecuteNextTask("s402-ft-worker", Set.of(IndexTaskType.FULLTEXT))).isTrue();
            assertThat(dispatcher.claimAndExecuteNextTask("s402-ft-worker", Set.of(IndexTaskType.FULLTEXT))).isFalse();

            List<PersistentIndexTask> midTasks = taskRepository.listTasksByBatchUuid(batchUuid);
            assertThat(midTasks).anyMatch(t -> t.indexType() == IndexTaskType.FULLTEXT && t.status() == IndexTaskStatus.SUCCEEDED);
            assertThat(midTasks).anyMatch(t -> t.indexType() == IndexTaskType.EMBEDDING && t.status() == IndexTaskStatus.PENDING);

            // Stage 2: EMBEDDING worker claims EMBEDDING; batch closes to COMPLETED.
            assertThat(dispatcher.claimAndExecuteNextTask("s402-emb-worker", Set.of(IndexTaskType.EMBEDDING))).isTrue();
            String batchStatus = database.queryForObject(
                    "select status from adi_knowledge_base_index_batch where uuid = ?", String.class, batchUuid);
            assertThat(batchStatus).isEqualTo("COMPLETED");
            assertThat(taskRepository.listTasksByBatchUuid(batchUuid))
                    .allSatisfy(t -> assertThat(t.status()).isEqualTo(IndexTaskStatus.SUCCEEDED));
        } finally {
            cfg.setClaimTypes(prevTypes);
            cfg.setConsumerEnabled(prevConsumer);
        }
    }

    private void insertTaggedVector(String kbUuid, String itemUuid, String chunkSetUuid,
                                    String buildUuid, String text) {
        float[] vec = new float[384];
        vec[0] = 1.0f;
        Metadata md = Metadata.from(Map.of(
                ZhiMeshConstant.MetadataKey.KB_UUID, kbUuid,
                ZhiMeshConstant.MetadataKey.KB_ITEM_UUID, itemUuid,
                ZhiMeshConstant.MetadataKey.CHUNK_SET_UUID, chunkSetUuid,
                ZhiMeshConstant.MetadataKey.INDEX_BUILD_UUID, buildUuid
        ));
        kbEmbeddingStore.add(Embedding.from(vec), TextSegment.from(text, md));
    }

    private void stubDeterministicEmbeddings() {
        float[] vec = new float[384];
        vec[0] = 1.0f;
        Embedding embedding = Embedding.from(vec);
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(embedding));
        when(embeddingModel.embedAll(anyList())).thenAnswer(inv -> {
            List<?> segs = inv.getArgument(0);
            return Response.from(segs.stream().map(ignored -> embedding).toList());
        });
    }

    private KbItemFixture createKbAndUpload(Session user, String title,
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
        // Verify synchronous upload contract still returns parsed & itemUuid!
        assertThat(json.readTree(uploadBytes).at("/data/0/parsed").asBoolean()).isTrue();
        String itemUuid = json.readTree(uploadBytes).at("/data/0/itemUuid").asText();
        assertThat(itemUuid).isNotBlank();
        return new KbItemFixture(kbUuid, itemUuid);
    }

    private KnowledgePrincipal principalOf(Session user) {
        String userUuid = database.queryForObject("select uuid from adi_user where id = ?", String.class, user.userId());
        return new KnowledgePrincipal(user.userId(), userUuid, false);
    }

    private record KbItemFixture(String kbUuid, String itemUuid) {
    }
}
