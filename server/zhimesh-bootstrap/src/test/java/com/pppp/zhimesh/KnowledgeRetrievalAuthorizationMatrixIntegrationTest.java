package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.platform.service.AiModelService;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_ACTIVE_SSE_COUNT;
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
 * S2-03 end-to-end authorization matrix across Personal, Team, Company (STAFF/EXECUTIVE),
 * External Knowledge API (valid key vs wrong resource-type key vs revoked team access),
 * and Admin Retrieval Evaluation (/admin/rag-evaluation/ask/{kbUuid}).
 */
class KnowledgeRetrievalAuthorizationMatrixIntegrationTest extends ApplicationIntegrationTest {

    @Autowired
    AiModelService models;

    @Autowired
    KnowledgeRetrievalPort retrievalPort;

    @Test
    void enforcesConsistentAuthorizationAcrossPersonalTeamCompanyExternalKeyAndAdminEval() throws Exception {
        stubDeterministicEmbeddings();
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Long modelId = database.queryForObject(
                    "select m.id from adi_ai_model m join adi_model_platform p on m.platform_id = p.id where m.name = 'local-test' and p.name = 'stub'", Long.class);

            Session admin = loginWithRole(true);
            Session owner = loginWithRole(false);
            Session teamMember = loginWithRole(false);
            Session outsider = loginWithRole(false);

            // 1. Create Personal KB (owned by owner)
            KbFixture personalKb = createKb(owner, "Matrix Personal KB", "PERSONAL", "", "STAFF");
            uploadAndWaitEmbedding(owner, personalKb.uuid(), "personal.txt", "PERSONAL-TOKEN-111");

            // 2. Create Team KB (owner=OWNER, teamMember=READER, outsider=non-member)
            String teamUuid = uuid();
            Long teamId = database.queryForObject("""
                    insert into adi_team(uuid, name, remark, creator_id) values (?, 'Matrix Team', 'S2-03', ?) returning id
                    """, Long.class, teamUuid, owner.userId());
            database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'OWNER')", teamId, owner.userId());
            database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'READER')", teamId, teamMember.userId());
            KbFixture teamKb = createKb(owner, "Matrix Team KB", "TEAM", teamUuid, "STAFF");
            uploadAndWaitEmbedding(owner, teamKb.uuid(), "team.txt", "TEAM-TOKEN-222");

            // 3. Create Company STAFF & EXECUTIVE KBs (via admin endpoint)
            KbFixture staffKb = createCompanyKb(admin, "Matrix Staff KB", "STAFF");
            uploadAndWaitEmbedding(admin, staffKb.uuid(), "staff.txt", "STAFF-TOKEN-333", "/admin/kb/uploadDocs/{uuid}");
            KbFixture execKb = createCompanyKb(admin, "Matrix Executive KB", "EXECUTIVE");
            uploadAndWaitEmbedding(admin, execKb.uuid(), "exec.txt", "EXEC-TOKEN-444", "/admin/kb/uploadDocs/{uuid}");

            // ===== Port authorization matrix check =====
            KnowledgePrincipal adminPrincipal = new KnowledgePrincipal(admin.userId(), userUuid(admin.userId()), true);
            KnowledgePrincipal ownerPrincipal = new KnowledgePrincipal(owner.userId(), userUuid(owner.userId()), false);
            KnowledgePrincipal memberPrincipal = new KnowledgePrincipal(teamMember.userId(), userUuid(teamMember.userId()), false);
            KnowledgePrincipal outsiderPrincipal = new KnowledgePrincipal(outsider.userId(), userUuid(outsider.userId()), false);

            // Personal KB: owner HIT, outsider UNAUTHORIZED
            assertThat(retrieveOne(ownerPrincipal, personalKb.uuid()).status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(retrieveOne(outsiderPrincipal, personalKb.uuid()).status()).isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);

            // Team KB: member HIT, outsider UNAUTHORIZED
            assertThat(retrieveOne(memberPrincipal, teamKb.uuid()).status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(retrieveOne(outsiderPrincipal, teamKb.uuid()).status()).isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);

            // Company STAFF KB: outsider HIT; Company EXECUTIVE KB: admin HIT, outsider UNAUTHORIZED
            assertThat(retrieveOne(outsiderPrincipal, staffKb.uuid()).status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(retrieveOne(adminPrincipal, execKb.uuid()).status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
            assertThat(retrieveOne(outsiderPrincipal, execKb.uuid()).status()).isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);

            // ===== External API Key matrix (/ext/v1/knowledge) =====
            String kbKey = postForData(owner.token(), "/external-api-key/knowledge/" + personalKb.uuid(), Map.of())
                    .path("rawKey").asText();
            assertThat(kbKey).startsWith("ext-");

            // Valid knowledge key succeeds in blocking mode via KnowledgeRetrievalPort
            JsonNode extHit = postForData(kbKey, "/ext/v1/knowledge",
                    Map.of("query", "What is PERSONAL-TOKEN-111?", "response_mode", "blocking", "model", "local-test"));
            assertThat(extHit.path("answer").asText()).isNotBlank();

            // Wrong resource type (workflow key calling /ext/v1/knowledge) is rejected with 401
            String workflowUuid = postForData(owner.token(), "/workflow/add",
                    Map.of("title", "WrongTypeWF", "remark", "S2-03", "isPublic", false)).path("uuid").asText();
            String workflowKey = postForData(owner.token(), "/external-api-key/workflow/" + workflowUuid, Map.of())
                    .path("rawKey").asText();
            mvc.perform(post("/ext/v1/knowledge")
                            .header(AUTHORIZATION, workflowKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(Map.of(
                                    "query", "PERSONAL-TOKEN-111", "response_mode", "blocking"))))
                    .andExpect(status().isUnauthorized());

            // ===== Admin Retrieval Evaluation (/admin/rag-evaluation/ask/{kbUuid}) =====
            Map<String, Object> evalBody = Map.of(
                    "questionId", "q-matrix-1",
                    "question", "What is EXEC-TOKEN-444?",
                    "answerModelId", modelId,
                    "retrievalMode", "vector",
                    "useReranker", false,
                    "retrievalOnly", true);

            // Non-admin user is rejected on admin evaluation endpoint by TokenFilter (401)
            mvc.perform(post("/admin/rag-evaluation/ask/{kbUuid}", execKb.uuid())
                            .header(AUTHORIZATION, outsider.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(evalBody)))
                    .andExpect(status().isUnauthorized());

            // Admin user succeeds and gets hit contexts + route diagnostics + config snapshot
            JsonNode evalResp = postForData(admin.token(), "/admin/rag-evaluation/ask/" + execKb.uuid(), evalBody);
            assertThat(evalResp.path("kbUuid").asText()).isEqualTo(execKb.uuid());
            assertThat(evalResp.path("contexts").isArray()).isTrue();
            assertThat(evalResp.path("contexts").size()).isEqualTo(1);
            assertThat(evalResp.path("contexts").get(0).asText()).contains("EXEC-TOKEN-444");
            assertThat(evalResp.path("routes").size()).isEqualTo(1);
            assertThat(evalResp.path("configSnapshot").path("kbUuid").asText()).isEqualTo(execKb.uuid());

            // Revoking team membership immediately flips Team KB to UNAUTHORIZED
            database.update("delete from adi_team_member where team_id = ? and user_id = ?", teamId, teamMember.userId());
            assertThat(retrieveOne(memberPrincipal, teamKb.uuid()).status())
                    .isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);
        }
    }

    private KnowledgeRetrievalResult retrieveOne(KnowledgePrincipal principal, String kbUuid) {
        return retrievalPort.retrieve(KnowledgeRetrievalRequest.builder()
                .principal(principal)
                .candidateKbUuids(Set.of(kbUuid))
                .rawQuery("token lookup")
                .query("token lookup")
                .strategy(KnowledgeRetrievalStrategy.builder()
                        .routes(Set.of(KnowledgeRetrievalRoute.VECTOR))
                        .scopePreflightEnabled(false)
                        .intentRoutingEnabled(false)
                        .relevanceGateEnabled(false)
                        .rerankEnabled(false)
                        .build())
                .build());
    }

    private Session loginWithRole(boolean admin) throws Exception {
        String email = (admin ? "admin-" : "user-") + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        String password = UUID.randomUUID().toString();
        Long userId = database.queryForObject("""
                insert into adi_user(uuid, email, password, user_status, is_admin) values (?, ?, ?, 2, ?) returning id
                """, Long.class, uuid(), email, BCrypt.hashpw(password, BCrypt.gensalt()), admin);
        String token = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getHeader(AUTHORIZATION);
        return new Session(userId, token, MessageFormat.format(USER_ACTIVE_SSE_COUNT, userId));
    }

    private String userUuid(long userId) {
        return database.queryForObject("select uuid from adi_user where id = ?", String.class, userId);
    }

    private KbFixture createKb(Session session, String title, String ownerType,
                               String teamUuid, String companyScope) throws Exception {
        JsonNode data = postForData(session.token(), "/knowledge-base/saveOrUpdate", Map.of(
                "title", title,
                "ownerType", ownerType,
                "teamUuid", teamUuid,
                "companyScope", companyScope,
                "ingestTokenEstimator", "openai",
                "isStrict", false));
        return new KbFixture(data.path("id").asLong(), data.path("uuid").asText());
    }

    private KbFixture createCompanyKb(Session admin, String title, String companyScope) throws Exception {
        postForData(admin.token(), "/admin/kb/edit", Map.of(
                "title", title,
                "ownerType", "COMPANY",
                "companyScope", companyScope,
                "ingestTokenEstimator", "openai",
                "isStrict", false));
        Map<String, Object> row = database.queryForMap(
                "select id, uuid from adi_knowledge_base where title = ? order by id desc limit 1", title);
        return new KbFixture(((Number) row.get("id")).longValue(), (String) row.get("uuid"));
    }

    private void uploadAndWaitEmbedding(Session session, String kbUuid, String filename, String content)
            throws Exception {
        uploadAndWaitEmbedding(session, kbUuid, filename, content, "/knowledge-base/uploadDocs/{uuid}");
    }

    private void uploadAndWaitEmbedding(Session session, String kbUuid, String filename, String content,
                                        String uploadPath)
            throws Exception {
        MockMultipartFile file = new MockMultipartFile("files", filename, "text/plain",
                content.getBytes(StandardCharsets.UTF_8));
        byte[] upload = mvc.perform(multipart(uploadPath, kbUuid)
                        .file(file)
                        .param("indexTypes", "embedding")
                        .header(AUTHORIZATION, session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        String itemUuid = json.readTree(upload).at("/data/0/itemUuid").asText();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(database.queryForObject("""
                        select count(*) from adi_knowledge_base_item
                        where uuid = ? and kb_uuid = ? and embedding_status = ? and embedding_completed_at is not null
                        """, Integer.class, itemUuid, kbUuid, EmbeddingStatusEnum.DONE.getValue())).isEqualTo(1));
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

    private void registerModel(StreamingModelStub model) {
        if (database.update("update adi_model_platform set base_url = ?, is_enable = true where name = 'stub'", model.baseUrl()) == 0) {
            long platformId = database.queryForObject("""
                    insert into adi_model_platform(name, title, base_url, api_key, is_enable)
                    values ('stub', 'Stub', ?, ?, true) returning id
                    """, Long.class, model.baseUrl(), UUID.randomUUID().toString());
            database.update("""
                    insert into adi_ai_model(platform_id, name, title, type, capabilities, is_enable, is_free)
                    values (?, 'local-test', 'local-test', 'chat', '{"context_window":8192}'::jsonb, true, true)
                    """, platformId);
        }
        models.init();
    }

    private record KbFixture(long id, String uuid) {
    }
}
