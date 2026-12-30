package com.pppp.zhimesh.knowledge;
import com.pppp.zhimesh.knowledge.api.InternalKnowledgeDetailController;
import com.pppp.zhimesh.knowledge.api.InternalKnowledgeIndexingController;
import com.pppp.zhimesh.knowledge.api.InternalKnowledgeRetrievalController;
import com.pppp.zhimesh.knowledge.api.InternalKnowledgeWriteController;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths.BooleanResult;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths.OwnerActiveResponse;
import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingProgressResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRoute;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStatus;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalStrategy;
import com.pppp.zhimesh.knowledge.config.Jobs;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseEmbedding;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskConsumer;
import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.knowledge.indexing.service.IndexingRecoveryJob;
import com.pppp.zhimesh.knowledge.document.KnowledgeBaseEmbeddingMapper;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseMapper;
import com.pppp.zhimesh.knowledge.retrieval.LocalKnowledgeRetrievalPort;
import com.pppp.zhimesh.knowledge.kb.LocalKnowledgeWritePort;
import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.mapper.UserMapper;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * S5-01 / R3 assembly, internal auth/anti-spoofing, and local-vs-HTTP parity
 * contract test running against real PostgreSQL (pgvector) + Redis containers
 * with zero dependency on {@code zhimesh-common}.
 */
@SpringBootTest(
        classes = KnowledgeServiceApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "zhimesh.knowledge.internal-token=s501-internal-secret-token",
                "zhimesh.graph-database=none",
                "zhimesh.graph-store.pool-enabled=false",
                "zhimesh.retrieval.bm25.enabled=true",
                "zhimesh.retrieval.bm25.auto-index=false",
                "zhimesh.indexing.canonical-chunk-enabled=true",
                "zhimesh.vector-store.auto-create-table=true"
        }
)
class KnowledgeServiceAssemblyAndContractIntegrationTest {

    private static final String INTERNAL_TOKEN = "s501-internal-secret-token";
    private static final String ADMIN_PASSWORD_HASH = BCrypt.hashpw(
            UUID.randomUUID().toString(), BCrypt.gensalt());
    private static final String ADMIN_SEED_SQL = """
            SET zhimesh.admin_email = 'kb-admin@example.test';
            SET zhimesh.admin_password_hash = '%s';
            \\i /tmp/zhimesh-seed.sql
            """.formatted(ADMIN_PASSWORD_HASH);

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withPassword(UUID.randomUUID().toString())
            .withCopyFileToContainer(MountableFile.forClasspathResource("vector.sql"),
                    "/docker-entrypoint-initdb.d/01-vector.sql")
            .withCopyFileToContainer(MountableFile.forHostPath("../db_migration/all_ddl.sql"),
                    "/docker-entrypoint-initdb.d/02-schema.sql")
            .withCopyFileToContainer(MountableFile.forHostPath("../db_migration/all_dml.sql"),
                    "/tmp/zhimesh-seed.sql")
            .withCopyToContainer(Transferable.of(ADMIN_SEED_SQL), "/docker-entrypoint-initdb.d/03-seed.sql")
            .withCopyFileToContainer(MountableFile.forHostPath("../db_migration/all_dml_cn.sql"),
                    "/docker-entrypoint-initdb.d/04-localized.sql")
            .withCopyFileToContainer(MountableFile.forClasspathResource("disable-models.sql"),
                    "/docker-entrypoint-initdb.d/05-disable-models.sql");

    private static final String REDIS_PASSWORD = UUID.randomUUID().toString();
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withCommand("redis-server", "--requirepass", REDIS_PASSWORD)
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void configureInfrastructure(DynamicPropertyRegistry registry) {
        Startables.deepStart(POSTGRES, REDIS).join();
        String encryptionKey = UUID.randomUUID().toString().substring(0, 16);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
        registry.add("zhimesh.encrypt.aes-key", () -> encryptionKey);
        registry.add("local.base-data-path", () -> System.getProperty("java.io.tmpdir") + "/zhimesh-knowledge-test");
    }

    @LocalServerPort
    int port;

    @Autowired
    ApplicationContext context;

    @Autowired
    TestRestTemplate rest;

    @Autowired
    ObjectMapper objectMapper;

    @Autowired
    JdbcTemplate database;

    @Autowired
    LocalKnowledgeRetrievalPort localPort;

    @Autowired
    PersistentIndexTaskDispatcher dispatcher;

    @Autowired
    KnowledgeBaseMapper knowledgeBaseMapper;

    @Autowired
    KnowledgeBaseEmbeddingMapper knowledgeBaseEmbeddingMapper;

    @Autowired
    LocalKnowledgeWritePort localWritePort;

    @Autowired
    UserMapper userMapper;

    @MockitoBean
    EmbeddingModel embeddingModel;

    @Test
    void knowledgeContextAssemblyExcludesPublicEntrypointsAndBackgroundJobs() {
        Map<String, Object> controllers = context.getBeansWithAnnotation(RestController.class);
        assertThat(controllers.values())
                .hasSize(4)
                .allMatch(bean -> bean instanceof InternalKnowledgeRetrievalController
                        || bean instanceof InternalKnowledgeIndexingController
                        || bean instanceof InternalKnowledgeWriteController
                        || bean instanceof InternalKnowledgeDetailController);

        assertThat(context.getBeansOfType(Jobs.class)).hasSize(1);
        assertThat(context.getBeansOfType(PersistentIndexTaskConsumer.class)).isEmpty();
        assertThat(context.getBeansOfType(IndexingRecoveryJob.class)).isEmpty();

        for (String coreOnlyClass : List.of(
                "com.pppp.zhimesh.common.platform.filter.TokenFilter",
                "com.pppp.zhimesh.common.platform.filter.ExtApiAuthFilter",
                "com.pppp.zhimesh.common.chat.workflow.WorkflowRuntimeRecoveryJob",
                "com.pppp.zhimesh.common.platform.openrouter.OpenRouterModelSyncJob",
                "com.pppp.zhimesh.common.platform.config.SpringdocConfig",
                "com.pppp.zhimesh.common.platform.config.WebMvcConfig",
                "com.pppp.zhimesh.common.platform.config.ResponseWrapper",
                "com.pppp.zhimesh.common.platform.config.GlobalExceptionHandler")) {
            assertThatThrownBy(() -> Class.forName(coreOnlyClass))
                    .as("Core-only class %s must not be on knowledge classpath", coreOnlyClass)
                    .isInstanceOf(ClassNotFoundException.class);
        }

        assertThat(rest.getForEntity("/actuator/health", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.getForEntity("/actuator/health/readiness", String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(rest.postForEntity("/chat/process", "{}", String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(rest.getForEntity("/knowledge-base/mine/search", String.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void internalAuthRejectsMissingWrongTokenBadVersionAndSpoofedIdentity() {
        String url = InternalKnowledgePaths.RETRIEVE_PATH;
        String body = "{\"candidateKbUuids\":[\"missing\"],\"query\":\"hi\"}";

        HttpHeaders noToken = new HttpHeaders();
        noToken.setContentType(MediaType.APPLICATION_JSON);
        assertThat(rest.postForEntity(url, new HttpEntity<>(body, noToken), String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders wrongToken = baseHeaders("wrong-token", "v1");
        assertThat(rest.postForEntity(url, new HttpEntity<>(body, wrongToken), String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders badVersion = baseHeaders(INTERNAL_TOKEN, "v99");
        assertThat(rest.postForEntity(url, new HttpEntity<>(body, badVersion), String.class).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        HttpHeaders anonAdmin = baseHeaders(INTERNAL_TOKEN, "v1");
        anonAdmin.set(InternalKnowledgeHeaders.CALLER_ADMIN, "true");
        assertThat(rest.postForEntity(url, new HttpEntity<>(body, anonAdmin), String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders exhausted = baseHeaders(INTERNAL_TOKEN, "v1");
        exhausted.set(InternalKnowledgeHeaders.CALLER_USER_ID, "10");
        exhausted.set(InternalKnowledgeHeaders.REMAINING_BUDGET_MS, "0");
        ResponseEntity<String> timeoutResp = rest.postForEntity(url, new HttpEntity<>(body, exhausted), String.class);
        assertThat(timeoutResp.getStatusCode()).isEqualTo(HttpStatus.REQUEST_TIMEOUT);
        assertThat(timeoutResp.getBody()).contains("KNOWLEDGE_TIMEOUT");

        // Spoofed body principal must be rejected 403.
        HttpHeaders spoofHeaders = baseHeaders(INTERNAL_TOKEN, "v1");
        spoofHeaders.set(InternalKnowledgeHeaders.CALLER_USER_ID, "10");
        spoofHeaders.set(InternalKnowledgeHeaders.CALLER_ADMIN, "false");
        String spoofBody = "{\"principal\":{\"userId\":999,\"admin\":true},\"candidateKbUuids\":[\"x\"],\"query\":\"q\"}";
        assertThat(rest.postForEntity(url, new HttpEntity<>(spoofBody, spoofHeaders), String.class).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void selectByItemUuidMapsPgvectorAndJsonMetadataThroughMybatis() {
        String suffix = "it" + shortUuid().substring(0, 8);
        String tableName = "adi_knowledge_base_embedding_" + suffix;
        String embeddingId = UUID.randomUUID().toString();
        String kbUuid = shortUuid();
        String itemUuid = shortUuid();
        database.execute("""
                create table %s (
                    embedding_id uuid primary key,
                    embedding vector(3),
                    text text,
                    metadata jsonb
                )
                """.formatted(tableName));
        try {
            database.update("""
                    insert into %s (embedding_id, embedding, text, metadata)
                    values (?::uuid, ?::vector, ?, ?::jsonb)
                    """.formatted(tableName),
                    embeddingId, "[0.25,0.5,0.75]", "mapped embedding text",
                    "{\"kb_uuid\":\"" + kbUuid + "\",\"kb_item_uuid\":\"" + itemUuid + "\"}");

            Page<KnowledgeBaseEmbedding> page = knowledgeBaseEmbeddingMapper.selectByItemUuid(
                    new Page<>(1, 10), itemUuid, suffix);

            assertThat(page.getTotal()).isEqualTo(1);
            KnowledgeBaseEmbedding row = page.getRecords().get(0);
            assertThat(row.getEmbeddingId()).isEqualTo(embeddingId);
            assertThat(row.getEmbedding()).isNotNull();
            assertThat(row.getEmbedding().toArray()).containsExactly(0.25f, 0.5f, 0.75f);
            assertThat(row.getText()).isEqualTo("mapped embedding text");
            assertThat(row.getMetadata()).isNotNull();
            assertThat(row.getMetadata().path("kb_uuid").asText()).isEqualTo(kbUuid);
            assertThat(row.getMetadata().path("kb_item_uuid").asText()).isEqualTo(itemUuid);
        } finally {
            database.execute("drop table if exists " + tableName);
        }
    }

    @Test
    void localAndRemoteHttpRetrievalProduceIdenticalHitsAndDenials() throws Exception {
        float[] vec = new float[384];
        vec[0] = 1.0f;
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(Embedding.from(vec)));

        String ownerUuid = shortUuid();
        Long ownerId = database.queryForObject("""
                insert into adi_user(uuid, email, password, user_status) values (?, ?, ?, 2) returning id
                """, Long.class, ownerUuid, "kb-owner-" + ownerUuid + "@example.test", ADMIN_PASSWORD_HASH);
        String outsiderUuid = shortUuid();
        Long outsiderId = database.queryForObject("""
                insert into adi_user(uuid, email, password, user_status) values (?, ?, ?, 2) returning id
                """, Long.class, outsiderUuid, "kb-outsider-" + outsiderUuid + "@example.test", ADMIN_PASSWORD_HASH);

        String kbUuid = shortUuid();
        Long kbId = database.queryForObject("""
                insert into adi_knowledge_base(uuid, title, remark, owner_id, owner_uuid, owner_name, is_enabled)
                values (?, ?, ?, ?, ?, 'owner', true) returning id
                """, Long.class, kbUuid, "S5-01 Parity KB", "test", ownerId, ownerUuid);

        String itemUuid = shortUuid();
        String marker = "S5PARITY" + shortUuid().substring(0, 8).toUpperCase();
        database.update("""
                insert into adi_knowledge_base_item(uuid, kb_id, kb_uuid, title, remark, embedding_status, graphical_status, fulltext_status)
                values (?, ?, ?, ?, ?, 1, 1, 1)
                """, itemUuid, kbId, kbUuid, "parity.txt", "Parity contract evidence token " + marker + ".");

        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        KnowledgePrincipal owner = new KnowledgePrincipal(ownerId, ownerUuid, false);
        KnowledgePrincipal outsider = new KnowledgePrincipal(outsiderId, outsiderUuid, false);

        dispatcher.enqueueManualFulltextTask(owner, kb, itemUuid, "s501-idem-" + shortUuid(), "s501-build");
        assertThat(dispatcher.claimAndExecuteNextFulltextTask("s501-builder")).isTrue();

        KnowledgeRetrievalRequest ownerReq = KnowledgeRetrievalRequest.builder()
                .principal(owner)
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
                .traceId("s501-parity-owner")
                .build();

        KnowledgeRetrievalResult localHit = localPort.retrieve(ownerReq);
        KnowledgeRetrievalResult remoteHit = postJson(
                InternalKnowledgePaths.RETRIEVE_PATH, owner, ownerReq, KnowledgeRetrievalResult.class);

        assertThat(localHit.status()).isEqualTo(KnowledgeRetrievalStatus.HIT);
        assertThat(remoteHit.status()).isEqualTo(localHit.status());
        assertThat(remoteHit.authorizedKnowledgeBases()).isEqualTo(localHit.authorizedKnowledgeBases());
        assertThat(remoteHit.fragments()).hasSize(localHit.fragments().size());
        assertThat(remoteHit.fragments().get(0).text()).isEqualTo(localHit.fragments().get(0).text());
        assertThat(remoteHit.fragments().get(0).source().kbItemUuid())
                .isEqualTo(localHit.fragments().get(0).source().kbItemUuid());
        assertThat(remoteHit.references().bm25Ref().hits())
                .extracting("chunkUuid", "kbItemUuid")
                .isEqualTo(localHit.references().bm25Ref().hits().stream()
                        .map(h -> org.assertj.core.groups.Tuple.tuple(h.chunkUuid(), h.kbItemUuid())).toList());

        Set<String> ready = postJsonType(
                KnowledgeCatalog.PATH + "bm25-ready", owner, List.of(kbUuid), new TypeReference<>() {});
        assertThat(ready).containsExactly(kbUuid);

        KnowledgeRetrievalRequest outsiderReq = KnowledgeRetrievalRequest.builder()
                .principal(outsider)
                .candidateKbUuids(Set.of(kbUuid))
                .rawQuery(marker)
                .query(marker)
                .strategy(ownerReq.strategy())
                .traceId("s501-parity-outsider")
                .build();
        assertThat(localPort.retrieve(outsiderReq).status()).isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);
        assertThat(postJson(InternalKnowledgePaths.RETRIEVE_PATH, outsider, outsiderReq, KnowledgeRetrievalResult.class).status())
                .isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);
    }

    @Test
    void remoteWriteAndIndexingSupportLifecycleIdempotentReplayAndProgressQueries() throws Exception {
        String ownerUuid = shortUuid();
        Long ownerId = database.queryForObject("""
                insert into adi_user(uuid, email, password, user_status) values (?, ?, ?, 2) returning id
                """, Long.class, ownerUuid, "s502-owner-" + ownerUuid + "@example.test", ADMIN_PASSWORD_HASH);
        User ownerUser = userMapper.selectById(ownerId);
        KnowledgePrincipal owner = new KnowledgePrincipal(ownerId, ownerUuid, false);

        try {
            ThreadContext.setCurrentUser(ownerUser);
            KbEditReq kbReq = new KbEditReq();
            kbReq.setTitle("S5-02 Remote Write KB");
            kbReq.setOwnerType("PERSONAL");
            kbReq.setIngestTokenEstimator("openai");
            kbReq.setIsStrict(false);
            KnowledgeBase createdKb = postJson(
                    InternalKnowledgePaths.SAVE_KB_PATH + "?userWorkspaceOnly=true", owner, kbReq, KnowledgeBase.class);
            assertThat(createdKb).isNotNull();
            assertThat(createdKb.getUuid()).isNotBlank();

            KbItemEditReq itemReq = new KbItemEditReq();
            itemReq.setKbId(createdKb.getId());
            itemReq.setKbUuid(createdKb.getUuid());
            itemReq.setTitle("remote-doc.txt");
            itemReq.setRemark("S5-02 remote write and idempotent indexing test.");
            KnowledgeBaseItem createdItem = postJson(
                    InternalKnowledgePaths.SAVE_ITEM_PATH + "?userWorkspaceOnly=true", owner, itemReq, KnowledgeBaseItem.class);
            assertThat(createdItem).isNotNull();
            assertThat(createdItem.getUuid()).isNotBlank();

            String opKey = "s502-op-" + shortUuid();
            KnowledgeItemsIndexingCommand submitCmd = KnowledgeItemsIndexingCommand.builder()
                    .principal(owner)
                    .itemUuids(List.of(createdItem.getUuid()))
                    .indexTypes(List.of("fulltext"))
                    .userWorkspaceOnly(true)
                    .idempotencyKey(opKey)
                    .traceId("s502-submit-1")
                    .build();
            IndexingSubmissionResult first = postJson(
                    InternalKnowledgePaths.SUBMIT_ITEMS_PATH, owner, submitCmd, IndexingSubmissionResult.class, opKey);
            assertThat(first.submitted()).isTrue();
            assertThat(first.taskUuid()).isNotBlank();
            assertThat(first.deduplicated()).isFalse();

            // Simulate retry after timeout with identical idempotency key -> exact same task!
            IndexingSubmissionResult replay = postJson(
                    InternalKnowledgePaths.SUBMIT_ITEMS_PATH, owner, submitCmd, IndexingSubmissionResult.class, opKey);
            assertThat(replay.taskUuid()).isEqualTo(first.taskUuid());
            assertThat(replay.deduplicated()).isTrue();

            IndexingProgressResult during = getJson(
                    InternalKnowledgePaths.PROGRESS_KB_PATH_PREFIX + createdKb.getUuid(), owner, IndexingProgressResult.class);
            assertThat(during.finished()).isFalse();
            OwnerActiveResponse activeDuring = getJson(
                    InternalKnowledgePaths.OWNER_ACTIVE_PATH_PREFIX + ownerId + "/active",
                    KnowledgePrincipal.anonymous(), OwnerActiveResponse.class);
            assertThat(activeDuring.active()).isTrue();

            assertThat(dispatcher.claimAndExecuteNextFulltextTask("s502-worker")).isTrue();
            IndexingProgressResult after = getJson(
                    InternalKnowledgePaths.PROGRESS_KB_PATH_PREFIX + createdKb.getUuid(), owner, IndexingProgressResult.class);
            assertThat(after.finished()).isTrue();
            OwnerActiveResponse activeAfter = getJson(
                    InternalKnowledgePaths.OWNER_ACTIVE_PATH_PREFIX + ownerId + "/active",
                    KnowledgePrincipal.anonymous(), OwnerActiveResponse.class);
            assertThat(activeAfter.active()).isFalse();

            // S5-02 batch 3 & 4: verify ext-key KB ownership check and embedding detail endpoint over internal HTTP.
            HttpHeaders authHeaders = callerHeaders(owner, null);
            ResponseEntity<String> extVerify = rest.exchange(
                    InternalKnowledgeDetailController.EXT_KEY_VERIFY_PATH + "?kbUuid=" + createdKb.getUuid(),
                    HttpMethod.GET,
                    new HttpEntity<>(authHeaders),
                    String.class);
            assertThat(extVerify.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(extVerify.getBody()).contains(createdKb.getUuid());

            ResponseEntity<String> embPage = rest.exchange(
                    InternalKnowledgeDetailController.EMBEDDING_LIST_PATH + createdItem.getUuid() + "?currentPage=1&pageSize=10",
                    HttpMethod.GET,
                    new HttpEntity<>(authHeaders),
                    String.class);
            assertThat(embPage.getStatusCode()).isEqualTo(HttpStatus.OK);

            // S5-01/S5-02: non-admin evaluate denied identically over remote HTTP.
            KnowledgeEvaluationRequest evalReq = KnowledgeEvaluationRequest.builder()
                    .principal(owner)
                    .kbUuid(createdKb.getUuid())
                    .question("test eval")
                    .traceId("s502-eval-deny")
                    .build();
            KnowledgeEvaluationResult evalResp = postJson(
                    InternalKnowledgePaths.EVALUATE_PATH, owner, evalReq, KnowledgeEvaluationResult.class);
            assertThat(evalResp.status()).isEqualTo(KnowledgeRetrievalStatus.UNAUTHORIZED);

            BooleanResult itemDel = deleteJson(
                    InternalKnowledgePaths.DELETE_ITEM_PATH_PREFIX + createdItem.getUuid() + "?userWorkspaceOnly=true",
                    owner, BooleanResult.class);
            assertThat(itemDel.ok()).isTrue();
            BooleanResult kbDel = deleteJson(
                    InternalKnowledgePaths.DELETE_KB_PATH_PREFIX + createdKb.getUuid() + "?userWorkspaceOnly=true",
                    owner, BooleanResult.class);
            assertThat(kbDel.ok()).isTrue();
        } finally {
            ThreadContext.unload();
        }
    }

    private <T> T postJson(String path, KnowledgePrincipal caller, Object body, Class<T> type) throws Exception {
        return postJson(path, caller, body, type, null);
    }

    private <T> T postJson(String path, KnowledgePrincipal caller, Object body, Class<T> type, String opId) throws Exception {
        ResponseEntity<String> resp = rest.postForEntity(
                path, new HttpEntity<>(lenientMapper().writeValueAsString(body), callerHeaders(caller, opId)), String.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return lenientMapper().readValue(resp.getBody(), type);
    }

    private <T> T postJsonType(String path, KnowledgePrincipal caller, Object body, TypeReference<T> type) throws Exception {
        ResponseEntity<String> resp = rest.postForEntity(
                path, new HttpEntity<>(lenientMapper().writeValueAsString(body), callerHeaders(caller, null)), String.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return lenientMapper().readValue(resp.getBody(), type);
    }

    private <T> T getJson(String path, KnowledgePrincipal caller, Class<T> type) throws Exception {
        ResponseEntity<String> resp = rest.exchange(
                path, HttpMethod.GET, new HttpEntity<>(callerHeaders(caller, null)), String.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return lenientMapper().readValue(resp.getBody(), type);
    }

    private <T> T deleteJson(String path, KnowledgePrincipal caller, Class<T> type) throws Exception {
        ResponseEntity<String> resp = rest.exchange(
                path, HttpMethod.DELETE, new HttpEntity<>(callerHeaders(caller, null)), String.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return lenientMapper().readValue(resp.getBody(), type);
    }

    private ObjectMapper lenientMapper() {
        return objectMapper.copy().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    private static HttpHeaders callerHeaders(KnowledgePrincipal caller, String opId) {
        HttpHeaders headers = baseHeaders(INTERNAL_TOKEN, "v1");
        headers.set(InternalKnowledgeHeaders.REMAINING_BUDGET_MS, "5000");
        if (caller != null && caller.isAuthenticated()) {
            headers.set(InternalKnowledgeHeaders.CALLER_USER_ID, String.valueOf(caller.userId()));
            if (caller.userUuid() != null) {
                headers.set(InternalKnowledgeHeaders.CALLER_USER_UUID, caller.userUuid());
            }
            headers.set(InternalKnowledgeHeaders.CALLER_ADMIN, String.valueOf(caller.admin()));
        } else {
            headers.set(InternalKnowledgeHeaders.CALLER_ADMIN, "false");
        }
        if (opId != null) {
            headers.set(InternalKnowledgeHeaders.OPERATION_ID, opId);
        }
        return headers;
    }

    private static HttpHeaders baseHeaders(String token, String version) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(InternalKnowledgeHeaders.SERVICE_TOKEN, token);
        headers.set(InternalKnowledgeHeaders.CONTRACT_VERSION_HEADER, version);
        return headers;
    }

    private static String shortUuid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 32);
    }
}
