package com.pppp.zhimesh;

import com.pppp.zhimesh.common.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.IndexTaskStatus;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTask;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.common.knowledge.indexing.persistent.PersistentIndexTaskRepository;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S3-02 dual-executor lease renewal, takeover, late-write fencing, budget exhaustion,
 * and non-terminal cancellation integration tests on real PostgreSQL 16 + Redis.
 */
class PersistentLeaseRecoveryIntegrationTest extends ApplicationIntegrationTest {

    @Autowired
    IndexingTaskPort indexingTaskPort;

    @Autowired
    PersistentIndexTaskDispatcher dispatcher;

    @Autowired
    PersistentIndexTaskRepository taskRepository;

    @Autowired
    ZhiMeshProperties properties;

    @Test
    void workerBPreservesActivelyRenewedTaskThenTakesOverAfterPauseAndRejectsLateWriteFromA() throws Exception {
        Session user = login();
        KbItemFixture fixture = createKbAndUploadWithoutIndexing(
                user, "S3-02 Drill KB", "drill.txt",
                "S3-02 dual executor takeover token ZMS3TAKEOVER404.");

        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        boolean prevConsumer = cfg.isConsumerEnabled();
        long prevLease = cfg.getLeaseSeconds();
        long prevExpiredDelay = cfg.getLeaseExpiredRetryDelaySeconds();
        cfg.setConsumerEnabled(false);
        cfg.setLeaseSeconds(2L);
        cfg.setLeaseExpiredRetryDelaySeconds(0L);
        try {
            IndexingSubmissionResult submitted = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principalOf(user))
                    .itemUuids(List.of(fixture.itemUuid()))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .traceId("s302-dual-drill")
                    .build());
            assertThat(submitted.submitted()).isTrue();
            String taskUuid = submitted.taskUuid();

            // 1. Worker A claims task (epoch=1)
            PersistentIndexTask claimedByA = dispatcher.claimNextFulltextTask("worker-A").orElseThrow();
            assertThat(claimedByA.uuid()).isEqualTo(taskUuid);
            assertThat(claimedByA.workerId()).isEqualTo("worker-A");
            assertThat(claimedByA.claimEpoch()).isEqualTo(1L);
            assertThat(claimedByA.attempt()).isEqualTo(1);
            System.out.printf("DRILL_CLAIM_A task=%s worker=%s epoch=%d time=%s%n",
                    taskUuid, claimedByA.workerId(), claimedByA.claimEpoch(), Instant.now());

            // 2. While A actively renews, Worker B runs recovery & claim -> preserves A's state
            assertThat(taskRepository.renewLease(taskUuid, "worker-A", 1L, 3L)).isTrue();
            assertThat(dispatcher.recoverExpiredLeases()).isZero();
            assertThat(dispatcher.claimNextFulltextTask("worker-B")).isEmpty();
            PersistentIndexTask stillRunningA = taskRepository.findByUuid(taskUuid).orElseThrow();
            assertThat(stillRunningA.status()).isEqualTo(IndexTaskStatus.RUNNING);
            assertThat(stillRunningA.workerId()).isEqualTo("worker-A");
            assertThat(stillRunningA.claimEpoch()).isEqualTo(1L);

            // 3. Pause A until PostgreSQL clock passes lease_expires_at (use 1s renewal then wait)
            assertThat(taskRepository.renewLease(taskUuid, "worker-A", 1L, 1L)).isTrue();
            await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(100)).until(() ->
                    Boolean.TRUE.equals(database.queryForObject("""
                            select lease_expires_at <= CURRENT_TIMESTAMP
                            from adi_knowledge_base_index_task where uuid = ?
                            """, Boolean.class, taskUuid)));

            // 4. Worker B recovers expired lease -> RETRY_WAIT, then claims (epoch=2) and completes
            int recovered = dispatcher.recoverExpiredLeases();
            assertThat(recovered).isEqualTo(1);
            PersistentIndexTask retryWait = taskRepository.findByUuid(taskUuid).orElseThrow();
            assertThat(retryWait.status()).isEqualTo(IndexTaskStatus.RETRY_WAIT);
            assertThat(retryWait.errorType()).isEqualTo("LEASE_EXPIRED");
            System.out.printf("DRILL_EXPIRED task=%s status=%s epoch=%d time=%s%n",
                    taskUuid, retryWait.status(), retryWait.claimEpoch(), Instant.now());

            cfg.setLeaseSeconds(30L);
            boolean bExecuted = dispatcher.claimAndExecuteNextFulltextTask("worker-B");
            assertThat(bExecuted).isTrue();
            PersistentIndexTask completedByB = taskRepository.findByUuid(taskUuid).orElseThrow();
            assertThat(completedByB.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
            assertThat(completedByB.workerId()).isEqualTo("worker-B");
            assertThat(completedByB.claimEpoch()).isEqualTo(2L);
            assertThat(completedByB.attempt()).isEqualTo(2);
            assertThat(completedByB.artifactBuildUuid()).isNotBlank();
            System.out.printf("DRILL_COMPLETE_B task=%s worker=%s epoch=%d build=%s time=%s%n",
                    taskUuid, completedByB.workerId(), completedByB.claimEpoch(),
                    completedByB.artifactBuildUuid(), Instant.now());

            // 5. Resume paused Worker A -> late renewal, late publish, and late failure are all rejected
            assertThat(taskRepository.renewLease(taskUuid, "worker-A", 1L, 30L)).isFalse();
            assertThat(taskRepository.markSucceeded(taskUuid, "worker-A", 1L, "stale-build-A")).isFalse();
            assertThat(taskRepository.markFailed(taskUuid, "worker-A", 1L, "LateError", "stale")).isFalse();
            dispatcher.executeClaimedFulltextTask(claimedByA);

            // Final state remains Worker B's epoch=2 publication intact
            PersistentIndexTask finalTask = taskRepository.findByUuid(taskUuid).orElseThrow();
            assertThat(finalTask.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
            assertThat(finalTask.workerId()).isEqualTo("worker-B");
            assertThat(finalTask.claimEpoch()).isEqualTo(2L);
            assertThat(finalTask.artifactBuildUuid()).isEqualTo(completedByB.artifactBuildUuid());
            Integer itemStatus = database.queryForObject(
                    "select fulltext_status from adi_knowledge_base_item where uuid = ?",
                    Integer.class, fixture.itemUuid());
            assertThat(itemStatus).isEqualTo(FulltextStatusEnum.DONE.getValue());
        } finally {
            cfg.setLeaseSeconds(prevLease);
            cfg.setLeaseExpiredRetryDelaySeconds(prevExpiredDelay);
            cfg.setConsumerEnabled(prevConsumer);
        }
    }

    @Test
    void exhaustedLeaseBudgetTransitionsToFailedAndContentEditCancelsRunningTask() throws Exception {
        Session user = login();
        KbItemFixture exhaustedFixture = createKbAndUploadWithoutIndexing(
                user, "S3-02 Budget KB", "budget.txt", "Budget exhaustion test content.");
        KbItemFixture editCancelFixture = createKbAndUploadWithoutIndexing(
                user, "S3-02 Cancel KB", "cancel.txt", "Original content before edit.");

        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        boolean prevConsumer = cfg.isConsumerEnabled();
        long prevLease = cfg.getLeaseSeconds();
        int prevMaxAttempts = cfg.getMaxAttempts();
        cfg.setConsumerEnabled(false);
        cfg.setLeaseSeconds(1L);
        cfg.setMaxAttempts(1);
        try {
            // Part A: maxAttempts=1 lease expiration -> terminal FAILED + item fulltext_status=FAIL
            IndexingSubmissionResult budgetSub = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principalOf(user))
                    .itemUuids(List.of(exhaustedFixture.itemUuid()))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .build());
            PersistentIndexTask claimed = dispatcher.claimNextFulltextTask("worker-budget").orElseThrow();
            assertThat(claimed.uuid()).isEqualTo(budgetSub.taskUuid());

            await().atMost(Duration.ofSeconds(5)).pollInterval(Duration.ofMillis(100)).until(() ->
                    Boolean.TRUE.equals(database.queryForObject("""
                            select lease_expires_at <= CURRENT_TIMESTAMP
                            from adi_knowledge_base_index_task where uuid = ?
                            """, Boolean.class, claimed.uuid())));

            assertThat(dispatcher.recoverExpiredLeases()).isEqualTo(1);
            PersistentIndexTask failed = taskRepository.findByUuid(claimed.uuid()).orElseThrow();
            assertThat(failed.status()).isEqualTo(IndexTaskStatus.FAILED);
            assertThat(failed.errorType()).isEqualTo("LEASE_EXPIRED");
            Integer ftStatus = database.queryForObject(
                    "select fulltext_status from adi_knowledge_base_item where uuid = ?",
                    Integer.class, exhaustedFixture.itemUuid());
            assertThat(ftStatus).isEqualTo(FulltextStatusEnum.FAIL.getValue());
            String batchStatus = database.queryForObject(
                    "select status from adi_knowledge_base_index_batch where uuid = ?",
                    String.class, failed.batchUuid());
            assertThat(batchStatus).isEqualTo("FAILED");

            // Part B: Editing item content cancels an in-flight RUNNING task and blocks late publish
            cfg.setLeaseSeconds(30L);
            cfg.setMaxAttempts(3);
            IndexingSubmissionResult cancelSub = indexingTaskPort.submitItems(KnowledgeItemsIndexingCommand.builder()
                    .principal(principalOf(user))
                    .itemUuids(List.of(editCancelFixture.itemUuid()))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .build());
            PersistentIndexTask runningBeforeEdit = dispatcher.claimNextFulltextTask("worker-cancel").orElseThrow();
            assertThat(runningBeforeEdit.uuid()).isEqualTo(cancelSub.taskUuid());

            mvc.perform(post("/knowledge-base-item/saveOrUpdate")
                            .header(AUTHORIZATION, user.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(Map.of(
                                    "id", editCancelFixture.itemId(),
                                    "kbId", editCancelFixture.kbId(),
                                    "kbUuid", editCancelFixture.kbUuid(),
                                    "title", "cancel-edited.txt",
                                    "remark", "Edited content superseding running task"))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            PersistentIndexTask cancelled = taskRepository.findByUuid(runningBeforeEdit.uuid()).orElseThrow();
            assertThat(cancelled.status()).isEqualTo(IndexTaskStatus.CANCELLED);
            assertThat(taskRepository.renewLease(runningBeforeEdit.uuid(), "worker-cancel", 1L, 30L)).isFalse();
            dispatcher.executeClaimedFulltextTask(runningBeforeEdit);
            assertThat(taskRepository.findByUuid(runningBeforeEdit.uuid()).orElseThrow().status())
                    .isEqualTo(IndexTaskStatus.CANCELLED);
        } finally {
            cfg.setMaxAttempts(prevMaxAttempts);
            cfg.setLeaseSeconds(prevLease);
            cfg.setConsumerEnabled(prevConsumer);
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
        long kbId = json.readTree(kbBytes).at("/data/id").asLong();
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
        long itemId = database.queryForObject(
                "select id from adi_knowledge_base_item where uuid = ?", Long.class, itemUuid);
        return new KbItemFixture(kbId, kbUuid, itemId, itemUuid);
    }

    private KnowledgePrincipal principalOf(Session user) {
        String userUuid = database.queryForObject("select uuid from adi_user where id = ?", String.class, user.userId());
        return new KnowledgePrincipal(user.userId(), userUuid, false);
    }

    private record KbItemFixture(long kbId, String kbUuid, long itemId, String itemUuid) {
    }
}
