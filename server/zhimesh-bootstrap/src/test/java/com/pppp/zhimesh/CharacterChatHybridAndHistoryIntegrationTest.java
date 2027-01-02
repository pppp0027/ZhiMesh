package com.pppp.zhimesh;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.kernel.enums.ChatMessageRoleEnum;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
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
 * S2-02 integration contract covering hybrid retrieval (Vector + BM25 deduplication),
 * empty results, deleted document citations, team permission revocation on continuation,
 * and legacy historical messages with missing reference fields.
 */
class CharacterChatHybridAndHistoryIntegrationTest extends ApplicationIntegrationTest {

    private static final String HYBRID_CODE = "HYBRID-CODE-4401";
    private static final String TEAM_SECRET = "TEAM-SECRET-8831";
    private static final String TEAM_KB_TITLE = "Team Observatory Vault";

    @LocalServerPort
    int port;

    @Autowired
    AiModelService models;

    @Test
    void hybridVectorAndBm25DeduplicateSharedFragmentAndSurviveDocumentDeletion() throws Exception {
        stubDeterministicEmbeddings();
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session user = login();

            KbFixture kb = createKnowledgeBase(user, "Hybrid Observatory KB", "Vector and BM25 records", "PERSONAL", "");
            String itemUuid = uploadAndWaitHybridIndex(user, kb.uuid(), "hybrid.txt",
                    "Observatory hybrid archive protocol " + HYBRID_CODE + " is active in Sector 7.");

            String conversation = conversationWithKbs(user, String.valueOf(kb.id()));
            streamChat(user, model, conversation, "What is " + HYBRID_CODE + " in the observatory?");

            String sentPrompt = model.requestBody();
            assertThat(sentPrompt).isNotNull();
            assertThat(sentPrompt).contains("[Retrieved knowledge]");
            // Shared chunk hit by both Vector and BM25 must fuse into a single injected fragment.
            String retrievedSection = sentPrompt.substring(sentPrompt.indexOf("[Retrieved knowledge]"));
            assertThat(countOccurrences(retrievedSection, HYBRID_CODE)).isEqualTo(1);

            String assistantMsgUuid = awaitAssistantMessage(user, conversation, 1, true, true, false);

            JsonNode vectorRefs = getJsonData(user, "/character/message/knowledge-embedding-ref/" + assistantMsgUuid);
            assertThat(vectorRefs.isArray()).isTrue();
            assertThat(vectorRefs.size()).isEqualTo(1);
            assertThat(vectorRefs.get(0).path("text").asText()).contains(HYBRID_CODE);

            JsonNode keywordRefs = getJsonData(user, "/character/message/keyword-ref/" + assistantMsgUuid);
            assertThat(keywordRefs.path("terms").isArray()).isTrue();
            assertThat(keywordRefs.path("terms").size()).isGreaterThan(0);
            assertThat(keywordRefs.path("hits").isArray()).isTrue();
            assertThat(keywordRefs.path("hits").size()).isEqualTo(1);
            assertThat(keywordRefs.path("hits").get(0).path("text").asText()).contains(HYBRID_CODE);

            // Delete the source document and verify historical reference endpoints remain safe.
            mvc.perform(post("/knowledge-base-item/del/{uuid}", itemUuid)
                            .header(AUTHORIZATION, user.token()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true));

            JsonNode vectorRefsAfterDelete = getJsonData(user, "/character/message/knowledge-embedding-ref/" + assistantMsgUuid);
            assertThat(vectorRefsAfterDelete.isArray()).isTrue();
            assertThat(vectorRefsAfterDelete).isEmpty();

            JsonNode keywordRefsAfterDelete = getJsonData(user, "/character/message/keyword-ref/" + assistantMsgUuid);
            assertThat(keywordRefsAfterDelete.path("hits").size()).isEqualTo(1);
            assertThat(keywordRefsAfterDelete.path("hits").get(0).path("text").asText()).contains(HYBRID_CODE);
        }
    }

    @Test
    void emptyAuthorizedKbProducesZeroHitsAndEmptyReferences() throws Exception {
        stubDeterministicEmbeddings();
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session user = login();

            KbFixture emptyKb = createKnowledgeBase(user, "Empty Reference KB", "No docs yet", "PERSONAL", "");
            String conversation = conversationWithKbs(user, String.valueOf(emptyKb.id()));
            streamChat(user, model, conversation, "What policies exist in the empty library?");

            String sentPrompt = model.requestBody();
            assertThat(sentPrompt).isNotNull();
            assertThat(sentPrompt).contains("[Attached knowledge bases]");
            assertThat(sentPrompt).contains("Empty Reference KB");
            assertThat(sentPrompt).contains("[Retrieved knowledge]\\nNone");

            String assistantMsgUuid = awaitAssistantMessage(user, conversation, 1, false, false, false);
            assertThat(getJsonData(user, "/character/message/knowledge-embedding-ref/" + assistantMsgUuid)).isEmpty();
            assertThat(getJsonData(user, "/character/message/keyword-ref/" + assistantMsgUuid).path("hits")).isEmpty();
            assertThat(getJsonData(user, "/character/message/graph-ref/" + assistantMsgUuid).path("vertices")).isEmpty();
        }
    }

    @Test
    void revokingTeamMembershipBlocksSubsequentContinuationRetrievalWithoutLeak() throws Exception {
        stubDeterministicEmbeddings();
        Session owner = login();
        Session member = login();

        String teamUuid = uuid();
        Long teamId = database.queryForObject("""
                insert into adi_team(uuid, name, remark, creator_id) values (?, 'Observatory Team', 'S2-02 team', ?) returning id
                """, Long.class, teamUuid, owner.userId());
        database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'OWNER')", teamId, owner.userId());
        database.update("insert into adi_team_member(team_id, user_id, role) values (?, ?, 'READER')", teamId, member.userId());

        KbFixture teamKb = createKnowledgeBase(owner, TEAM_KB_TITLE, "Team confidential docs", "TEAM", teamUuid);
        uploadAndWaitEmbedding(owner, teamKb.uuid(), "team-doc.txt",
                "Team secret archive token " + TEAM_SECRET + " is restricted to Observatory Team members.");

        String conversation = conversationWithKbs(member, String.valueOf(teamKb.id()));

        // Turn 1: Member has READER access and retrieves the team fragment + citation.
        try (StreamingModelStub turn1Model = new StreamingModelStub()) {
            registerModel(turn1Model);
            streamChat(member, turn1Model, conversation, "What is the team archive token?");
            assertThat(turn1Model.requestBody()).contains(TEAM_KB_TITLE);
            assertThat(turn1Model.requestBody()).contains(TEAM_SECRET);
            String turn1MsgUuid = awaitAssistantMessage(member, conversation, 1, true, false, false);
            JsonNode turn1Refs = getJsonData(member, "/character/message/knowledge-embedding-ref/" + turn1MsgUuid);
            assertThat(turn1Refs.size()).isEqualTo(1);
            assertThat(turn1Refs.get(0).path("text").asText()).contains(TEAM_SECRET);
        }

        // Revoke team permission before Turn 2 continuation.
        database.update("delete from adi_team_member where team_id = ? and user_id = ?", teamId, member.userId());

        List<String> capturedLogs = new CopyOnWriteArrayList<>();
        Logger rootLogger = (Logger) LoggerFactory.getLogger("com.pppp.zhimesh");
        var appender = new AppenderBase<ILoggingEvent>() {
            @Override
            protected void append(ILoggingEvent event) {
                capturedLogs.add(event.getFormattedMessage());
            }
        };
        appender.start();
        rootLogger.addAppender(appender);
        try (StreamingModelStub turn2Model = new StreamingModelStub()) {
            registerModel(turn2Model);
            streamChat(member, turn2Model, conversation, "Repeat the team archive token.");
            String turn2Prompt = turn2Model.requestBody();
            assertThat(turn2Prompt).doesNotContain(TEAM_SECRET);
            assertThat(turn2Prompt).doesNotContain(TEAM_KB_TITLE);
            assertThat(turn2Prompt).doesNotContain(teamKb.uuid());
            assertThat(turn2Prompt).doesNotContain("[Attached knowledge bases]");
        } finally {
            rootLogger.detachAppender(appender);
            appender.stop();
        }

        assertThat(capturedLogs).noneSatisfy(line ->
                assertThat(line).containsAnyOf(TEAM_SECRET, TEAM_KB_TITLE, teamKb.uuid()));

        String turn2MsgUuid = awaitLatestAssistantMessage(member, conversation, 2, false, false, false);
        assertThat(getJsonData(member, "/character/message/knowledge-embedding-ref/" + turn2MsgUuid)).isEmpty();
    }

    @Test
    void legacyMessagesWithMissingRefFieldsAreReadableAndSupportContinuation() throws Exception {
        stubDeterministicEmbeddings();
        try (StreamingModelStub model = new StreamingModelStub()) {
            registerModel(model);
            Session user = login();
            String conversationUuid = conversationWithKbs(user, "");

            Map<String, Object> convRow = database.queryForMap("""
                    select c.id, c.character_id, ch.uuid as character_uuid
                    from adi_conversation c join adi_character ch on ch.id = c.character_id
                    where c.uuid = ?
                    """, conversationUuid);
            long conversationId = ((Number) convRow.get("id")).longValue();
            long characterId = ((Number) convRow.get("character_id")).longValue();
            String characterUuid = (String) convRow.get("character_uuid");
            Long modelId = database.queryForObject(
                    "select m.id from adi_ai_model m join adi_model_platform p on m.platform_id = p.id where m.name = 'local-test' and p.name = 'stub'", Long.class);

            String legacyUserUuid = uuid();
            Long legacyUserId = database.queryForObject("""
                    insert into adi_character_message(uuid, user_id, character_id, character_uuid, conversation_id,
                        conversation_uuid, message_role, remark, ai_model_id, parent_message_id)
                    values (?, ?, ?, ?, ?, ?, ?, 'Legacy question', ?, 0) returning id
                    """, Long.class, legacyUserUuid, user.userId(), characterId, characterUuid,
                    conversationId, conversationUuid, ChatMessageRoleEnum.USER.getValue(), modelId);

            String legacyAssistantUuid = uuid();
            Long legacyAssistantId = database.queryForObject("""
                    insert into adi_character_message(uuid, user_id, character_id, character_uuid, conversation_id,
                        conversation_uuid, message_role, remark, ai_model_id, parent_message_id,
                        is_ref_embedding, is_ref_graph, is_ref_bm25)
                    values (?, ?, ?, ?, ?, ?, ?, 'Legacy answer', ?, ?, true, true, true) returning id
                    """, Long.class, legacyAssistantUuid, user.userId(), characterId, characterUuid,
                    conversationId, conversationUuid, ChatMessageRoleEnum.ASSISTANT.getValue(), modelId, legacyUserId);

            // Insert legacy reference rows with missing/malformed fields.
            database.update("""
                    insert into adi_character_message_ref_embedding(message_id, embedding_id, score, user_id)
                    values (?, '', 0.50, ?), (?, 'legacy-non-uuid', 0.40, ?)
                    """, legacyAssistantId, user.userId(), legacyAssistantId, user.userId());
            database.update("""
                    insert into adi_character_message_ref_graph(message_id, entities_from_question, graph_from_store, user_id)
                    values (?, '', 'null', ?)
                    """, legacyAssistantId, user.userId());
            database.update("""
                    insert into adi_character_message_ref_bm25(message_id, query_terms, chunk_uuid, kb_uuid,
                        kb_item_uuid, content_snapshot, score, hit_rank, user_id)
                    values (?, '', 'legacy-chunk-1', '', '', '', 0.0, 1, ?)
                    """, legacyAssistantId, user.userId());

            // All historical citation endpoints must return 200 without crashing.
            assertThat(getJsonData(user, "/character/message/knowledge-embedding-ref/" + legacyAssistantUuid)).isEmpty();
            JsonNode legacyGraph = getJsonData(user, "/character/message/graph-ref/" + legacyAssistantUuid);
            assertThat(legacyGraph.path("vertices")).isEmpty();
            assertThat(legacyGraph.path("edges")).isEmpty();
            assertThat(legacyGraph.path("entitiesFromQuestion")).isEmpty();
            JsonNode legacyBm25 = getJsonData(user, "/character/message/keyword-ref/" + legacyAssistantUuid);
            assertThat(legacyBm25.path("terms")).isEmpty();
            assertThat(legacyBm25.path("hits").size()).isEqualTo(1);

            // Continue chatting in the same conversation containing legacy messages.
            streamChat(user, model, conversationUuid, "Follow up after legacy turn");
            awaitLatestAssistantMessage(user, conversationUuid, 2, false, false, false);
        }
    }

    private void stubDeterministicEmbeddings() {
        float[] vector = new float[384];
        vector[0] = 1.0f;
        Embedding embedding = Embedding.from(vector);
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(embedding));
        when(embeddingModel.embedAll(anyList())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<TextSegment> segments = invocation.getArgument(0);
            return Response.from(segments.stream().map(ignored -> embedding).toList());
        });
    }

    private KbFixture createKnowledgeBase(Session session, String title, String remark,
                                          String ownerType, String teamUuid) throws Exception {
        byte[] response = mvc.perform(post("/knowledge-base/saveOrUpdate")
                        .header(AUTHORIZATION, session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of(
                                "title", title,
                                "remark", remark,
                                "ownerType", ownerType,
                                "teamUuid", teamUuid,
                                "ingestTokenEstimator", "openai",
                                "isStrict", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        JsonNode data = json.readTree(response).path("data");
        return new KbFixture(data.path("id").asLong(), data.path("uuid").asText());
    }

    private String uploadAndWaitHybridIndex(Session session, String kbUuid, String filename, String content)
            throws Exception {
        MockMultipartFile file = new MockMultipartFile("files", filename, "text/plain",
                content.getBytes(StandardCharsets.UTF_8));
        byte[] upload = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", kbUuid)
                        .file(file)
                        .param("indexTypes", "embedding,fulltext")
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
                        where uuid = ? and kb_uuid = ?
                          and embedding_status = ? and embedding_completed_at is not null
                          and fulltext_status = ? and fulltext_completed_at is not null
                        """, Integer.class, itemUuid, kbUuid,
                        EmbeddingStatusEnum.DONE.getValue(), EmbeddingStatusEnum.DONE.getValue())).isEqualTo(1));
        return itemUuid;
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
                        .content(json.writeValueAsBytes(Map.of("characterUuid", characterUuid, "title", "S2-02"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(response).at("/data/uuid").asText();
    }

    private void streamChat(Session session, StreamingModelStub model, String conversationUuid, String prompt)
            throws IOException {
        String trace = "s2-02-" + session.userId() + "-" + UUID.randomUUID().toString().substring(0, 8);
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

    private String awaitAssistantMessage(Session session, String conversationUuid, int expectedQuestionCount,
                                         boolean expectEmbedding, boolean expectBm25, boolean expectGraph) {
        return awaitLatestAssistantMessage(session, conversationUuid, expectedQuestionCount,
                expectEmbedding, expectBm25, expectGraph);
    }

    private String awaitLatestAssistantMessage(Session session, String conversationUuid, int expectedQuestionCount,
                                               boolean expectEmbedding, boolean expectBm25, boolean expectGraph) {
        final String[] assistantUuid = new String[1];
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(redis.opsForSet().size(session.activeKey())).isZero();
            JsonNode msgList = getJsonData(session, "/conversation/" + conversationUuid + "/messages").path("msgList");
            assertThat(msgList.size()).isEqualTo(expectedQuestionCount);
            // msgList is returned ordered oldest->newest or newest->oldest; locate the latest assistant row by DB id
            String latestUuid = database.queryForObject("""
                    select uuid from adi_character_message
                    where conversation_uuid = ? and message_role = ?
                    order by id desc limit 1
                    """, String.class, conversationUuid, ChatMessageRoleEnum.ASSISTANT.getValue());
            JsonNode latestAssistant = null;
            for (JsonNode q : msgList) {
                for (JsonNode child : q.path("children")) {
                    if (latestUuid.equals(child.path("uuid").asText())) {
                        latestAssistant = child;
                    }
                }
            }
            assertThat(latestAssistant).isNotNull();
            assertThat(latestAssistant.path("remark").asText()).isEqualTo("firstsecond");
            assertThat(latestAssistant.path("isRefEmbedding").asBoolean()).isEqualTo(expectEmbedding);
            assertThat(latestAssistant.path("isRefBm25").asBoolean()).isEqualTo(expectBm25);
            assertThat(latestAssistant.path("isRefGraph").asBoolean()).isEqualTo(expectGraph);
            assistantUuid[0] = latestUuid;
        });
        return assistantUuid[0];
    }

    private JsonNode getJsonData(Session session, String path) throws Exception {
        byte[] response = mvc.perform(get(path).header(AUTHORIZATION, session.token()))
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

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) != -1) {
            count++;
            index += needle.length();
        }
        return count;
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
