package com.pppp.zhimesh;

import com.pppp.zhimesh.platform.config.ThreadContext;
import com.pppp.zhimesh.platform.dto.ModelPlatformDto;
import com.pppp.zhimesh.platform.dto.SysConfigEditDto;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.platform.service.SysConfigService;
import com.pppp.zhimesh.platform.util.LocalCache;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

class CacheIntegrationTest extends ApplicationIntegrationTest {

    static final String COMMANDS_KEY = "s0:cache:commands";
    static final String ANSWERS_KEY = "s0:cache:answers";
    private static final String CACHE_CHANNEL = "zhimesh:cache:invalidate";

    @Autowired
    Environment environment;

    @Autowired
    SysConfigService configs;

    @Autowired
    AiModelService models;

    @Autowired
    ModelPlatformService platforms;

    @Autowired
    TransactionTemplate transactions;

    @Test
    void concurrentReadsNeverObserveAnEmptySnapshotDuringRefresh() throws Exception {
        try (var stub = new StreamingModelStub()) {
            long platform = database.queryForObject("""
                    insert into adi_model_platform(name, title, base_url, api_key, is_enable)
                    values ('snapshot', 'Snapshot', ?, ?, true) returning id
                    """, Long.class, stub.baseUrl(), uuid());
            long model = database.queryForObject("""
                    insert into adi_ai_model(platform_id, name, title, type, capabilities, is_enable, is_free)
                    values (?, 'snapshot-test', 'snapshot-test', 'chat', '{"context_window":8192}'::jsonb, true, true) returning id
                    """, Long.class, platform);
            User admin = new User();
            admin.setIsAdmin(true);
            ThreadContext.setCurrentUser(admin);
            try {
                models.init();
                var stop = new AtomicBoolean();
                var reads = new AtomicInteger();
                var failures = new AtomicInteger();
                var reader = Executors.newSingleThreadExecutor();
                try {
                    var running = reader.submit(() -> {
                        while (!stop.get()) {
                            boolean present = LLMContext.getAllServices().stream()
                                    .anyMatch(service -> service.getAiModel().getPlatform().equals("snapshot")
                                            && service.getAiModel().getName().equals("snapshot-test"));
                            if (!present
                                    || !LocalCache.MODEL_ID_TO_OBJ.containsKey(model)
                                    || SysConfigService.getByKey("character_max_num") == null
                                    || LocalCache.TEXT_RATE_LIMIT_CONFIG == null) {
                                failures.incrementAndGet();
                            }
                            reads.incrementAndGet();
                        }
                    });
                    for (int round = 0; round < 15; round++) {
                        models.init();
                    }
                    stop.set(true);
                    running.get(5, TimeUnit.SECONDS);
                } finally {
                    stop.set(true);
                    reader.shutdownNow();
                }
                assertThat(reads.get()).isPositive();
                assertThat(failures.get()).isZero();
            } finally {
                try {
                    models.softDelete(model);
                    platforms.softDelete(platform);
                    models.init();
                } finally {
                    ThreadContext.unload();
                }
            }
        }
    }

    @Test
    void changesConvergeAcrossTwoBootProcesses() throws Exception {
        try (var original = new StreamingModelStub(); var replacement = new StreamingModelStub()) {
            long platform = database.queryForObject("""
                    insert into adi_model_platform(name, title, base_url, api_key, is_enable)
                    values ('peer', 'Peer', ?, ?, true) returning id
                    """, Long.class, original.baseUrl(), uuid());
            long model = database.queryForObject("""
                    insert into adi_ai_model(platform_id, name, title, type, capabilities, is_enable, is_free)
                    values (?, 'peer-test', 'peer-test', 'chat', '{"context_window":8192}'::jsonb, true, true) returning id
                    """, Long.class, platform);
            String item = uuid();
            database.update("""
                    insert into adi_knowledge_base_item(uuid, graphical_status, graphical_status_change_time)
                    values (?, 2, ?)
                    """, item, LocalDateTime.now());
            System.out.printf("RECOVERY item=%s A=%d status=%d time=%s%n",
                    item, ProcessHandle.current().pid(), graphStatus(item), Instant.now());
            Process peer = new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Xmx512m", "-XX:ActiveProcessorCount=2", "-cp",
                    System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                    CachePeer.class.getName())
                    .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                    .redirectError(ProcessBuilder.Redirect.INHERIT)
                    .start();
            String old = SysConfigService.getByKey("character_max_num");
            try {
                Properties properties = new Properties();
                for (String name : List.of("spring.datasource.url", "spring.datasource.username",
                        "spring.datasource.password", "spring.data.redis.host", "spring.data.redis.port",
                        "spring.data.redis.password", "zhimesh.encrypt.aes-key")) {
                    properties.setProperty(name, environment.getRequiredProperty(name));
                }
                properties.setProperty("zhimesh.cache.reconcile-ms", "6000");
                try (var input = peer.getOutputStream()) {
                    properties.store(input, null);
                }
                await().atMost(Duration.ofSeconds(60))
                        .until(() -> !peer.isAlive() || redis.opsForList().size(ANSWERS_KEY) > 0);
                assertThat(peer.isAlive()).isTrue();
                assertThat(redis.opsForList().leftPop(ANSWERS_KEY)).isEqualTo("ready");
                System.out.printf("RECOVERY item=%s B=%d status=%d time=%s%n",
                        item, peer.pid(), graphStatus(item), Instant.now());
                // S3-02: starting peer B uses lease-based recovery only and must preserve A's live DOING status (2).
                assertThat(graphStatus(item)).isEqualTo(2);
                String first = "/1/1/" + original.baseUrl();
                String second = "/1/1/" + replacement.baseUrl();
                assertThat(command("call")).isEqualTo(old + first);
                assertThat(original.calls.get()).isOne();
                transactions.executeWithoutResult(status -> {
                    edit("61");
                    assertThat(SysConfigService.getByKey("character_max_num")).isEqualTo(old);
                    assertThat(command("read")).isEqualTo(old + first);
                    status.setRollbackOnly();
                });
                assertThat(command("read")).isEqualTo(old + first);
                transactions.executeWithoutResult(status -> edit("62"));
                converge("commit", "62" + first, 3);
                User admin = new User();
                admin.setIsAdmin(true);
                ThreadContext.setCurrentUser(admin);
                var updated = ModelPlatformDto.fromEntity(platforms.getById(platform));
                updated.setBaseUrl(replacement.baseUrl());
                platforms.edit(updated);
                converge("platform", "62" + second, 3);
                assertThat(command("call")).isEqualTo("62" + second);
                assertThat(replacement.calls.get()).isOne();
                assertThat(original.calls.get()).isOne();
                for (int repeat = 0; repeat < 5; repeat++) {
                    redis.convertAndSend(CACHE_CHANNEL, "MODEL:" + model);
                    assertThat(command("read")).isEqualTo("62" + second);
                }
                models.disable(model);
                converge("disabled", "62/0/0/-", 3);
                models.enable(model);
                converge("enabled", "62" + second, 3);
                command("pause");
                edit("63");
                converge("periodic", "63" + second, 10);
                edit("64");
                assertThat(command("read")).isEqualTo("63" + second);
                command("resume");
                converge("resubscribe", "64" + second, 3);
                models.softDelete(model);
                converge("deleted", "64/0/0/-", 3);
                platforms.softDelete(platform);
            } finally {
                ThreadContext.unload();
                redis.opsForList().rightPush(COMMANDS_KEY, "stop");
                if (!peer.waitFor(6, TimeUnit.SECONDS)) {
                    peer.destroyForcibly();
                }
                edit(old);
                database.update("delete from adi_knowledge_base_item where uuid = ?", item);
            }
        }
    }

    private int graphStatus(String item) {
        return database.queryForObject("select graphical_status from adi_knowledge_base_item where uuid = ?",
                Integer.class, item);
    }

    private void edit(String value) {
        var edit = new SysConfigEditDto();
        edit.setName("character_max_num");
        edit.setValue(value);
        assertThat(configs.edit(edit)).isOne();
    }

    private String command(String command) {
        redis.opsForList().rightPush(COMMANDS_KEY, command);
        return redis.opsForList().leftPop(ANSWERS_KEY, Duration.ofSeconds(5));
    }

    private void converge(String step, String expected, int seconds) {
        long start = System.nanoTime();
        await().atMost(Duration.ofSeconds(seconds))
                .untilAsserted(() -> assertThat(command("read")).isEqualTo(expected));
        System.out.printf("CACHE %s observed=%dms%n", step, Duration.ofNanos(System.nanoTime() - start).toMillis());
    }
}
