package com.pppp.zhimesh;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.config.KnowledgeServiceProperties;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.platform.service.AiModelService;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;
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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.USER_ACTIVE_SSE_COUNT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
 * S5 final close-out acceptance test:
 * <ol>
 *   <li>Runs a real standalone {@code zhimesh-knowledge-0.0.1-SNAPSHOT.jar} OS process
 *       authenticated to PostgreSQL under the least-privilege {@code zhimesh_knowledge_app}
 *       group role from {@code 051_split_service_db_roles.sql}.</li>
 *   <li>Exercises admin paths ({@code /admin/kb/edit}, {@code /admin/kb/uploadDocs},
 *       {@code /admin/kb/items/indexing-list}, {@code /admin/kb/indexing/check},
 *       {@code /admin/rag-evaluation/ask/{kbUuid}}, {@code /admin/kb/del/{uuid}}) in full remote mode.</li>
 *   <li>Exercises external API path ({@code /ext/v1/knowledge}) with valid KB key,
 *       wrong resource-type key, and rotated (old) key replay.</li>
 *   <li>Verifies team membership revocation takes effect immediately on the live remote knowledge service.</li>
 *   <li>Runs core and the packaged worker under separate restricted PostgreSQL logins.</li>
 * </ol>
 */
class KnowledgeServiceChannelsAndRolesIntegrationTest extends ApplicationIntegrationTest {

    private static final Path KNOWLEDGE_JAR = Path.of(
            "../zhimesh-knowledge/target/zhimesh-knowledge-0.0.1-SNAPSHOT.jar");
    private static final Path WORKER_JAR = Path.of(
            "../zhimesh-indexing-worker/target/zhimesh-indexing-worker-0.0.1-SNAPSHOT.jar");
    private static final String INTERNAL_TOKEN = UUID.randomUUID().toString();

    @Autowired
    KnowledgeServiceProperties knowledgeProps;

    @Autowired
    ZhiMeshProperties zhimeshProps;

    @Autowired
    KnowledgeRetrievalPort retrievalPort;

    @Autowired
    HikariDataSource pool;

    @Autowired
    AiModelService models;

    @Autowired
    Environment env;

    @Test
    @Tag("packaged-service")
    void adminExtApiTeamRevocationAndRestrictedDbRolesWorkAgainstLiveKnowledgeProcess() throws Exception {
        assertThat(KNOWLEDGE_JAR).exists();
        stubEmbeddings();

        String roleSql = Files.readString(Path.of("../db_migration/051_split_service_db_roles.sql"));
        database.execute(roleSql);

        String coreDbUser = "svc_core_it_" + uuid().substring(0, 6);
        String coreDbPass = UUID.randomUUID().toString();
        String kbDbUser = "svc_kb_it_" + uuid().substring(0, 6);
        String kbDbPass = "Kb!" + UUID.randomUUID().toString().replace("-", "");
        String workerDbUser = "svc_wk_it_" + uuid().substring(0, 6);
        String workerDbPass = "Wk!" + UUID.randomUUID().toString().replace("-", "");

        database.execute("CREATE ROLE " + coreDbUser + " LOGIN PASSWORD '" + coreDbPass + "'");
        database.execute("GRANT zhimesh_core_app TO " + coreDbUser);
        database.execute("CREATE ROLE " + kbDbUser + " LOGIN PASSWORD '" + kbDbPass + "'");
        database.execute("GRANT zhimesh_knowledge_app TO " + kbDbUser);
        database.execute("CREATE ROLE " + workerDbUser + " LOGIN PASSWORD '" + workerDbPass + "'");
        database.execute("GRANT zhimesh_worker_app TO " + workerDbUser);

        String prevMode = knowledgeProps.getMode();
        String prevIndexingMode = knowledgeProps.getIndexingMode();
        String prevWriteMode = knowledgeProps.getWriteMode();
        String prevBaseUrl = knowledgeProps.getBaseUrl();
        String prevToken = knowledgeProps.getInternalToken();
        long prevConnect = knowledgeProps.getConnectTimeoutMs();
        long prevRead = knowledgeProps.getReadTimeoutMs();
        long prevBudget = knowledgeProps.getCallBudgetMs();
        var persistent = zhimeshProps.getIndexing().getPersistent();
        boolean prevConsumer = persistent.isConsumerEnabled();
        boolean prevRecovery = persistent.isRecoveryEnabled();
        boolean prevReconcile = persistent.isReconcileEnabled();
        boolean prevLegacy = persistent.isLegacyRecoveryEnabled();
        boolean prevScheduler = zhimeshProps.getKnowledgeScopeGate().isSchedulerEnabled();

        String originalUser = pool.getUsername();
        String originalPassword = pool.getPassword();
        JdbcTemplate fixtures = new JdbcTemplate(new DriverManagerDataSource(
                pool.getJdbcUrl(), originalUser, originalPassword));
        ServiceHandle kbProc = null;
        ServiceHandle worker = null;
        try (var model = new StreamingModelStub()) {
            registerModel(model);
            Long modelId = database.queryForObject(
                    "select m.id from adi_ai_model m join adi_model_platform p on m.platform_id = p.id where m.name = 'local-test' and p.name = 'stub'", Long.class);

            // Start standalone zhimesh-knowledge using the RESTRICTED login account.
            kbProc = startProcess(KNOWLEDGE_JAR, kbDbUser, kbDbPass);
            worker = startProcess(WORKER_JAR, workerDbUser, workerDbPass);

            knowledgeProps.setBaseUrl(kbProc.baseUrl());
            knowledgeProps.setInternalToken(INTERNAL_TOKEN);
            knowledgeProps.setConnectTimeoutMs(1000);
            knowledgeProps.setReadTimeoutMs(5000);
            knowledgeProps.setCallBudgetMs(5000);
            knowledgeProps.setMode("remote");
            knowledgeProps.setIndexingMode("remote");
            knowledgeProps.setWriteMode("remote");
            persistent.setConsumerEnabled(false);
            persistent.setRecoveryEnabled(false);
            persistent.setReconcileEnabled(false);
            persistent.setLegacyRecoveryEnabled(false);
            zhimeshProps.getKnowledgeScopeGate().setSchedulerEnabled(false);

            switchLogin(coreDbUser, coreDbPass);
            assertThat(database.queryForObject("select current_user", String.class)).isEqualTo(coreDbUser);
            assertThatThrownBy(() -> database.queryForObject("select count(*) from adi_knowledge_base", Long.class))
                    .hasRootCauseMessage("ERROR: permission denied for table adi_knowledge_base");
            try (Connection conn = DriverManager.getConnection(pool.getJdbcUrl(), kbDbUser, kbDbPass);
                 Statement stmt = conn.createStatement()) {
                assertThatThrownBy(() -> stmt.executeUpdate("update adi_user set name = name where false"))
                        .isInstanceOf(SQLException.class).hasMessageContaining("permission denied");
            }
            Session admin = loginWithRole(true);
            Session owner = loginWithRole(false);
            Session member = loginWithRole(false);
            Session outsider = loginWithRole(false);

            // ===== 1. Admin KB & RAG Evaluation flow in full remote mode =====
            String execMarker = "S5EXEC" + uuid().substring(0, 8).toUpperCase();
            String execKbTitle = "S5 Remote Exec KB " + execMarker;
            postForData(admin.token(), "/admin/kb/edit", Map.of(
                    "title", execKbTitle,
                    "ownerType", "COMPANY",
                    "companyScope", "EXECUTIVE",
                    "ingestTokenEstimator", "openai",
                    "isStrict", false));
            String execKbUuid = fixtures.queryForObject(
                    "select uuid from adi_knowledge_base where title = ? order by id desc limit 1",
                    String.class, execKbTitle);

            String execItemUuid = uploadDoc(admin, "/admin/kb/uploadDocs/{uuid}", execKbUuid,
                    "exec.txt", "Restricted executive document marker " + execMarker + ".", "fulltext");
            awaitIndexed(fixtures, execKbUuid);

            // Explicit manual re-indexing submit & progress check routed through zhimesh-knowledge.
            byte[] reindexResp = mvc.perform(post("/admin/kb/items/indexing-list")
                            .param("uuids", execItemUuid)
                            .param("indexTypes", "fulltext")
                            .header(AUTHORIZATION, admin.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data").value(true))
                    .andReturn().getResponse().getContentAsByteArray();
            assertThat(json.readTree(reindexResp).path("data").asBoolean()).isTrue();
            awaitIndexed(fixtures, execKbUuid);

            mvc.perform(get("/admin/kb/indexing/check")
                            .param("kbUuid", execKbUuid)
                            .header(AUTHORIZATION, admin.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data").value(true));

            // Admin evaluation routed remotely to zhimesh-knowledge (/internal/v1/knowledge/evaluate).
            Map<String, Object> evalBody = Map.of(
                    "questionId", "q-s5-remote-1",
                    "question", execMarker,
                    "answerModelId", modelId,
                    "retrievalRoutes", List.of("bm25"),
                    "useReranker", false,
                    "retrievalOnly", true);

            // Non-admin rejected with 401.
            mvc.perform(post("/admin/rag-evaluation/ask/{kbUuid}", execKbUuid)
                            .header(AUTHORIZATION, outsider.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(evalBody)))
                    .andExpect(status().isUnauthorized());

            // Admin succeeds with remote context hit & configSnapshot.
            JsonNode evalData = postForData(admin.token(), "/admin/rag-evaluation/ask/" + execKbUuid, evalBody);
            assertThat(evalData.path("kbUuid").asText()).isEqualTo(execKbUuid);
            assertThat(evalData.path("configSnapshot").path("kbUuid").asText()).isEqualTo(execKbUuid);
            assertThat(evalData.path("contexts").toString()).contains(execMarker);

            // Admin soft-delete routed remotely to zhimesh-knowledge.
            mvc.perform(post("/admin/kb/del/{uuid}", execKbUuid)
                            .header(AUTHORIZATION, admin.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data").value(true));
            Integer execRemaining = fixtures.queryForObject(
                    "select count(*) from adi_knowledge_base where uuid = ?",
                    Integer.class, execKbUuid);
            assertThat(execRemaining).isZero();

            // ===== 2. Team KB + live remote permission revocation =====
            String teamUuid = uuid();
            Long teamId = database.queryForObject("""
                    insert into adi_team(uuid, name, remark, creator_id) values (?, 'S5 Remote Team', 'S5', ?) returning id
                    """, Long.class, teamUuid, owner.userId());
            database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'OWNER')",
                    teamId, owner.userId());
            database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'READER')",
                    teamId, member.userId());

            String teamMarker = "S5TEAM" + uuid().substring(0, 8).toUpperCase();
            String teamKbUuid = postForData(owner.token(), "/knowledge-base/saveOrUpdate", Map.of(
                    "title", "S5 Remote Team KB",
                    "ownerType", "TEAM",
                    "teamUuid", teamUuid,
                    "companyScope", "STAFF",
                    "ingestTokenEstimator", "openai",
                    "isStrict", false)).path("uuid").asText();
            String teamItem = uploadDoc(owner, "/knowledge-base/uploadDocs/{uuid}", teamKbUuid,
                    "team.txt", "Team scoped remote marker " + teamMarker + ".", "fulltext");
            awaitIndexed(fixtures, teamKbUuid);

            mvc.perform(get("/knowledge-base/team/search")
                            .param("currentPage", "1").param("pageSize", "10")
                            .header(AUTHORIZATION, member.token()))
                    .andExpect(jsonPath("$.data.records[0].uuid").value(teamKbUuid));
            mvc.perform(get("/knowledge-base-item/search").param("kbUuid", teamKbUuid)
                            .param("currentPage", "1").param("pageSize", "10")
                            .header(AUTHORIZATION, member.token()))
                    .andExpect(jsonPath("$.data.records[0].uuid").value(teamItem));
            mvc.perform(post("/knowledge-base/star/toggle").param("kbUuid", teamKbUuid)
                            .header(AUTHORIZATION, member.token()))
                    .andExpect(jsonPath("$.success").value(true));

            KnowledgePrincipal memberPrincipal = principalOf(member);
            assertThat(retrieveBm25(memberPrincipal, teamKbUuid, teamMarker).status())
                    .isEqualTo(KnowledgeRetrievalStatus.HIT);

            mvc.perform(post("/external-api-key/knowledge/{uuid}", teamKbUuid)
                            .header(AUTHORIZATION, member.token()))
                    .andExpect(jsonPath("$.success").value(false));
            String teamKey = postForData(owner.token(), "/external-api-key/knowledge/" + teamKbUuid, Map.of())
                    .path("rawKey").asText();
            mvc.perform(get("/external-api-key/knowledge/{uuid}", teamKbUuid)
                            .header(AUTHORIZATION, owner.token()))
                    .andExpect(jsonPath("$.data.canManage").value(true))
                    .andExpect(jsonPath("$.data.maskedKey").value(teamKey.substring(0, 8) + "****"
                            + teamKey.substring(teamKey.length() - 4)))
                    .andExpect(jsonPath("$.data.rawKey").doesNotExist());
            mvc.perform(get("/knowledge-base/info/{uuid}", teamKbUuid)
                            .header(AUTHORIZATION, member.token()))
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.data.apiKey").doesNotExist());

            // Revoke team membership -> live remote knowledge rejects immediately.
            database.update("delete from adi_team_member where team_id = ? and user_id = ?",
                    teamId, member.userId());
            assertThat(retrieveBm25(memberPrincipal, teamKbUuid, teamMarker).status())
                    .isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);
            mvc.perform(get("/knowledge-base-item/info/{uuid}", teamItem)
                            .header(AUTHORIZATION, member.token()))
                    .andExpect(jsonPath("$.success").value(false));

            assertThat(postForData(owner.token(), "/external-api-key/knowledge/" + teamKbUuid + "/reveal",
                    Map.of()).path("rawKey").asText()).isEqualTo(teamKey);
            assertThat(postForData(teamKey, "/ext/v1/knowledge",
                    Map.of("query", teamMarker, "response_mode", "blocking", "model", "local-test"))
                    .path("answer").asText()).isNotBlank();

            // ===== 3. External API (/ext/v1/knowledge) + wrong key + rotated key replay =====
            String extMarker = "S5EXT" + uuid().substring(0, 8).toUpperCase();
            String personalKbUuid = postForData(owner.token(), "/knowledge-base/saveOrUpdate", Map.of(
                    "title", "S5 Remote Ext KB",
                    "ownerType", "PERSONAL",
                    "ingestTokenEstimator", "openai",
                    "isStrict", false)).path("uuid").asText();
            uploadDoc(owner, "/knowledge-base/uploadDocs/{uuid}", personalKbUuid,
                    "ext.txt", "External API remote marker " + extMarker + ".", "fulltext");
            awaitIndexed(fixtures, personalKbUuid);

            String kbKeyV1 = postForData(owner.token(), "/external-api-key/knowledge/" + personalKbUuid, Map.of())
                    .path("rawKey").asText();
            assertThat(kbKeyV1).startsWith("ext-");

            int costBefore = costCount(owner.userId());
            JsonNode extHit = postForData(kbKeyV1, "/ext/v1/knowledge",
                    Map.of("query", extMarker, "response_mode", "blocking", "model", "local-test"));
            assertThat(extHit.path("answer").asText()).isNotBlank();
            assertThat(costCount(owner.userId())).isEqualTo(costBefore + 1);

            // Wrong resource-type key (workflow key against /ext/v1/knowledge) -> 401.
            String wfUuid = postForData(owner.token(), "/workflow/add",
                    Map.of("title", "S5WrongTypeWF", "remark", "S5", "isPublic", false)).path("uuid").asText();
            String wfKey = postForData(owner.token(), "/external-api-key/workflow/" + wfUuid, Map.of())
                    .path("rawKey").asText();
            mvc.perform(post("/ext/v1/knowledge")
                            .header(AUTHORIZATION, wfKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(Map.of("query", extMarker, "response_mode", "blocking"))))
                    .andExpect(status().isUnauthorized());

            // Rotate KB key -> old key replay fails with 401, new key succeeds.
            String kbKeyV2 = postForData(owner.token(), "/external-api-key/knowledge/" + personalKbUuid, Map.of())
                    .path("rawKey").asText();
            assertThat(kbKeyV2).isNotEqualTo(kbKeyV1);
            mvc.perform(post("/ext/v1/knowledge")
                            .header(AUTHORIZATION, kbKeyV1)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsBytes(Map.of("query", extMarker, "response_mode", "blocking"))))
                    .andExpect(status().isUnauthorized());
            JsonNode extHitV2 = postForData(kbKeyV2, "/ext/v1/knowledge",
                    Map.of("query", extMarker, "response_mode", "blocking", "model", "local-test"));
            assertThat(extHitV2.path("answer").asText()).isNotBlank();

            // ===== 4. Real restricted JDBC login check for zhimesh_worker_app =====
            String jdbcUrl = env.getRequiredProperty("spring.datasource.url");
            try (Connection workerConn = DriverManager.getConnection(jdbcUrl, workerDbUser, workerDbPass);
                 Statement stmt = workerConn.createStatement()) {
                stmt.executeQuery("select count(*) from adi_knowledge_base_index_task").close();
                stmt.executeQuery("select count(*) from adi_knowledge_base_bm25_document").close();
                stmt.executeQuery("select count(*) from adi_knowledge_base").close();
                stmt.executeQuery("select count(*) from adi_sys_config").close();
                stmt.executeUpdate("update adi_knowledge_base_item set fulltext_status = 1 where id = -1");
                assertThatThrownBy(() -> stmt.executeQuery("select count(*) from adi_user"))
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("permission denied");
                assertThatThrownBy(() -> stmt.executeQuery("select count(*) from adi_conversation"))
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("permission denied");
                assertThatThrownBy(() -> stmt.executeQuery("select count(*) from adi_llm_call_record"))
                        .isInstanceOf(SQLException.class)
                        .hasMessageContaining("permission denied");
            }

            System.out.printf("S5_CHANNELS_ROLES_OK kbRole=%s workerRole=%s execKb=%s teamKb=%s extKb=%s%n",
                    kbDbUser, workerDbUser, execKbUuid, teamKbUuid, personalKbUuid);
        } catch (Throwable t) {
            if (kbProc != null) {
                List<String> tail = kbProc.logs().subList(Math.max(0, kbProc.logs().size() - 200), kbProc.logs().size());
                System.err.println("=== KNOWLEDGE PROCESS LOG TAIL ===\n" + String.join("\n", tail));
            }
            throw t;
        } finally {
            switchLogin(originalUser, originalPassword);
            knowledgeProps.setMode(prevMode);
            knowledgeProps.setIndexingMode(prevIndexingMode);
            knowledgeProps.setWriteMode(prevWriteMode);
            knowledgeProps.setBaseUrl(prevBaseUrl);
            knowledgeProps.setInternalToken(prevToken);
            knowledgeProps.setConnectTimeoutMs(prevConnect);
            knowledgeProps.setReadTimeoutMs(prevRead);
            knowledgeProps.setCallBudgetMs(prevBudget);
            persistent.setConsumerEnabled(prevConsumer);
            persistent.setRecoveryEnabled(prevRecovery);
            persistent.setReconcileEnabled(prevReconcile);
            persistent.setLegacyRecoveryEnabled(prevLegacy);
            zhimeshProps.getKnowledgeScopeGate().setSchedulerEnabled(prevScheduler);
            if (worker != null) {
                stopProcess(worker);
            }
            if (kbProc != null) {
                stopProcess(kbProc);
            }
            database.execute("DROP ROLE IF EXISTS " + coreDbUser);
            database.execute("DROP ROLE IF EXISTS " + kbDbUser);
            database.execute("DROP ROLE IF EXISTS " + workerDbUser);
        }
    }

    private void switchLogin(String username, String password) {
        pool.getHikariConfigMXBean().setUsername(username);
        pool.getHikariConfigMXBean().setPassword(password);
        pool.getHikariPoolMXBean().softEvictConnections();
    }

    private void awaitIndexed(JdbcTemplate fixtures, String kbUuid) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
                assertThat(fixtures.queryForObject("""
                        select status from adi_knowledge_base_index_batch
                        where kb_uuid = ? order by id desc limit 1
                        """, String.class, kbUuid)).isEqualTo("COMPLETED"));
    }

    private int costCount(long userId) {
        Integer count = database.queryForObject(
                "select count(*) from adi_llm_call_record where user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private KnowledgeRetrievalResult retrieveBm25(KnowledgePrincipal principal, String kbUuid, String query) {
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
                .traceId("s5-channels-" + uuid().substring(0, 8))
                .build());
    }

    private String uploadDoc(Session session, String path, String kbUuid, String filename,
                             String content, String indexTypes) throws Exception {
        MockMultipartFile file = new MockMultipartFile("files", filename, "text/plain",
                content.getBytes(StandardCharsets.UTF_8));
        byte[] upload = mvc.perform(multipart(path, kbUuid)
                        .file(file)
                        .param("indexAfterUpload", "true")
                        .param("indexTypes", indexTypes)
                        .header(AUTHORIZATION, session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].parsed").value(true))
                .andExpect(jsonPath("$.data[0].indexQueued").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(upload).at("/data/0/itemUuid").asText();
    }

    private Session loginWithRole(boolean admin) throws Exception {
        String email = (admin ? "s5adm-" : "s5usr-") + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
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

    private KnowledgePrincipal principalOf(Session user) {
        String userUuid = database.queryForObject("select uuid from adi_user where id = ?", String.class, user.userId());
        return new KnowledgePrincipal(user.userId(), userUuid, false);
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

    private ServiceHandle startProcess(Path jar, String dbUser, String dbPass) throws Exception {
        int port = freePort();
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String tempBase = Files.createTempDirectory("zhimesh-s5-kb-role").toString();
        ProcessBuilder pb = new ProcessBuilder(
                javaBin, "-Xms128m", "-Xmx512m", "-XX:ActiveProcessorCount=2",
                "-jar", jar.toAbsolutePath().toString());
        Map<String, String> childEnv = pb.environment();
        childEnv.put("SERVER_PORT", String.valueOf(port));
        childEnv.put("SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE", "4");
        childEnv.put("ZHIMESH_VECTOR_STORE_AUTO_CREATE_TABLE", "false");
        if (jar.equals(KNOWLEDGE_JAR)) {
            childEnv.put("ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN", INTERNAL_TOKEN);
        } else {
            childEnv.put("ZHIMESH_INDEXING_PERSISTENT_CLAIM_TYPES", "FULLTEXT");
            childEnv.put("ZHIMESH_INDEXING_PERSISTENT_RECONCILE_ENABLED", "true");
        }
        childEnv.put("SPRING_DATASOURCE_URL", env.getRequiredProperty("spring.datasource.url"));
        childEnv.put("SPRING_DATASOURCE_USERNAME", dbUser);
        childEnv.put("SPRING_DATASOURCE_PASSWORD", dbPass);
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
        }, "s5-kb-role-log-" + proc.pid());
        reader.setDaemon(true);
        reader.start();

        String baseUrl = "http://127.0.0.1:" + port;
        HttpClient http = HttpClient.newHttpClient();
        try {
            await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(300))
                    .ignoreExceptionsInstanceOf(IOException.class)
                    .untilAsserted(() -> {
                    List<String> snapshot = List.copyOf(logs);
                    List<String> tail = snapshot.subList(
                            Math.max(0, snapshot.size() - 40), snapshot.size());
                        assertThat(proc.isAlive())
                                .as("Restricted service exited early:\n%s",
                                    String.join("\n", tail))
                                .isTrue();
                        HttpResponse<String> resp = http.send(
                                HttpRequest.newBuilder(URI.create(baseUrl + "/actuator/health/readiness")).GET().build(),
                                HttpResponse.BodyHandlers.ofString());
                        assertThat(resp.statusCode()).isEqualTo(200);
                    });
            return new ServiceHandle(proc, baseUrl, logs);
        } catch (Throwable failure) {
            proc.destroyForcibly();
            throw failure;
        }
    }

    private void stopProcess(ServiceHandle handle) throws InterruptedException {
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

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private record ServiceHandle(Process process, String baseUrl, List<String> logs) {
    }
}
