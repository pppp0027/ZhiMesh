package com.pppp.zhimesh;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingStore;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

class DirectBaseline extends ChatStreamIntegrationTest {

    @Resource(name = "kbEmbeddingStore")
    EmbeddingStore<TextSegment> store;

    private record Sample(long first, long retrieval) {}

    @Test
    void measure() throws Exception {
        try (var model = new StreamingModelStub()) {
            registerModel(model);
            model.delayMillis = 25;
            model.finish();
            Session owner = login();
            question(owner);
            embeddingDelay = 75;
            List<Session> users = List.of(login(), login());
            List<String> conversations = List.of(conversation(users.get(0)), conversation(users.get(1)));
            String library = postForUuid(owner, "/knowledge-base/saveOrUpdate",
                    Map.of("title", "Batch", "ingestTokenEstimator", "openai", "isStrict", true));
            for (int warmup = 0; warmup < 4; warmup++) {
                sample(users.get(warmup % 2), conversations.get(warmup % 2));
            }
            runGroup(users, conversations, owner, library, false);
            runGroup(users, conversations, owner, library, true);
        }
    }

    private void runGroup(List<Session> users, List<String> conversations, Session owner, String library,
                          boolean busy) throws Exception {
        var pool = Executors.newFixedThreadPool(3);
        var sampler = Executors.newSingleThreadScheduledExecutor();
        var heap = new AtomicLong();
        var connections = new AtomicLong();
        List<Sample> results = new ArrayList<>();
        long gc = collectionTime();
        try {
            sampler.scheduleWithFixedDelay(() -> {
                heap.accumulateAndGet(ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(), Math::max);
                connections.accumulateAndGet(database.queryForObject("""
                        select count(*) from pg_stat_activity where datname = current_database()
                            and backend_type = 'client backend' and pid <> pg_backend_pid()
                        """, Long.class), Math::max);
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
            if (busy) {
                assertThat(overlap).isEqualTo(12);
            }
            System.out.printf("BASELINE rounds during batch=%d%n", overlap);
            System.out.printf("BASELINE busy=%s samples=%d concurrency=2 failures=0 firstP95=%dms retrievalP95=%dms "
                            + "batch=%dms heap=%dMiB gc=%dms connections=%d%n", busy, results.size(),
                    percentile95(results, Sample::first),
                    percentile95(results, Sample::retrieval), millis,
                    heap.get() / (1024 * 1024), collectionTime() - gc, connections.get());
            assertThat(connections.get()).isPositive();
        } finally {
            sampler.shutdownNow();
            pool.shutdownNow();
        }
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
