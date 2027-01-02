package com.pppp.zhimesh;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.pppp.zhimesh.kernel.constant.RedisKeyConstant;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.common.platform.service.LLMCallRecordService;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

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

class ChatStreamIntegrationTest extends ApplicationIntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    AiModelService models;

    int embeddingDelay;

    @Test
    void concurrentStreamsKeepTheirOwnTraceAndCostOwner() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger(LLMCallRecordService.class);
        Map<String, Long> owners = new ConcurrentHashMap<>();
        var appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                if (event.getMessage().startsWith("LLM cost")) {
                    owners.put(event.getMDCPropertyMap().get("traceId"), (Long) event.getArgumentArray()[1]);
                }
            }
        };
        appender.start();
        logger.addAppender(appender);
        var workers = Executors.newFixedThreadPool(2);
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session first = login();
            Session second = login();
            var one = workers.submit(() -> tracedRequest(first, conversation(first)));
            var two = workers.submit(() -> tracedRequest(second, conversation(second)));
            await().atMost(Duration.ofSeconds(8)).until(() -> model.requests.size() == 2);
            model.finish();
            assertThat(model.requests.get(one.get(10, TimeUnit.SECONDS))).contains("probe-" + first.userId());
            assertThat(model.requests.get(two.get(10, TimeUnit.SECONDS))).contains("probe-" + second.userId());
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                    assertThat(owners).containsExactlyInAnyOrderEntriesOf(
                            Map.of(one.get(), first.userId(), two.get(), second.userId())));
        } finally {
            workers.shutdownNow();
            logger.detachAppender(appender);
            appender.stop();
        }
    }

    private String tracedRequest(Session session, String conversation) throws IOException {
        String trace = uuid();
        try (var stream = openStream(session, "/chat/process", Map.of("conversationUuid", conversation,
                "prompt", "probe-" + session.userId(), "modelPlatform", "stub", "modelName", "local-test"), trace)) {
            readUntil(stream, "data: first");
            readUntil(stream, "event:[DONE]");
        }
        return trace;
    }

    @Test
    void streamsBeforeGenerationFinishesAndRecordsMessagesAndUsage() throws Exception {
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session session = login();
            String conversation = conversation(session);
            assertStreaming(session, model, "/chat/process", Map.of("conversationUuid", conversation,
                    "prompt", "hello", "modelPlatform", "stub", "modelName", "local-test"));
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(redis.opsForSet().size(session.activeKey())).isZero();
                assertThat(database.queryForList("""
                        select remark from adi_character_message where conversation_uuid = ? order by id
                        """, String.class, conversation)).containsExactly("hello", "firstsecond");
                assertThat(database.queryForObject("""
                        select count(*) from adi_llm_call_record record
                        join adi_character_message message on record.source_id = message.id
                        where message.conversation_uuid = ? and message.remark = 'firstsecond'
                        and record.source_type = 1 and record.user_id = message.user_id
                        and record.input_tokens = 12 and record.output_tokens = 2
                        and record.model_platform = 'stub' and record.model_name = 'local-test'
                        """, Integer.class, conversation)).isEqualTo(1);
            });
        }
    }

    @Test
    void knowledgeAnswerUsesUploadedEvidenceAndRecordsModelUsage() throws Exception {
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session session = login();
            String question = question(session);
            assertStreaming(session, model, "/knowledge-base/qa/process/" + question, Map.of());
            assertThat(model.requestBody()).contains("ZM-67931");
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(redis.opsForSet().size(session.activeKey())).isZero();
                assertThat(database.queryForObject("""
                        select count(*) from adi_knowledge_base_qa qa
                        join adi_knowledge_base_qa_ref_embedding ref on ref.qa_record_id = qa.id
                        where qa.uuid = ? and qa.answer = 'firstsecond' and ref.score > 0
                        """, Integer.class, question)).isEqualTo(1);
            });
            assertThat(database.queryForMap("""
                    select record.model_platform, record.model_name, record.input_tokens, record.output_tokens
                    from adi_llm_call_record record join adi_knowledge_base_qa qa on record.source_id = qa.id
                    where qa.uuid = ? and record.source_type = 2 and record.user_id = qa.user_id
                    """, question)).containsExactlyInAnyOrderEntriesOf(Map.of(
                            "model_platform", "stub",
                            "model_name", "local-test",
                            "input_tokens", 12,
                            "output_tokens", 2));
        }
    }

    String conversation(Session session) throws Exception {
        String character = uuid();
        database.update("insert into adi_character(uuid, user_id, is_agentic) values (?, ?, false)",
                character, session.userId());
        return postForUuid(session, "/conversation/add",
                Map.of("characterUuid", character, "title", "Test"));
    }

    String question(Session session) throws Exception {
        float[] vector = new float[384];
        vector[0] = 1;
        Embedding embedding = Embedding.from(vector);
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(embedding));
        when(embeddingModel.embedAll(anyList())).thenAnswer(invocation -> {
            List<?> segments = invocation.getArgument(0);
            TimeUnit.MILLISECONDS.sleep(embeddingDelay);
            return Response.from(Collections.nCopies(segments.size(), embedding));
        });

        String library = postForUuid(session, "/knowledge-base/saveOrUpdate",
                Map.of("title", "Observatory", "ingestTokenEstimator", "openai", "isStrict", true));
        MockMultipartFile file = new MockMultipartFile("files", "observatory.txt", "text/plain",
                "The observatory project archive number is ZM-67931.".getBytes(StandardCharsets.UTF_8));
        byte[] upload = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", library)
                        .file(file).param("indexTypes", "embedding").header(AUTHORIZATION, session.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].parsed").value(true))
                .andExpect(jsonPath("$.data[0].indexQueued").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        String item = json.readTree(upload).at("/data/0/itemUuid").asText();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(database.queryForObject("""
                        select count(*) from adi_knowledge_base_item
                        where uuid = ? and kb_uuid = ? and embedding_status = ? and embedding_completed_at is not null
                        """, Integer.class, item, library, EmbeddingStatusEnum.DONE.getValue())).isEqualTo(1));

        return postForUuid(session, "/knowledge-base/qa/add/" + library,
                Map.of("question", "What is the observatory project archive number?", "modelName", "local-test"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void disconnectReleasesSlotAndStopsUpstream(boolean knowledge) throws Exception {
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session session = login();
            model.probeDisconnect = true;
            String path = knowledge ? "/knowledge-base/qa/process/" + question(session) : "/chat/process";
            Map<String, ?> body = knowledge ? Map.of() : Map.of("conversationUuid", conversation(session),
                    "prompt", "abort", "modelPlatform", "stub", "modelName", "local-test");
            try (BufferedReader stream = openStream(session, path, body)) {
                readUntil(stream, "data: first");
                assertThat(redis.opsForSet().size(session.activeKey())).isEqualTo(1L);
            }
            model.finish();
            await().atMost(Duration.ofSeconds(6)).untilAsserted(() -> {
                assertThat(redis.opsForSet().size(session.activeKey())).isZero();
                assertThat(model.disconnected).isTrue();
                if (knowledge) {
                    String question = path.substring(path.lastIndexOf('/') + 1);
                    assertThat(redis.hasKey(MessageFormat.format(
                            RedisKeyConstant.KB_QA_PROCESS_LOCK, question))).isFalse();
                }
            });
        }
    }

    @Test
    void failedGenerationDoesNotBillOrStoreAnAnswer() throws Exception {
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session session = login();
            String conversation = conversation(session);
            model.fail = true;
            try (BufferedReader stream = openStream(session, "/chat/process", Map.of(
                    "conversationUuid", conversation,
                    "prompt", "fail",
                    "modelPlatform", "stub",
                    "modelName", "local-test"))) {
                readUntil(stream, "event:[START]");
                readUntil(stream, "event:[ERROR]");
            }
            await().atMost(Duration.ofSeconds(5)).untilAsserted(() ->
                    assertThat(redis.opsForSet().size(session.activeKey())).isZero());
            assertThat(database.queryForObject("select count(*) from adi_llm_call_record where user_id = ?",
                    Integer.class, session.userId())).isZero();
            assertThat(database.queryForList("select remark from adi_character_message where conversation_uuid = ?",
                    String.class, conversation)).isEmpty();
        }
    }

    void registerModel(StreamingModelStub model) {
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

    String postForUuid(Session session, String path, Map<String, ?> request) throws Exception {
        byte[] response = mvc.perform(post(path).header(AUTHORIZATION, session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        String identifier = json.readTree(response).at("/data/uuid").asText();
        assertThat(identifier).hasSize(32);
        return identifier;
    }

    private void assertStreaming(Session session, StreamingModelStub model, String path, Map<String, ?> request)
            throws IOException {
        long started = System.nanoTime();
        try (BufferedReader stream = openStream(session, path, request)) {
            readUntil(stream, "event:[START]");
            long firstEvent = System.nanoTime();
            readUntil(stream, "data: first");
            long firstText = System.nanoTime();
            assertThat(model.requests.keySet()).containsExactly("s0-" + session.userId());
            assertThat(redis.opsForSet().size(session.activeKey())).isEqualTo(1L);
            model.finish();
            readUntil(stream, "data: second");
            readUntil(stream, "event:[DONE]");
            System.out.printf("SSE %s start=%dms text=%dms done=%dms%n", path,
                    Duration.ofNanos(firstEvent - started).toMillis(),
                    Duration.ofNanos(firstText - started).toMillis(),
                    Duration.ofNanos(System.nanoTime() - started).toMillis());
        }
    }

    BufferedReader openStream(Session session, String path, Map<String, ?> request) throws IOException {
        return openStream(session, path, request, "s0-" + session.userId());
    }

    BufferedReader openStream(Session session, String path, Map<String, ?> request, String trace) throws IOException {
        String baseUrl = System.getProperty("test.api.base-url", "http://127.0.0.1:" + port);
        HttpURLConnection connection = (HttpURLConnection) URI.create(baseUrl + path).toURL().openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        connection.setRequestProperty(AUTHORIZATION, session.token());
        connection.setRequestProperty(TraceContext.HEADER, trace);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "text/event-stream");
        try (var output = connection.getOutputStream()) {
            output.write(json.writeValueAsBytes(request));
        }
        assertThat(connection.getResponseCode()).isEqualTo(200);
        assertThat(connection.getHeaderField(TraceContext.HEADER)).isEqualTo(trace);
        assertThat(connection.getContentType()).startsWith("text/event-stream");
        return new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
    }

    void readUntil(BufferedReader stream, String expected) throws IOException {
        boolean matched = false;
        String line;
        while ((line = stream.readLine()) != null) {
            if (line.isEmpty() && matched) {
                return;
            }
            if (!expected.equals("event:[ERROR]")) {
                assertThat(line).isNotEqualTo("event:[ERROR]");
            }
            if (line.equals(expected)) {
                matched = true;
            }
        }
        throw new AssertionError("Stream ended before " + expected);
    }

}
