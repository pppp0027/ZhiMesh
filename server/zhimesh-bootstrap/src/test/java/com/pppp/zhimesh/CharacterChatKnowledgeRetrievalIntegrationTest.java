package com.pppp.zhimesh;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S2-01 integration contract for character-chat knowledge retrieval:
 * fixed documents + deterministic embeddings, authorized vs unauthorized KB intersection,
 * prompt fragment order, log leak prevention, message detail citations, and zero-KB cost.
 */
class CharacterChatKnowledgeRetrievalIntegrationTest extends ApplicationIntegrationTest {

    private static final String ALPHA_MARKER = "DOC-ALPHA-1001";
    private static final String BETA_MARKER = "DOC-BETA-2002";
    private static final String SECRET_MARKER = "SECRET-UNAUTH-99887";
    private static final String AUTHORIZED_KB_TITLE = "Authorized Observatory KB";
    private static final String UNAUTHORIZED_KB_TITLE = "Restricted Secret Vault";
    private static final String UNAUTHORIZED_KB_REMARK = "TOP-SECRET-REMARK-7712";

    @LocalServerPort
    int port;

    @Autowired
    AiModelService models;

    @Test
    void authorizedCharacterChatRetrievesOrderedFragmentsAndExcludesUnauthorizedKb() throws Exception {
        stubDeterministicEmbeddings();
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session authorizedUser = login();
            Session otherUser = login();

            KbFixture authorizedKb = createKnowledgeBase(authorizedUser, AUTHORIZED_KB_TITLE, "Public observatory records");
            uploadAndWaitEmbedding(authorizedUser, authorizedKb.uuid(), "alpha.txt",
                    "Observatory primary archive code " + ALPHA_MARKER + " is stored in Vault North.");
            uploadAndWaitEmbedding(authorizedUser, authorizedKb.uuid(), "beta.txt",
                    "Observatory secondary archive code " + BETA_MARKER + " is stored in Vault South.");

            KbFixture unauthorizedKb = createKnowledgeBase(otherUser, UNAUTHORIZED_KB_TITLE, UNAUTHORIZED_KB_REMARK);
            uploadAndWaitEmbedding(otherUser, unauthorizedKb.uuid(), "secret.txt",
                    "Confidential unauthorized record " + SECRET_MARKER + " belongs to another user only.");

            String conversation = conversationWithKbs(authorizedUser,
                    authorizedKb.id() + "," + unauthorizedKb.id());

            List<String> capturedLogs = new CopyOnWriteArrayList<>();
            Logger rootLogger = (Logger) LoggerFactory.getLogger("com.pppp.zhimesh");
            var logAppender = new AppenderBase<ILoggingEvent>() {
                @Override
                protected void append(ILoggingEvent event) {
                    capturedLogs.add(event.getFormattedMessage());
                }
            };
            logAppender.start();
            rootLogger.addAppender(logAppender);
            try {
                streamChat(authorizedUser, model, conversation, "What are the observatory archive codes?");
            } finally {
                rootLogger.detachAppender(logAppender);
                logAppender.stop();
            }

            String sentRequest = model.requestBody();
            assertThat(sentRequest).isNotNull();
            assertThat(sentRequest).contains("[Attached knowledge bases]");
            assertThat(sentRequest).contains(AUTHORIZED_KB_TITLE);
            assertThat(sentRequest).contains("[Retrieved knowledge]");
            assertThat(sentRequest).contains(ALPHA_MARKER);
            assertThat(sentRequest).contains(BETA_MARKER);
            assertThat(sentRequest.indexOf(ALPHA_MARKER)).isLessThan(sentRequest.indexOf(BETA_MARKER));

            assertThat(sentRequest).doesNotContain(SECRET_MARKER);
            assertThat(sentRequest).doesNotContain(UNAUTHORIZED_KB_TITLE);
            assertThat(sentRequest).doesNotContain(UNAUTHORIZED_KB_REMARK);
            assertThat(sentRequest).doesNotContain(unauthorizedKb.uuid());

            assertThat(capturedLogs).noneSatisfy(line -> assertThat(line).containsAnyOf(
                    SECRET_MARKER, UNAUTHORIZED_KB_TITLE, UNAUTHORIZED_KB_REMARK, unauthorizedKb.uuid()));

            String assistantMsgUuid = awaitAssistantMessage(authorizedUser, conversation, true);
            JsonNode refs = getKnowledgeEmbeddingRefs(authorizedUser, assistantMsgUuid);
            assertThat(refs.isArray()).isTrue();
            assertThat(refs.size()).isEqualTo(2);

            List<String> refTexts = new ArrayList<>();
            List<String> refEmbeddingIds = new ArrayList<>();
            for (JsonNode ref : refs) {
                refTexts.add(ref.path("text").asText());
                refEmbeddingIds.add(ref.path("embeddingId").asText());
            }
            assertThat(refTexts).anyMatch(text -> text.contains(ALPHA_MARKER));
            assertThat(refTexts).anyMatch(text -> text.contains(BETA_MARKER));
            assertThat(refTexts).noneMatch(text -> text.contains(SECRET_MARKER));

            for (String embeddingId : refEmbeddingIds) {
                String ownerKbUuid = database.queryForObject(
                        "select metadata->>'kb_uuid' from adi_knowledge_base_embedding where embedding_id = ?::uuid",
                        String.class, embeddingId);
                assertThat(ownerKbUuid).isEqualTo(authorizedKb.uuid());
            }
        }
    }

    @Test
    void allUnauthorizedBoundKnowledgeBasesProduceNoLeakAndNoRefs() throws Exception {
        stubDeterministicEmbeddings();
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session caller = login();
            Session otherUser = login();

            KbFixture unauthorizedKb = createKnowledgeBase(otherUser, UNAUTHORIZED_KB_TITLE, UNAUTHORIZED_KB_REMARK);
            uploadAndWaitEmbedding(otherUser, unauthorizedKb.uuid(), "secret.txt",
                    "Confidential unauthorized record " + SECRET_MARKER + " belongs to another user only.");

            String conversation = conversationWithKbs(caller, String.valueOf(unauthorizedKb.id()));

            List<String> capturedLogs = new CopyOnWriteArrayList<>();
            Logger rootLogger = (Logger) LoggerFactory.getLogger("com.pppp.zhimesh");
            var logAppender = new AppenderBase<ILoggingEvent>() {
                @Override
                protected void append(ILoggingEvent event) {
                    capturedLogs.add(event.getFormattedMessage());
                }
            };
            logAppender.start();
            rootLogger.addAppender(logAppender);
            try {
                streamChat(caller, model, conversation, "What is the observatory archive code?");
            } finally {
                rootLogger.detachAppender(logAppender);
                logAppender.stop();
            }

            String sentRequest = model.requestBody();
            assertThat(sentRequest).isNotNull();
            assertThat(sentRequest).doesNotContain("[Attached knowledge bases]");
            assertThat(sentRequest).doesNotContain(SECRET_MARKER);
            assertThat(sentRequest).doesNotContain(UNAUTHORIZED_KB_TITLE);
            assertThat(sentRequest).doesNotContain(UNAUTHORIZED_KB_REMARK);
            assertThat(sentRequest).doesNotContain(unauthorizedKb.uuid());

            assertThat(capturedLogs).noneSatisfy(line -> assertThat(line).containsAnyOf(
                    SECRET_MARKER, UNAUTHORIZED_KB_TITLE, UNAUTHORIZED_KB_REMARK, unauthorizedKb.uuid()));

            String assistantMsgUuid = awaitAssistantMessage(caller, conversation, false);
            JsonNode refs = getKnowledgeEmbeddingRefs(caller, assistantMsgUuid);
            assertThat(refs.isArray()).isTrue();
            assertThat(refs).isEmpty();
        }
    }

    @Test
    void zeroKbCharacterPreservesZeroRetrievalOverhead() throws Exception {
        stubDeterministicEmbeddings();
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session caller = login();
            String conversation = conversationWithKbs(caller, "");
            clearInvocations(embeddingModel);

            streamChat(caller, model, conversation, "Explain distributed consensus briefly.");

            verifyNoInteractions(embeddingModel);
            String assistantMsgUuid = awaitAssistantMessage(caller, conversation, false);
            JsonNode refs = getKnowledgeEmbeddingRefs(caller, assistantMsgUuid);
            assertThat(refs.isArray()).isTrue();
            assertThat(refs).isEmpty();
        }
    }

    private void stubDeterministicEmbeddings() {
        when(embeddingModel.embed(anyString())).thenAnswer(invocation -> {
            String text = invocation.getArgument(0);
            return Response.from(vectorFor(text));
        });
        when(embeddingModel.embedAll(anyList())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<TextSegment> segments = invocation.getArgument(0);
            List<Embedding> embeddings = segments.stream()
                    .map(segment -> vectorFor(segment.text()))
                    .toList();
            return Response.from(embeddings);
        });
    }

    private static Embedding vectorFor(String text) {
        float[] vector = new float[384];
        if (text != null && text.contains(BETA_MARKER)) {
            vector[0] = 0.8f;
            vector[1] = 0.6f;
        } else {
            vector[0] = 1.0f;
        }
        return Embedding.from(vector);
    }

    private KbFixture createKnowledgeBase(Session session, String title, String remark) throws Exception {
        byte[] response = mvc.perform(post("/knowledge-base/saveOrUpdate")
                        .header(AUTHORIZATION, session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of(
                                "title", title,
                                "remark", remark,
                                "ingestTokenEstimator", "openai",
                                "isStrict", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        JsonNode data = json.readTree(response).path("data");
        return new KbFixture(data.path("id").asLong(), data.path("uuid").asText());
    }

    private void uploadAndWaitEmbedding(Session session, String kbUuid, String filename, String content)
            throws Exception {
        MockMultipartFile file = new MockMultipartFile("files", filename, "text/plain",
                content.getBytes(StandardCharsets.UTF_8));
        byte[] upload = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", kbUuid)
                        .file(file)
                        .param("indexTypes", "embedding")
                        .header(AUTHORIZATION, session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].parsed").value(true))
                .andExpect(jsonPath("$.data[0].indexQueued").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        String itemUuid = json.readTree(upload).at("/data/0/itemUuid").asText();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(database.queryForObject("""
                        select count(*) from adi_knowledge_base_item
                        where uuid = ? and kb_uuid = ? and embedding_status = ? and embedding_completed_at is not null
                        """, Integer.class, itemUuid, kbUuid, EmbeddingStatusEnum.DONE.getValue())).isEqualTo(1));
    }

    private String conversationWithKbs(Session session, String kbIds) throws Exception {
        String characterUuid = uuid();
        database.update("insert into adi_character(uuid, user_id, kb_ids, is_agentic) values (?, ?, ?, false)",
                characterUuid, session.userId(), kbIds);
        byte[] response = mvc.perform(post("/conversation/add")
                        .header(AUTHORIZATION, session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("characterUuid", characterUuid, "title", "S2-01"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(response).at("/data/uuid").asText();
    }

    private void streamChat(Session session, StreamingModelStub model, String conversationUuid, String prompt)
            throws IOException {
        String trace = "s2-01-" + session.userId() + "-" + UUID.randomUUID().toString().substring(0, 8);
        String baseUrl = System.getProperty("test.api.base-url", "http://127.0.0.1:" + port);
        HttpURLConnection connection = (HttpURLConnection) URI.create(baseUrl + "/chat/process").toURL().openConnection();
        connection.setRequestMethod("POST");
        connection.setDoOutput(true);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(15000);
        connection.setRequestProperty(AUTHORIZATION, session.token());
        connection.setRequestProperty(TraceContext.HEADER, trace);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setRequestProperty("Accept", "text/event-stream");
        try (var output = connection.getOutputStream()) {
            output.write(json.writeValueAsBytes(Map.of(
                    "conversationUuid", conversationUuid,
                    "prompt", prompt,
                    "modelPlatform", "stub",
                    "modelName", "local-test")));
        }
        assertThat(connection.getResponseCode()).isEqualTo(200);
        try (BufferedReader stream = new BufferedReader(
                new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
            readUntil(stream, "event:[START]");
            readUntil(stream, "data: first");
            model.finish();
            readUntil(stream, "data: second");
            readUntil(stream, "event:[DONE]");
        }
    }

    private String awaitAssistantMessage(Session session, String conversationUuid, boolean expectEmbeddingRef) {
        final String[] assistantUuid = new String[1];
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(redis.opsForSet().size(session.activeKey())).isZero();
            byte[] response = mvc.perform(get("/conversation/{uuid}/messages", conversationUuid)
                            .header(AUTHORIZATION, session.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andReturn().getResponse().getContentAsByteArray();
            JsonNode msgList = json.readTree(response).at("/data/msgList");
            assertThat(msgList.size()).isEqualTo(1);
            JsonNode children = msgList.get(0).path("children");
            assertThat(children.size()).isEqualTo(1);
            JsonNode assistant = children.get(0);
            assertThat(assistant.path("remark").asText()).isEqualTo("firstsecond");
            assertThat(assistant.path("isRefEmbedding").asBoolean()).isEqualTo(expectEmbeddingRef);
            assertThat(assistant.path("isRefGraph").asBoolean()).isFalse();
            assertThat(assistant.path("isRefBm25").asBoolean()).isFalse();
            assistantUuid[0] = assistant.path("uuid").asText();
        });
        return assistantUuid[0];
    }

    private JsonNode getKnowledgeEmbeddingRefs(Session session, String messageUuid) throws Exception {
        byte[] response = mvc.perform(get("/character/message/knowledge-embedding-ref/{uuid}", messageUuid)
                        .header(AUTHORIZATION, session.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(response).path("data");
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

    private void readUntil(BufferedReader stream, String expected) throws IOException {
        boolean matched = false;
        String line;
        while ((line = stream.readLine()) != null) {
            if (line.isEmpty() && matched) {
                return;
            }
            assertThat(line).isNotEqualTo("event:[ERROR]");
            if (line.equals(expected)) {
                matched = true;
            }
        }
        throw new AssertionError("Stream ended before " + expected);
    }

    private record KbFixture(long id, String uuid) {
    }
}
