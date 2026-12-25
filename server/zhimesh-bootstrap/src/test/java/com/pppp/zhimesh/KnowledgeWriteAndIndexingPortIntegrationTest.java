package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.common.knowledge.rag.profile.KnowledgeRouteProfileCoordinator;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.KB_ROUTE_PROFILE_REBUILD_SIGNAL;
import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_ACTIVE_SSE_COUNT;
import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_INDEXING;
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
 * S2-04 end-to-end integration test for consolidated knowledge writes and IndexingTaskPort:
 * 1. Mixed batch upload (valid txt, unsupported ext, empty txt, corrupted pdf): verifies per-file
 *    parsed / itemUuid / indexQueued / message, batch completion, and route profile rebuild trigger.
 * 2. Creator-keyed owner concurrency lock across team members: verifies checkIndex, INDEX_QUEUE_FAILED
 *    on batch upload, transfer rejection while locked, and recovery after lock clears.
 * 3. Single upload, item edit (stale index fencing), manual KB rebuild, item delete, transfer, and KB delete.
 */
class KnowledgeWriteAndIndexingPortIntegrationTest extends ApplicationIntegrationTest {

    @Autowired
    StringRedisTemplate redisTemplate;

    @Autowired
    KnowledgeRouteProfileCoordinator routeProfileCoordinator;

    @Test
    void mixedBatchUploadOwnerConcurrencyLockRouteProfileAndFullWriteLifecycle() throws Exception {
        stubDeterministicEmbeddings();

        Session owner = loginRegularUser();
        Session contributor = loginRegularUser();

        // Create a team (owner=OWNER, contributor=CONTRIBUTOR) and a Team KB
        String teamUuid = uuid();
        Long teamId = database.queryForObject("""
                insert into adi_team(uuid, name, remark, creator_id) values (?, 'S2-04 Team', 'write-test', ?) returning id
                """, Long.class, teamUuid, owner.userId());
        database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'OWNER')", teamId, owner.userId());
        database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'CONTRIBUTOR')", teamId, contributor.userId());

        JsonNode kbData = postForData(owner.token(), "/knowledge-base/saveOrUpdate", Map.of(
                "title", "S2-04 Mixed Upload KB",
                "ownerType", "TEAM",
                "teamUuid", teamUuid,
                "ingestTokenEstimator", "openai",
                "isStrict", false));
        long kbId = kbData.path("id").asLong();
        String kbUuid = kbData.path("uuid").asText();

        // ===== 1. Mixed batch upload: valid + unsupported + empty + corrupt PDF =====
        MockMultipartFile validFile = new MockMultipartFile("files", "ok-1.txt", "text/plain",
                "S2-04 valid knowledge content alpha".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile unsupportedFile = new MockMultipartFile("files", "ignored.csv", "text/csv",
                "col1,col2\n1,2".getBytes(StandardCharsets.UTF_8));
        MockMultipartFile emptyFile = new MockMultipartFile("files", "empty.txt", "text/plain",
                new byte[0]);
        MockMultipartFile brokenPdf = new MockMultipartFile("files", "broken.pdf", "application/pdf",
                "NOT-A-REAL-PDF-HEADER".getBytes(StandardCharsets.UTF_8));

        byte[] batchRespBytes = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", kbUuid)
                        .file(validFile)
                        .file(unsupportedFile)
                        .file(emptyFile)
                        .file(brokenPdf)
                        .param("indexAfterUpload", "true")
                        .param("indexTypes", "embedding")
                        .header(AUTHORIZATION, contributor.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        JsonNode results = json.readTree(batchRespBytes).path("data");
        assertThat(results.size()).isEqualTo(4);

        // File 0: valid txt
        JsonNode validRes = results.get(0);
        assertThat(validRes.path("fileName").asText()).isEqualTo("ok-1.txt");
        assertThat(validRes.path("parsed").asBoolean()).isTrue();
        assertThat(validRes.path("itemUuid").asText()).isNotBlank();
        assertThat(validRes.path("indexQueued").asBoolean()).isTrue();
        assertThat(validRes.path("message").asText()).isEqualTo("PARSED");
        String validItemUuid = validRes.path("itemUuid").asText();

        // File 1: unsupported extension -> parsed=false, UNSUPPORTED_OR_EMPTY
        JsonNode unsupportedRes = results.get(1);
        assertThat(unsupportedRes.path("fileName").asText()).isEqualTo("ignored.csv");
        assertThat(unsupportedRes.path("parsed").asBoolean()).isFalse();
        assertThat(unsupportedRes.path("itemUuid").isNull() || unsupportedRes.path("itemUuid").asText().isBlank()).isTrue();
        assertThat(unsupportedRes.path("indexQueued").asBoolean()).isFalse();
        assertThat(unsupportedRes.path("message").asText()).isEqualTo("UNSUPPORTED_OR_EMPTY");

        // File 2: empty txt -> parsed=false, UPLOAD_OR_PARSE_FAILED
        JsonNode emptyRes = results.get(2);
        assertThat(emptyRes.path("fileName").asText()).isEqualTo("empty.txt");
        assertThat(emptyRes.path("parsed").asBoolean()).isFalse();
        assertThat(emptyRes.path("itemUuid").isNull() || emptyRes.path("itemUuid").asText().isBlank()).isTrue();
        assertThat(emptyRes.path("indexQueued").asBoolean()).isFalse();
        assertThat(emptyRes.path("message").asText()).isEqualTo("UPLOAD_OR_PARSE_FAILED");

        // File 3: broken PDF -> parsed=false, UPLOAD_OR_PARSE_FAILED
        JsonNode brokenRes = results.get(3);
        assertThat(brokenRes.path("fileName").asText()).isEqualTo("broken.pdf");
        assertThat(brokenRes.path("parsed").asBoolean()).isFalse();
        assertThat(brokenRes.path("itemUuid").isNull() || brokenRes.path("itemUuid").asText().isBlank()).isTrue();
        assertThat(brokenRes.path("indexQueued").asBoolean()).isFalse();
        assertThat(brokenRes.path("message").asText()).isEqualTo("UPLOAD_OR_PARSE_FAILED");

        // Wait for async embedding batch completion and verify route profile generation + signal
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(database.queryForObject("""
                    select count(*) from adi_knowledge_base_item
                    where uuid = ? and kb_uuid = ? and embedding_status = ? and embedding_completed_at is not null
                    """, Integer.class, validItemUuid, kbUuid, EmbeddingStatusEnum.DONE.getValue())).isEqualTo(1);
            assertThat(checkIndexingFinished(contributor.token(), kbUuid)).isTrue();
        });

        Long generation = database.queryForObject(
                "select route_profile_generation from adi_knowledge_base where uuid = ?", Long.class, kbUuid);
        assertThat(generation).isGreaterThanOrEqualTo(1L);
        Set<String> signals = redisTemplate.opsForSet().members(KB_ROUTE_PROFILE_REBUILD_SIGNAL);
        Long activeGenBefore = database.queryForObject(
                "select route_profile_active_generation from adi_knowledge_base where uuid = ?", Long.class, kbUuid);
        assertThat((signals != null && signals.contains(kbUuid + "|" + generation))
                || (activeGenBefore != null && activeGenBefore >= generation))
                .as("Route profile completion signal should be queued or already processed")
                .isTrue();
        routeProfileCoordinator.processSignals();

        // ===== 2. Owner concurrency lock across team members =====
        String ownerLockKey = MessageFormat.format(USER_INDEXING, owner.userId());
        redisTemplate.opsForValue().set(ownerLockKey, "1", Duration.ofMinutes(2));
        try {
            // Contributor polling KB progress sees the creator's active lock
            assertThat(checkIndexingFinished(contributor.token(), kbUuid)).isFalse();

            // Contributor batch upload parses cleanly but indexing queue reports INDEX_QUEUE_FAILED
            MockMultipartFile queuedFailFile = new MockMultipartFile("files", "locked-upload.txt", "text/plain",
                    "Parsed while owner lock held".getBytes(StandardCharsets.UTF_8));
            byte[] lockedBatch = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", kbUuid)
                            .file(queuedFailFile)
                            .param("indexAfterUpload", "true")
                            .param("indexTypes", "embedding")
                            .header(AUTHORIZATION, contributor.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andReturn().getResponse().getContentAsByteArray();
            JsonNode lockedItem = json.readTree(lockedBatch).at("/data/0");
            assertThat(lockedItem.path("parsed").asBoolean()).isTrue();
            assertThat(lockedItem.path("itemUuid").asText()).isNotBlank();
            assertThat(lockedItem.path("indexQueued").asBoolean()).isFalse();
            assertThat(lockedItem.path("message").asText()).isEqualTo("INDEX_QUEUE_FAILED");

            // Transfer while owner lock active is rejected
            mvc.perform(post("/knowledge-base/transfer")
                            .header(AUTHORIZATION, owner.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(Map.of(
                                    "kbUuid", kbUuid,
                                    "ownerType", "PERSONAL"))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(false));
        } finally {
            redisTemplate.delete(ownerLockKey);
        }
        assertThat(checkIndexingFinished(contributor.token(), kbUuid)).isTrue();

        // ===== 3. Single upload, item edit (fences index), manual rebuild, delete & transfer =====
        MockMultipartFile singleFile = new MockMultipartFile("file", "single.txt", "text/plain",
                "S2-04 single upload document".getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/knowledge-base/upload/{uuid}", kbUuid)
                        .file(singleFile)
                        .param("indexAfterUpload", "true")
                        .param("indexTypes", "embedding")
                        .header(AUTHORIZATION, contributor.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        Long validItemId = database.queryForObject(
                "select id from adi_knowledge_base_item where uuid = ?", Long.class, validItemUuid);
        postForData(contributor.token(), "/knowledge-base-item/saveOrUpdate", Map.of(
                "id", validItemId,
                "kbId", kbId,
                "kbUuid", kbUuid,
                "title", "ok-1-edited.txt",
                "remark", "S2-04 edited content triggering index reset"));

        // Content edit immediately resets embedding_status to NONE (1)
        Integer statusAfterEdit = database.queryForObject(
                "select embedding_status from adi_knowledge_base_item where uuid = ?", Integer.class, validItemUuid);
        assertThat(statusAfterEdit).isEqualTo(EmbeddingStatusEnum.NONE.getValue());

        // Manual full-KB rebuild re-indexes the edited item via IndexingTaskPort
        mvc.perform(post("/knowledge-base/indexing/{uuid}", kbUuid)
                        .param("indexTypes", "embedding")
                        .header(AUTHORIZATION, contributor.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(database.queryForObject("""
                    select embedding_status from adi_knowledge_base_item where uuid = ?
                    """, Integer.class, validItemUuid)).isEqualTo(EmbeddingStatusEnum.DONE.getValue());
            assertThat(checkIndexingFinished(contributor.token(), kbUuid)).isTrue();
        });

        // Item delete via KnowledgeWritePort
        mvc.perform(post("/knowledge-base-item/del/{uuid}", validItemUuid)
                        .header(AUTHORIZATION, contributor.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").value(true));
        assertThat(database.queryForObject(
                "select count(*) from adi_knowledge_base_item where uuid = ?", Integer.class, validItemUuid))
                .isZero();

        // Transfer TEAM -> PERSONAL via KnowledgeWritePort (owner)
        JsonNode transferred = postForData(owner.token(), "/knowledge-base/transfer", Map.of(
                "kbUuid", kbUuid,
                "ownerType", "PERSONAL"));
        assertThat(transferred.path("ownerType").asText()).isEqualTo("PERSONAL");

        // Delete KB via KnowledgeWritePort
        mvc.perform(post("/knowledge-base/del/{uuid}", kbUuid)
                        .header(AUTHORIZATION, owner.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data").value(true));
        assertThat(database.queryForObject(
                "select count(*) from adi_knowledge_base where uuid = ?", Integer.class, kbUuid))
                .isZero();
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

    private Session loginRegularUser() throws Exception {
        String email = "s204-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        String password = UUID.randomUUID().toString();
        Long userId = database.queryForObject("""
                insert into adi_user(uuid, email, password, user_status, is_admin) values (?, ?, ?, 2, false) returning id
                """, Long.class, uuid(), email, BCrypt.hashpw(password, BCrypt.gensalt()));
        String token = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getHeader(AUTHORIZATION);
        return new Session(userId, token, MessageFormat.format(USER_ACTIVE_SSE_COUNT, userId));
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
}
