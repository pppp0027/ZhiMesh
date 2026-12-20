package com.pppp.zhimesh;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.TestContextManager;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Separate-JVM worker peer for {@link WorkerSplitBenchmark} mirroring S0-08's
 * 75ms stub embedding latency so API vs worker split numbers compare fairly
 * against {@link DirectBaseline}.
 */
public class WorkerBenchmarkPeer extends ApplicationIntegrationTest {

    static final String READY_KEY = "s403:bench:worker:ready";
    static final String CMD_KEY = "s403:bench:worker:cmd";
    static final String STATS_KEY = "s403:bench:worker:stats";

    public static void main(String[] args) throws Exception {
        peerProperties = new Properties();
        peerProperties.load(System.in);
        var manager = new TestContextManager(WorkerBenchmarkPeer.class);
        try (var context = (ConfigurableApplicationContext) manager.getTestContext().getApplicationContext()) {
            var embeddingModel = context.getBean(dev.langchain4j.model.embedding.EmbeddingModel.class);
            float[] vector = new float[384];
            vector[0] = 1.0f;
            Embedding embedding = Embedding.from(vector);
            when(embeddingModel.embed(anyString())).thenReturn(Response.from(embedding));
            when(embeddingModel.embedAll(anyList())).thenAnswer(invocation -> {
                Thread.sleep(75L);
                List<TextSegment> segments = invocation.getArgument(0);
                return Response.from(segments.stream().map(ignored -> embedding).toList());
            });

            var redis = context.getBean(StringRedisTemplate.class);
            var peakHeap = new AtomicLong();
            long startGc = gcTime();
            var sampler = Executors.newSingleThreadScheduledExecutor();
            sampler.scheduleWithFixedDelay(() ->
                    peakHeap.accumulateAndGet(
                            ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),
                            Math::max),
                    0, 25, TimeUnit.MILLISECONDS);
            try {
                redis.opsForList().rightPush(READY_KEY, "ready");
                while (true) {
                    String cmd = redis.opsForList().leftPop(CMD_KEY, Duration.ofSeconds(120));
                    if (cmd == null || "stop".equals(cmd)) {
                        break;
                    }
                    if ("stats".equals(cmd)) {
                        redis.opsForList().rightPush(STATS_KEY,
                                (peakHeap.get() / (1024 * 1024)) + ":" + (gcTime() - startGc));
                    }
                }
            } finally {
                sampler.shutdownNow();
            }
        }
    }

    private static long gcTime() {
        return ManagementFactory.getGarbageCollectorMXBeans().stream()
                .mapToLong(collector -> Math.max(0, collector.getCollectionTime())).sum();
    }
}
