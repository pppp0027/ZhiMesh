package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.kernel.constant.RedisKeyConstant;
import com.pppp.zhimesh.common.platform.helper.ZhiMeshMailSender;
import com.pppp.zhimesh.knowledge.graph.GraphStore;
import dev.langchain4j.model.embedding.EmbeddingModel;
import org.mindrot.jbcrypt.BCrypt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.text.MessageFormat;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
abstract class ApplicationIntegrationTest {

    private static final String ADMIN_PASSWORD_HASH = BCrypt.hashpw(
            UUID.randomUUID().toString(), BCrypt.gensalt());
    private static final String ADMIN_SEED_SQL = """
            SET zhimesh.admin_email = 'admin@example.test';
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
    private static final String ENCRYPTION_KEY = UUID.randomUUID().toString().substring(0, 16);
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withCommand("redis-server", "--requirepass", REDIS_PASSWORD)
            .withExposedPorts(6379);

    static Properties peerProperties;

    @DynamicPropertySource
    static void configureInfrastructure(DynamicPropertyRegistry registry) {
        if (peerProperties != null) {
            peerProperties.stringPropertyNames()
                    .forEach(name -> registry.add(name, () -> peerProperties.getProperty(name)));
            return;
        }
        Startables.deepStart(POSTGRES, REDIS).join();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
        registry.add("spring.data.redis.password", () -> REDIS_PASSWORD);
        registry.add("zhimesh.encrypt.aes-key", () -> ENCRYPTION_KEY);
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper json;

    @Autowired
    JdbcTemplate database;

    @Autowired
    StringRedisTemplate redis;

    @MockitoBean
    ZhiMeshMailSender mail;

    @MockitoBean(name = "kbGraphStore")
    GraphStore graphStore;

    @MockitoBean
    EmbeddingModel embeddingModel;

    Session login() throws Exception {
        String email = "chat-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        String password = UUID.randomUUID().toString();
        Long userId = database.queryForObject("""
                insert into adi_user(uuid, email, password, user_status) values (?, ?, ?, 2) returning id
                """, Long.class, uuid(), email, BCrypt.hashpw(password, BCrypt.gensalt()));
        String token = mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("email", email, "password", password))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getHeader(AUTHORIZATION);
        return new Session(userId, token, MessageFormat.format(RedisKeyConstant.USER_ACTIVE_SSE_COUNT, userId));
    }

    String uuid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    record Session(long userId, String token, String activeKey) {
    }
}
