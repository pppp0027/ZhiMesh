package com.pppp.zhimesh.worker;

import com.pppp.zhimesh.common.knowledge.config.Jobs;
import com.pppp.zhimesh.common.platform.config.ResponseWrapper;
import com.pppp.zhimesh.common.platform.config.GlobalExceptionHandler;
import com.pppp.zhimesh.common.platform.config.SpringdocConfig;
import com.pppp.zhimesh.common.platform.config.WebMvcConfig;
import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.kernel.enums.FulltextStatusEnum;
import com.pppp.zhimesh.common.platform.filter.ExtApiAuthFilter;
import com.pppp.zhimesh.common.platform.filter.TokenFilter;
import com.pppp.zhimesh.common.indexing.persistent.GraphWriteLockCoordinator;
import com.pppp.zhimesh.common.indexing.persistent.IndexTaskStatus;
import com.pppp.zhimesh.common.indexing.persistent.IndexTaskType;
import com.pppp.zhimesh.common.indexing.persistent.PersistentIndexTask;
import com.pppp.zhimesh.common.indexing.persistent.PersistentIndexTaskConsumer;
import com.pppp.zhimesh.common.indexing.persistent.PersistentIndexTaskDispatcher;
import com.pppp.zhimesh.common.indexing.persistent.PersistentIndexTaskRepository;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.common.knowledge.mapper.KnowledgeBaseItemMapper;
import com.pppp.zhimesh.common.knowledge.mapper.KnowledgeBaseMapper;
import com.pppp.zhimesh.common.platform.openrouter.OpenRouterModelSyncJob;
import com.pppp.zhimesh.common.knowledge.rag.bm25.Bm25IndexService;
import com.pppp.zhimesh.common.indexing.service.CanonicalChunkIndexService;
import com.pppp.zhimesh.common.knowledge.service.embedding.IKnowledgeEmbeddingService;
import com.pppp.zhimesh.common.chat.workflow.WorkflowRuntimeRecoveryJob;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.junit.jupiter.api.Test;
import org.mindrot.jbcrypt.BCrypt;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * S4-01 worker assembly & FULLTEXT-only consumption verification against real
 * PostgreSQL (pgvector) + Redis containers.
 */
@SpringBootTest(
        classes = IndexingWorkerApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "zhimesh.indexing.persistent.poll-interval-ms=200",
                "zhimesh.indexing.persistent.claim-types=FULLTEXT",
                "zhimesh.retrieval.bm25.enabled=true",
                "zhimesh.retrieval.bm25.auto-index=false",
                "zhimesh.indexing.canonical-chunk-enabled=true",
                "zhimesh.graph-database=none",
                "zhimesh.graph-store.pool-enabled=false",
                "management.endpoint.health.show-details=always"
        }
)
class IndexingWorkerAssemblyIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(IndexingWorkerAssemblyIntegrationTest.class);

    private static final String ADMIN_PASSWORD_HASH = BCrypt.hashpw(
            UUID.randomUUID().toString(), BCrypt.gensalt());
    private static final String ADMIN_SEED_SQL = """
            SET zhimesh.admin_email = 'worker-admin@example.test';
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
        registry.add("local.base-data-path", () -> System.getProperty("java.io.tmpdir") + "/zhimesh-worker-test");
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    TestRestTemplate rest;

    @Autowired
    JdbcTemplate database;

    @Autowired
    ZhiMeshProperties properties;

    @Autowired
    PersistentIndexTaskConsumer consumer;

    @Autowired
    PersistentIndexTaskDispatcher dispatcher;

    @Autowired
    PersistentIndexTaskRepository taskRepository;

    @Autowired
    KnowledgeBaseMapper knowledgeBaseMapper;

    @MockitoBean
    EmbeddingModel embeddingModel;

    @Test
    void workerContextExcludesApiEntrypointsAndExposesOnlyHealth() {
        assertThat(context.getBeansWithAnnotation(RestController.class)).isEmpty();
        assertThat(context.getBeansOfType(TokenFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(ExtApiAuthFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(WorkflowRuntimeRecoveryJob.class)).isEmpty();
        assertThat(context.getBeansOfType(OpenRouterModelSyncJob.class)).isEmpty();
        assertThat(context.getBeansOfType(Jobs.class)).isEmpty();
        assertThat(context.getBeansOfType(SpringdocConfig.class)).isEmpty();
        assertThat(context.getBeansOfType(WebMvcConfig.class)).isEmpty();
        assertThat(context.getBeansOfType(ResponseWrapper.class)).isEmpty();
        assertThat(context.getBeansOfType(GlobalExceptionHandler.class)).isEmpty();

        assertThat(context.getBean(PersistentIndexTaskConsumer.class)).isNotNull();
        assertThat(context.getBean(PersistentIndexTaskDispatcher.class)).isNotNull();
        assertThat(context.getBean(PersistentIndexTaskRepository.class)).isNotNull();
        assertThat(context.getBean(GraphWriteLockCoordinator.class)).isNotNull();
        assertThat(context.getBean(Bm25IndexService.class)).isNotNull();
        assertThat(context.getBean(CanonicalChunkIndexService.class)).isNotNull();
        assertThat(context.getBean(IKnowledgeEmbeddingService.class)).isNotNull();
        assertThat(context.getBean(KnowledgeBaseMapper.class)).isNotNull();
        assertThat(context.getBean(KnowledgeBaseItemMapper.class)).isNotNull();
        assertThat(context.getBean(TransactionTemplate.class)).isNotNull();
        assertThat(context.containsBean("indexingExecutor")).isTrue();
        assertThat(context.containsBean("lockRenewScheduler")).isTrue();
        assertThat(context.containsBean("taskScheduler")).isTrue();

        Set<String> scheduledBeans = new TreeSet<>();
        for (String name : context.getBeanDefinitionNames()) {
            Object bean = context.getBean(name);
            Class<?> targetClass = org.springframework.aop.support.AopUtils.getTargetClass(bean);
            ReflectionUtils.doWithMethods(targetClass, method -> {
                if (AnnotationUtils.findAnnotation(method, Scheduled.class) != null) {
                    scheduledBeans.add(targetClass.getSimpleName() + "#" + method.getName());
                }
            });
        }
        log.info("WORKER_SCHEDULED_BEANS={}", scheduledBeans);
        assertThat(scheduledBeans).contains("PersistentIndexTaskConsumer#poll");
        assertThat(scheduledBeans).doesNotContain(
                "WorkflowRuntimeRecoveryJob#maintainRuntimeStates",
                "OpenRouterModelSyncJob#runDaily",
                "OpenRouterModelSyncJob#runHealthCheck",
                "Jobs#run");

        assertThat(consumer.claimTypes()).containsExactly(IndexTaskType.FULLTEXT);
        assertThat(properties.getIndexing().getPersistent().isRecoveryEnabled()).isFalse();
        assertThat(properties.getIndexing().getPersistent().isReconcileEnabled()).isFalse();
        assertThat(properties.getIndexing().getPersistent().isLegacyRecoveryEnabled()).isFalse();
        assertThat(properties.getKnowledgeScopeGate().isSchedulerEnabled()).isFalse();
        assertThat(properties.getMcp().isIdleSweepEnabled()).isFalse();
        assertThat(properties.getOpenrouterSync().isEnabled()).isFalse();

        ResponseEntity<String> health = rest.getForEntity("/actuator/health", String.class);
        log.info("WORKER_HEALTH status={} body={}", health.getStatusCode(), health.getBody());
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).contains("\"UP\"");

        ResponseEntity<String> readiness = rest.getForEntity("/actuator/health/readiness", String.class);
        assertThat(readiness.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(readiness.getBody()).contains("\"UP\"");

        ResponseEntity<String> apiChat = rest.postForEntity("/chat/process", "{}", String.class);
        assertThat(apiChat.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> apiKb = rest.getForEntity("/knowledge-base/mine/search", String.class);
        assertThat(apiKb.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void workerClaimsAndPublishesOnlyFulltextLeavingEmbeddingPending() {
        String userUuid = shortUuid();
        Long userId = database.queryForObject("""
                insert into adi_user(uuid, email, password, user_status) values (?, ?, ?, 2) returning id
                """, Long.class, userUuid, "worker-user-" + userUuid + "@example.test", ADMIN_PASSWORD_HASH);

        String kbUuid = shortUuid();
        Long kbId = database.queryForObject("""
                insert into adi_knowledge_base(uuid, title, remark, owner_id, owner_uuid, owner_name, is_enabled)
                values (?, ?, ?, ?, ?, 'worker-user', true) returning id
                """, Long.class, kbUuid, "S4-01 Worker KB", "test", userId, userUuid);

        String itemUuid = shortUuid();
        database.update("""
                insert into adi_knowledge_base_item(uuid, kb_id, kb_uuid, title, remark, embedding_status, graphical_status, fulltext_status)
                values (?, ?, ?, ?, ?, 1, 1, 1)
                """, itemUuid, kbId, kbUuid, "worker-doc.txt",
                "ZhiMesh standalone indexing worker BM25 verification token S4WORKERTOKEN99.");

        KnowledgeBase kb = knowledgeBaseMapper.selectById(kbId);
        KnowledgePrincipal principal = new KnowledgePrincipal(userId, userUuid, false);
        String traceId = "s4-01-trace-" + shortUuid();

        PersistentIndexTaskDispatcher.PersistentBatchEnqueueResult batch = dispatcher.enqueueBatch(
                principal, kb, List.of(itemUuid), List.of("fulltext", "embedding"), false,
                "s4-01-idem-" + shortUuid(), traceId);

        assertThat(batch.createdCount()).isEqualTo(2);
        PersistentIndexTask fulltextTask = batch.tasks().stream()
                .filter(t -> t.indexType() == IndexTaskType.FULLTEXT)
                .findFirst().orElseThrow();
        PersistentIndexTask embeddingTask = batch.tasks().stream()
                .filter(t -> t.indexType() == IndexTaskType.EMBEDDING)
                .findFirst().orElseThrow();

        await().atMost(Duration.ofSeconds(15)).pollInterval(Duration.ofMillis(200)).untilAsserted(() -> {
            PersistentIndexTask reloadedFt = taskRepository.findByUuid(fulltextTask.uuid()).orElseThrow();
            assertThat(reloadedFt.status()).isEqualTo(IndexTaskStatus.SUCCEEDED);
            assertThat(reloadedFt.workerId()).isEqualTo(consumer.workerId());
            assertThat(reloadedFt.traceId()).isEqualTo(traceId);
            assertThat(reloadedFt.artifactBuildUuid()).isNotBlank();
        });

        Integer fulltextStatus = database.queryForObject(
                "select fulltext_status from adi_knowledge_base_item where uuid = ?", Integer.class, itemUuid);
        assertThat(fulltextStatus).isEqualTo(FulltextStatusEnum.DONE.getValue());

        Integer bm25Docs = database.queryForObject(
                "select count(*) from adi_knowledge_base_bm25_document where kb_item_uuid = ?", Integer.class, itemUuid);
        assertThat(bm25Docs).isGreaterThan(0);

        // EMBEDDING task must remain untouched because worker claim-types is FULLTEXT only.
        PersistentIndexTask reloadedEmb = taskRepository.findByUuid(embeddingTask.uuid()).orElseThrow();
        assertThat(reloadedEmb.status()).isEqualTo(IndexTaskStatus.PENDING);
        assertThat(reloadedEmb.workerId()).isNullOrEmpty();

        log.info("S4-01_WORKER_DRILL traceId={} taskUuid={} workerId={} buildUuid={} bm25Docs={} embeddingStatus={}",
                traceId, fulltextTask.uuid(), consumer.workerId(),
                taskRepository.findByUuid(fulltextTask.uuid()).orElseThrow().artifactBuildUuid(),
                bm25Docs, reloadedEmb.status());
    }

    private static String shortUuid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 32);
    }
}
