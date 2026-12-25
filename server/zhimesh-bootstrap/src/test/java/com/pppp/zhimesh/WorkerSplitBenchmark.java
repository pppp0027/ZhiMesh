package com.pppp.zhimesh;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.mock.web.MockMultipartFile;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.ToLongFunction;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S4-03 split-process benchmark matching S0-08 ({@link DirectBaseline}) corpus,
 * delays, concurrency, and sampling: API runs with empty {@code claim-types}
 * while a separate worker JVM ({@link WorkerBenchmarkPeer}) executes the 40-doc
 * {@code EMBEDDING} batch. Does not match Surefire's default {@code *Test} pattern.
 */
class WorkerSplitBenchmark extends ChatStreamIntegrationTest {

    @Resource(name = "kbEmbeddingStore")
    EmbeddingStore<TextSegment> store;

    @Autowired
    ZhiMeshProperties properties;

    @Autowired
    Environment env;

    private record Sample(long first, long retrieval) {}

    @Test
    void measure() throws Exception {
        ZhiMeshProperties.Indexing.Persistent cfg = properties.getIndexing().getPersistent();
        List<String> prevTypes = cfg.getClaimTypes();
        cfg.setClaimTypes(List.of());

        Process workerProc = startWorkerPeer();
        try (var model = new StreamingModelStub()) {
            String ready = await().atMost(Duration.ofSeconds(60)).pollInterval(Duration.ofMillis(200))
                    .until(() -> {
                        if (!workerProc.isAlive()) {
                            throw new IllegalStateException("WorkerBenchmarkPeer exited with code " + workerProc.exitValue());
                        }
                        return redis.opsForList().leftPop(WorkerBenchmarkPeer.READY_KEY);
                    }, val -> "ready".equals(val));
            assertThat(ready).isEqualTo("ready");

            registerModel(model);
            model.delayMillis = 25;
            model.finish();
            Session owner = login();
            question(owner);
            embeddingDelay = 0; // API itself only does direct vector reads; worker peer applies 75ms delay.
            List<Session> users = List.of(login(), login());
            List<String> conversations = List.of(conversation(users.get(0)), conversation(users.get(1)));
            String library = postForUuid(owner, "/knowledge-base/saveOrUpdate",
                    Map.of("title", "SplitBatch", "ingestTokenEstimator", "openai", "isStrict", true));
            for (int warmup = 0; warmup < 4; warmup++) {
                sample(users.get(warmup % 2), conversations.get(warmup % 2));
            }
            runGroup(users, conversations, owner, library, false);
            runGroup(users, conversations, owner, library, true);
        } finally {
            redis.opsForList().rightPush(WorkerBenchmarkPeer.CMD_KEY, "stop");
            if (!workerProc.waitFor(15, TimeUnit.SECONDS)) {
                workerProc.destroyForcibly();
            }
            cfg.setClaimTypes(prevTypes);
        }
    }

    private void runGroup(List<Session> users, List<String> conversations, Session owner, String library,
                          boolean busy) throws Exception {
        var pool = Executors.newFixedThreadPool(3);
        var sampler = Executors.newSingleThreadScheduledExecutor();
        var heap = new AtomicLong();
        var connections = new AtomicLong();
        var oldestPendingAgeMs = new AtomicLong();
        List<Sample> results = new ArrayList<>();
        long gc = collectionTime();
        try {
            sampler.scheduleWithFixedDelay(() -> {
                heap.accumulateAndGet(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), Math::max);
                connections.accumulateAndGet(database.queryForObject("""
                        select count(*) from pg_stat_activity where datname = current_database()
                            and backend_type = 'client backend' and pid <> pg_backend_pid()
                        """, Long.class), Math::max);
                if (busy) {
                    Long age = database.queryForObject("""
                            select coalesce(extract(epoch from (CURRENT_TIMESTAMP - min(create_time))) * 1000, 0)::bigint
                            from adi_knowledge_base_index_task
                            where kb_uuid = ? and status in ('PENDING', 'RETRY_WAIT')
                            """, Long.class, library);
                    if (age != null) {
                        oldestPendingAgeMs.accumulateAndGet(age, Math::max);
                    }
                }
            }, 0, 25, TimeUnit.MILLISECONDS);
            var batch = pool.submit(() -> busy ? indexBatch(owner, library) : 0L);
            if (busy) {
                await().pollInterval(Duration.ofMillis(10)).atMost(Duration.ofSeconds(15))
                        .until(() -> database.queryForObject("""
                                select count(*) from adi_knowledge_base_item
                                where kb_uuid = ? and embedding_status in (2, 3)
                                """, Integer.class, library) > 0);
            }
            int overlap = 0;
            for (int round = 0; round < 12; round++) {
                if (busy && !batch.isDone()) {
                    overlap++;
                }
                var first = pool.submit(() -> sample(users.get(0), conversations.get(0)));
                var second = pool.submit(() -> sample(users.get(1), conversations.get(1)));
                results.add(first.get(15, TimeUnit.SECONDS));
                results.add(second.get(15, TimeUnit.SECONDS));
            }
            long millis = batch.get(90, TimeUnit.SECONDS);
            long queueWaitP95 = 0L;
            long maxQueueWait = 0L;
            if (busy) {
                assertThat(overlap).isEqualTo(12);
                List<Long> waits = database.queryForList("""
                        select greatest(0, extract(epoch from (started_at - create_time)) * 1000)::bigint
                        from adi_knowledge_base_index_task
                        where kb_uuid = ? and started_at is not null
                        order by 1 asc
                        """, Long.class, library);
                if (!waits.isEmpty()) {
                    int idx = (int) Math.ceil(waits.size() * 0.95) - 1;
                    queueWaitP95 = waits.get(idx);
                    maxQueueWait = waits.get(waits.size() - 1);
                }
            }
            String workerStats = "n/a";
            if (busy) {
                redis.opsForList().rightPush(WorkerBenchmarkPeer.CMD_KEY, "stats");
                workerStats = redis.opsForList().leftPop(WorkerBenchmarkPeer.STATS_KEY, Duration.ofSeconds(10));
            }
            System.out.printf("SPLIT_BENCH rounds during batch=%d%n", overlap);
            System.out.printf("SPLIT_BENCH busy=%s samples=%d concurrency=2 failures=0 firstP95=%dms retrievalP95=%dms "
                            + "batch=%dms apiHeap=%dMiB apiGc=%dms connections=%d queueWaitP95=%dms maxQueueWait=%dms "
                            + "oldestPendingAge=%dms workerHeapGc=%s%n",
                    busy, results.size(),
                    percentile95(results, Sample::first),
                    percentile95(results, Sample::retrieval),
                    millis,
                    heap.get() / (1024 * 1024),
                    collectionTime() - gc,
                    connections.get(),
                    queueWaitP95,
                    maxQueueWait,
                    oldestPendingAgeMs.get(),
                    workerStats);
        } finally {
            sampler.shutdownNow();
            pool.shutdownNow();
        }
    }

    private Process startWorkerPeer() throws Exception {
        String javaBin = java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = System.getProperty("java.class.path");
        ProcessBuilder pb = new ProcessBuilder(
                javaBin, "-Xms256m", "-Xmx512m", "-XX:ActiveProcessorCount=2", "-XX:+UseG1GC",
                "-cp", classpath, WorkerBenchmarkPeer.class.getName());
        pb.redirectErrorStream(true);
        Process process = pb.start();
        Thread logDrainer = new Thread(() -> {
            try (var br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.contains("ERROR") || line.contains("Exception") || line.contains("Started ")) {
                        System.err.println("[WORKER-PEER] " + line);
                    }
                }
            } catch (Exception ignored) {
            }
        }, "worker-peer-log");
        logDrainer.setDaemon(true);
        logDrainer.start();
        Properties props = new Properties();
        props.setProperty("spring.datasource.url", env.getRequiredProperty("spring.datasource.url"));
        props.setProperty("spring.datasource.username", env.getRequiredProperty("spring.datasource.username"));
        props.setProperty("spring.datasource.password", env.getRequiredProperty("spring.datasource.password"));
        props.setProperty("spring.datasource.hikari.maximum-pool-size", "6");
        props.setProperty("spring.data.redis.host", env.getRequiredProperty("spring.data.redis.host"));
        props.setProperty("spring.data.redis.port", env.getRequiredProperty("spring.data.redis.port"));
        props.setProperty("spring.data.redis.password", env.getRequiredProperty("spring.data.redis.password"));
        props.setProperty("zhimesh.encrypt.aes-key", env.getRequiredProperty("zhimesh.encrypt.aes-key"));
        props.setProperty("zhimesh.indexing.persistent.consumer-enabled", "true");
        props.setProperty("zhimesh.indexing.persistent.claim-types", "FULLTEXT,EMBEDDING,GRAPH");
        props.setProperty("zhimesh.indexing.persistent.recovery-enabled", "true");
        props.setProperty("zhimesh.indexing.persistent.reconcile-enabled", "true");
        props.setProperty("zhimesh.indexing.persistent.poll-interval-ms", "100");
        props.setProperty("zhimesh.graph-database", "none");
        try (var out = process.getOutputStream()) {
            props.store(out, "S4-03 worker benchmark peer");
        }
        return process;
    }

    private long indexBatch(Session owner, String library) throws Exception {
        long start = System.nanoTime();
        var upload = multipart("/knowledge-base/uploadDocs/{uuid}", library);
        for (int index = 0; index < 40; index++) {
            byte[] content = ("ZM-index-" + index + "\n" + "Observatory archive ZM-67931. ".repeat(160))
                    .getBytes(StandardCharsets.UTF_8);
            var file = new MockMultipartFile("files", "doc-" + index + ".txt", "text/plain", content);
            upload.file(file);
        }
        mvc.perform(upload.param("indexTypes", "embedding").header(AUTHORIZATION, owner.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[39].indexQueued").value(true));
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(database.queryForObject("""
                        select count(*) from adi_knowledge_base_item where kb_uuid = ? and embedding_status = 3
                        """, Integer.class, library)).isEqualTo(40));
        return elapsed(start);
    }

    private Sample sample(Session user, String conversation) throws Exception {
        float[] vector = new float[384];
        vector[0] = 1;
        var request = EmbeddingSearchRequest.builder().queryEmbedding(Embedding.from(vector)).maxResults(5).build();
        long query = System.nanoTime();
        var matches = store.search(request).matches();
        long retrieval = elapsed(query);
        assertThat(matches).isNotEmpty();
        long start = System.nanoTime();
        try (var stream = openStream(user, "/chat/process", Map.of("conversationUuid", conversation,
                "prompt", "hello", "modelPlatform", "stub", "modelName", "local-test"), uuid())) {
            readUntil(stream, "event:[START]");
            readUntil(stream, "data: first");
            long first = elapsed(start);
            readUntil(stream, "event:[DONE]");
            await().pollInterval(Duration.ofMillis(10)).atMost(Duration.ofSeconds(5))
                    .until(() -> redis.opsForSet().size(user.activeKey()) == 0);
            return new Sample(first, retrieval);
        }
    }

    private long elapsed(long start) {
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }

    private long collectionTime() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(collector -> Math.max(0, collector.getCollectionTime())).sum();
    }

    private long percentile95(List<Sample> samples, ToLongFunction<Sample> extractor) {
        long[] values = samples.stream().mapToLong(extractor).sorted().toArray();
        int index = (int) Math.ceil(values.length * 0.95) - 1;
        return values[index];
    }
}
