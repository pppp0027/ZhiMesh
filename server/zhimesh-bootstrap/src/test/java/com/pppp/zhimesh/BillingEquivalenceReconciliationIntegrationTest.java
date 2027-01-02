package com.pppp.zhimesh;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.kernel.enums.EmbeddingStatusEnum;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.ModelHealthService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.model.output.Response;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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

/**
 * R4 计费等价对账集成验证（对齐 S1-C 六笔对账口径）：使用隔离本地 fake ArgusGate
 * provider 依次回放简单问答、知识库问答、工作流两节点、主备切换、配额拒绝与恢复五类场景，
 * 校验网关账本与 {@code adi_llm_call_record} 逐笔按 {@code callId} 连接、输入/输出 token
 * 与模拟金额（微单位）差额恒为 0，且 429 拒绝零重试、零记账、不污染模型健康度。
 */
class BillingEquivalenceReconciliationIntegrationTest extends ApplicationIntegrationTest {

    private static final String PLATFORM = "argusgate";
    private static final String MODEL = "r4-reconcile-chat";

    @LocalServerPort
    int port;

    @Autowired
    AiModelService aiModelService;

    @Autowired
    ModelHealthService modelHealthService;

    @Test
    void reconcilesSixTransactionsWithZeroDiffAcrossAllRequiredScenarios() throws Exception {
        try (ReconcilingGatewayStub gateway = new ReconcilingGatewayStub()) {
            registerGatewayModel(gateway.baseUrl());
            Session session = login();
            String conversation = createConversation(session);
            String kbQaUuid = createIndexedKnowledgeQa(session);
            String workflowKey = createTwoNodeWorkflow(session);

            // 1. 简单问答（source_type=1, 12/3 -> 4 microunits）
            StreamResult simple = stream(session, "/chat/process", Map.of(
                    "conversationUuid", conversation,
                    "prompt", "hello",
                    "modelPlatform", PLATFORM,
                    "modelName", MODEL));
            assertThat(simple.events()).first().isEqualTo("[START]");
            assertThat(simple.events()).last().isEqualTo("[DONE]");
            assertThat(simple.text()).isEqualTo("firstsecondhello");
            awaitRecords(session.userId(), 1);
            awaitActiveSlotZero(session);

            // 2. 知识库问答（source_type=2, 12/3 -> 4 microunits）
            StreamResult kb = stream(session, "/knowledge-base/qa/process/" + kbQaUuid, Map.of());
            assertThat(kb.events()).first().isEqualTo("[START]");
            assertThat(kb.events()).last().isEqualTo("[DONE]");
            assertThat(kb.text()).contains("ORBIT729");
            awaitRecords(session.userId(), 2);
            awaitActiveSlotZero(session);

            // 3. 工作流两节点（source_type=4, node1 12/3=4, node2 23/5=7 -> 11 microunits）
            JsonNode wfResult = postJson("/ext/v1/workflow/run", workflowKey,
                    Map.of("inputs", List.of(), "response_mode", "blocking"));
            assertThat(wfResult.path("status").asText()).isEqualTo("completed");
            assertThat(wfResult.path("outputs").toString()).contains("completed-r4");
            awaitRecords(session.userId(), 4);

            // 4. 主备切换（网关内部 primary 503 -> backup 200；ZhiMesh 仅落 1 笔，12/3 -> 4 microunits）
            StreamResult failover = stream(session, "/chat/process", Map.of(
                    "conversationUuid", conversation,
                    "prompt", "thanks",
                    "modelPlatform", PLATFORM,
                    "modelName", MODEL));
            assertThat(failover.events()).first().isEqualTo("[START]");
            assertThat(failover.events()).last().isEqualTo("[DONE]");
            awaitRecords(session.userId(), 5);
            awaitActiveSlotZero(session);
            assertThat(gateway.failoverCount.get()).isEqualTo(1);

            // 5a. 配额拒绝（HTTP 429 LLM_QUOTA_EXCEEDED -> 0 重试、0 记账、模型仍健康、SSE 槽位释放）
            int callsBeforeQuota = gateway.totalHttpRequests.get();
            gateway.quotaExceeded.set(true);
            StreamResult rejected = stream(session, "/chat/process", Map.of(
                    "conversationUuid", conversation,
                    "prompt", "hello",
                    "modelPlatform", PLATFORM,
                    "modelName", MODEL));
            assertThat(rejected.events()).contains("[ERROR]").doesNotContain("[DONE]");
            awaitActiveSlotZero(session);
            assertThat(gateway.totalHttpRequests.get() - callsBeforeQuota).isEqualTo(1);
            assertThat(modelHealthService.isHealthy(PLATFORM, MODEL)).isTrue();
            assertThat(countRecords(session.userId())).isEqualTo(5);

            // 5b. 配额恢复（HTTP 200, 12/3 -> 4 microunits）
            gateway.quotaExceeded.set(false);
            StreamResult recovered = stream(session, "/chat/process", Map.of(
                    "conversationUuid", conversation,
                    "prompt", "hello",
                    "modelPlatform", PLATFORM,
                    "modelName", MODEL));
            assertThat(recovered.events()).first().isEqualTo("[START]");
            assertThat(recovered.events()).last().isEqualTo("[DONE]");
            awaitRecords(session.userId(), 6);
            awaitActiveSlotZero(session);

            // 逐笔按 callId 对账：网关账本 vs adi_llm_call_record
            List<Map<String, Object>> dbRows = database.queryForList("""
                    select uuid, source_type, source_id, model_platform, model_name, input_tokens, output_tokens
                    from adi_llm_call_record
                    where user_id = ?
                    order by id
                    """, session.userId());
            assertThat(dbRows).hasSize(6);
            assertThat(gateway.billedLedger).hasSize(6);

            Map<String, GatewayLedgerEntry> gatewayByCallId = new LinkedHashMap<>();
            for (GatewayLedgerEntry entry : gateway.billedLedger) {
                assertThat(entry.gatewayTrace()).startsWith("llm_");
                assertThat(gatewayByCallId.put(entry.callId(), entry)).isNull();
            }

            List<Integer> expectedSourceTypes = List.of(1, 2, 4, 4, 1, 1);
            int totalInput = 0;
            int totalOutput = 0;
            long dbTotalMicrounits = 0;
            long gatewayTotalMicrounits = 0;

            for (int i = 0; i < dbRows.size(); i++) {
                Map<String, Object> row = dbRows.get(i);
                String recordUuid = (String) row.get("uuid");
                int sourceType = ((Number) row.get("source_type")).intValue();
                long sourceId = ((Number) row.get("source_id")).longValue();
                int input = ((Number) row.get("input_tokens")).intValue();
                int output = ((Number) row.get("output_tokens")).intValue();

                assertThat(sourceType).isEqualTo(expectedSourceTypes.get(i));
                assertThat(sourceId).isPositive();
                assertThat(row.get("model_platform")).isEqualTo(PLATFORM);
                assertThat(row.get("model_name")).isEqualTo(MODEL);

                GatewayLedgerEntry ledger = gatewayByCallId.remove(recordUuid);
                assertThat(ledger).as("DB record uuid %s must match gateway callId", recordUuid).isNotNull();
                assertThat(input).isEqualTo(ledger.promptTokens());
                assertThat(output).isEqualTo(ledger.completionTokens());

                long recomputedCost = microunits(input, output);
                assertThat(recomputedCost).isEqualTo(ledger.costMicrounits());

                totalInput += input;
                totalOutput += output;
                dbTotalMicrounits += recomputedCost;
                gatewayTotalMicrounits += ledger.costMicrounits();
            }

            assertThat(gatewayByCallId).isEmpty();
            // S1-C 六笔对账总计口径：83 入 / 20 出 / 27 微单位，差额严格为 0
            assertThat(totalInput).isEqualTo(83);
            assertThat(totalOutput).isEqualTo(20);
            assertThat(dbTotalMicrounits).isEqualTo(27L);
            assertThat(gatewayTotalMicrounits - dbTotalMicrounits).isZero();

            // 用户日成本账本汇总校验（6 笔均为免费测试模型，累计 83 + 20 = 103 tokens）
            Integer dayCostTokens = database.queryForObject("""
                    select coalesce(sum(tokens), 0) from adi_user_day_cost where user_id = ?
                    """, Integer.class, session.userId());
            assertThat(dayCostTokens).isEqualTo(103);
        } finally {
            cleanupGatewayModel();
        }
    }

    private static long microunits(int promptTokens, int completionTokens) {
        return ((promptTokens * 150_000L + 999_999L) / 1_000_000L)
                + ((completionTokens * 600_000L + 999_999L) / 1_000_000L);
    }

    private void registerGatewayModel(String baseUrl) {
        Long platformId;
        if (database.update("update adi_model_platform set base_url = ?, api_key = ?, is_enable = true where name = ?",
                baseUrl, UUID.randomUUID().toString(), PLATFORM) == 0) {
            platformId = database.queryForObject("""
                    insert into adi_model_platform(name, title, base_url, api_key, is_enable, is_proxy_enable)
                    values (?, 'ArgusGate Test', ?, ?, true, false) returning id
                    """, Long.class, PLATFORM, baseUrl, UUID.randomUUID().toString());
        } else {
            platformId = database.queryForObject(
                    "select id from adi_model_platform where name = ?", Long.class, PLATFORM);
        }
        if (database.update("update adi_ai_model set is_enable = true where platform_id = ? and name = ?",
                platformId, MODEL) == 0) {
            database.update("""
                    insert into adi_ai_model(platform_id, name, title, type, capabilities, is_enable, is_free)
                    values (?, ?, ?, 'chat', '{"context_window":8192}'::jsonb, true, true)
                    """, platformId, MODEL, MODEL);
        }
        aiModelService.init();
    }

    private void cleanupGatewayModel() {
        database.update("""
                update adi_ai_model set is_enable = false
                where platform_id = (select id from adi_model_platform where name = ?) and name = ?
                """, PLATFORM, MODEL);
        aiModelService.init();
    }

    private String createConversation(Session session) throws Exception {
        String character = uuid();
        database.update("insert into adi_character(uuid, user_id, is_agentic) values (?, ?, false)",
                character, session.userId());
        return postJson("/conversation/add", session.token(),
                Map.of("characterUuid", character, "title", "Billing Reconcile")).path("uuid").asText();
    }

    private String createIndexedKnowledgeQa(Session session) throws Exception {
        float[] vector = new float[384];
        vector[0] = 1;
        Embedding embedding = Embedding.from(vector);
        when(embeddingModel.embed(anyString())).thenReturn(Response.from(embedding));
        when(embeddingModel.embedAll(anyList())).thenAnswer(invocation ->
                Response.from(Collections.nCopies(((List<?>) invocation.getArgument(0)).size(), embedding)));

        String library = postJson("/knowledge-base/saveOrUpdate", session.token(),
                Map.of("title", "R4 Billing KB", "ingestTokenEstimator", "openai", "isStrict", true))
                .path("uuid").asText();
        MockMultipartFile file = new MockMultipartFile("files", "orbit.txt", "text/plain",
                "The archive marker for reconciliation is ORBIT729.".getBytes(StandardCharsets.UTF_8));
        byte[] upload = mvc.perform(multipart("/knowledge-base/uploadDocs/{uuid}", library)
                        .file(file).param("indexTypes", "embedding").header(AUTHORIZATION, session.token()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        String itemUuid = json.readTree(upload).at("/data/0/itemUuid").asText();
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(database.queryForObject("""
                        select count(*) from adi_knowledge_base_item
                        where uuid = ? and kb_uuid = ? and embedding_status = ? and embedding_completed_at is not null
                        """, Integer.class, itemUuid, library, EmbeddingStatusEnum.DONE.getValue())).isEqualTo(1));

        return postJson("/knowledge-base/qa/add/" + library, session.token(),
                Map.of("question", "What is the archive marker?", "modelName", MODEL)).path("uuid").asText();
    }

    private String createTwoNodeWorkflow(Session session) throws Exception {
        JsonNode flow = postJson("/workflow/add", session.token(),
                Map.of("title", "R4 Reconcile Flow", "remark", "Two Answer nodes", "isPublic", false));
        String workflowUuid = flow.path("uuid").asText();
        String prev = flow.at("/nodes/0/uuid").asText();
        Long answerComponent = database.queryForObject(
                "select id from adi_workflow_component where name = 'Answer'", Long.class);
        Long endComponent = database.queryForObject(
                "select id from adi_workflow_component where name = 'End'", Long.class);

        String node1 = uuid();
        String node2 = uuid();
        String end = uuid();
        List<Map<String, Object>> nodes = List.of(
                Map.of("uuid", node1, "workflowComponentId", answerComponent, "title", "Answer0",
                        "inputConfig", Map.of("user_inputs", List.of(), "ref_inputs", List.of()),
                        "nodeConfig", Map.of("prompt", "R4_STEP_ONE", "model_name", MODEL, "model_platform", PLATFORM),
                        "positionX", 200, "positionY", 100),
                Map.of("uuid", node2, "workflowComponentId", answerComponent, "title", "Answer1",
                        "inputConfig", Map.of("user_inputs", List.of(), "ref_inputs", List.of()),
                        "nodeConfig", Map.of("prompt", "R4_STEP_TWO", "model_name", MODEL, "model_platform", PLATFORM),
                        "positionX", 400, "positionY", 100),
                Map.of("uuid", end, "workflowComponentId", endComponent, "title", "End2",
                        "inputConfig", Map.of("user_inputs", List.of(), "ref_inputs", List.of()),
                        "nodeConfig", Map.of("result", "completed-r4"),
                        "positionX", 600, "positionY", 100)
        );
        List<Map<String, Object>> edges = List.of(
                Map.of("uuid", uuid(), "sourceNodeUuid", prev, "targetNodeUuid", node1, "sourceHandle", "", "isNew", true),
                Map.of("uuid", uuid(), "sourceNodeUuid", node1, "targetNodeUuid", node2, "sourceHandle", "", "isNew", true),
                Map.of("uuid", uuid(), "sourceNodeUuid", node2, "targetNodeUuid", end, "sourceHandle", "", "isNew", true)
        );
        postJson("/workflow/update", session.token(), Map.of(
                "uuid", workflowUuid, "nodes", nodes, "edges", edges,
                "deleteNodes", List.of(), "deleteEdges", List.of()));
        return postJson("/external-api-key/workflow/" + workflowUuid, session.token(), Map.of())
                .path("rawKey").asText();
    }

    private JsonNode postJson(String path, String token, Map<String, ?> body) throws Exception {
        byte[] result = mvc.perform(post(path).header(AUTHORIZATION, token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(body)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.success").value(true))
                .andReturn().getResponse().getContentAsByteArray();
        return json.readTree(result).path("data");
    }

    private StreamResult stream(Session session, String path, Map<String, ?> body) throws IOException {
        String trace = uuid();
        HttpURLConnection conn = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty(AUTHORIZATION, session.token());
        conn.setRequestProperty(TraceContext.HEADER, trace);
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Accept", "text/event-stream");
        try (OutputStream out = conn.getOutputStream()) {
            out.write(json.writeValueAsBytes(body));
        }
        assertThat(conn.getResponseCode()).isEqualTo(200);
        List<String> events = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String currentEvent = "";
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("event:")) {
                    currentEvent = line.substring(6);
                    events.add(currentEvent);
                } else if (line.startsWith("data:") && !line.startsWith("data: [META]")
                        && currentEvent.isEmpty()) {
                    text.append(line.substring(5).trim());
                } else if (line.isEmpty()) {
                    currentEvent = "";
                }
            }
        }
        return new StreamResult(events, text.toString());
    }

    private void awaitRecords(long userId, int expected) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(countRecords(userId)).isEqualTo(expected));
    }

    private int countRecords(long userId) {
        Integer count = database.queryForObject(
                "select count(*) from adi_llm_call_record where user_id = ?", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private void awaitActiveSlotZero(Session session) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(redis.opsForSet().size(session.activeKey())).isZero());
    }

    private record StreamResult(List<String> events, String text) {
    }

    private record GatewayLedgerEntry(String gatewayTrace, String callId, int promptTokens,
                                      int completionTokens, long costMicrounits, boolean failover) {
    }

    /**
     * 模拟 ArgusGate + 双部署（primary/backup）的隔离本地假模型网关。
     */
    private static final class ReconcilingGatewayStub implements AutoCloseable {
        private static final ObjectMapper STUB_JSON = new ObjectMapper();
        private final HttpServer server;
        private final ExecutorService workers = Executors.newFixedThreadPool(4);
        final AtomicBoolean quotaExceeded = new AtomicBoolean(false);
        final AtomicInteger totalHttpRequests = new AtomicInteger();
        final AtomicInteger failoverCount = new AtomicInteger();
        final List<GatewayLedgerEntry> billedLedger = new CopyOnWriteArrayList<>();

        ReconcilingGatewayStub() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/chat/completions", this::handle);
            server.setExecutor(workers);
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        }

        private void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                JsonNode reqJson = STUB_JSON.readTree(body);
                if (!reqJson.path("stream").asBoolean(false)) {
                    byte[] response = """
                            {"id":"chatcmpl-nonstream","model":"%s","choices":[{"index":0,"message":{"role":"assistant","content":"[]"},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":2,"total_tokens":12}}
                            """.formatted(MODEL).getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                    return;
                }

                totalHttpRequests.incrementAndGet();
                String gatewayTrace = exchange.getRequestHeaders().getFirst(TraceContext.HEADER);
                String callId = gatewayTrace != null && gatewayTrace.startsWith("llm_")
                        ? gatewayTrace.substring(4) : "";

                if (quotaExceeded.get()) {
                    byte[] err = """
                            {"error":{"code":"LLM_QUOTA_EXCEEDED","type":"quota_error","message":"daily quota exhausted"}}
                            """.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.getResponseHeaders().set("Retry-After", "60");
                    exchange.sendResponseHeaders(429, err.length);
                    exchange.getResponseBody().write(err);
                    return;
                }

                boolean isStepTwo = body.contains("R4_STEP_TWO");
                boolean isKb = body.contains("ORBIT729");
                boolean isFailover = body.contains("thanks");
                if (isFailover) {
                    // 模拟网关内主部署 503 后切备部署成功返回 200
                    failoverCount.incrementAndGet();
                }

                int promptTokens = isStepTwo ? 23 : 12;
                int completionTokens = isStepTwo ? 5 : 3;
                String finalChunk = isKb ? "ORBIT729" : (isStepTwo ? "step2" : "hello");

                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, 0);
                OutputStream out = exchange.getResponseBody();
                sendSse(out, """
                        {"id":"chatcmpl-r4","model":"%s","choices":[{"index":0,"delta":{"role":"assistant","content":"first"}}]}""".formatted(MODEL));
                sendSse(out, """
                        {"id":"chatcmpl-r4","model":"%s","choices":[{"index":0,"delta":{"content":"second"}}]}""".formatted(MODEL));
                sendSse(out, """
                        {"id":"chatcmpl-r4","model":"%s","choices":[{"index":0,"delta":{"content":"%s"}}]}""".formatted(MODEL, finalChunk));
                sendSse(out, """
                        {"id":"chatcmpl-r4","model":"%s","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":%d,"completion_tokens":%d,"total_tokens":%d}}"""
                        .formatted(MODEL, promptTokens, completionTokens, promptTokens + completionTokens));
                sendSse(out, "[DONE]");

                billedLedger.add(new GatewayLedgerEntry(
                        gatewayTrace, callId, promptTokens, completionTokens,
                        microunits(promptTokens, completionTokens), isFailover));
            }
        }

        private static void sendSse(OutputStream out, String data) throws IOException {
            out.write(("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        }

        @Override
        public void close() {
            server.stop(0);
            workers.shutdownNow();
        }
    }
}
