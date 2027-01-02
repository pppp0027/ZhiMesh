package com.pppp.zhimesh.common.platform.llm;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.common.platform.util.LLMTokenUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelRequest;
import com.pppp.zhimesh.kernel.util.AesUtil;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.languagemodel.SyncChatModelHandle;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.model.ModelCapabilities.ThinkingCapability;
import com.pppp.zhimesh.platform.util.GatewayApiKeyCipher;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wire-level HTTP stub tests verifying that LangChain4j 1.14.1 sends the unified
 * {@code reasoning_effort} JSON field, streams {@code delta.reasoning_content},
 * extracts {@code completion_tokens_details.reasoning_tokens}, and defaults
 * background {@link SyncChatModelHandle} calls to {@code "none"} on OPTIONAL models.
 */
class GatewayReasoningEffortWireTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final List<JsonNode> capturedBodies = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private ModelPlatform platform;
    private String previousAesKey;

    @BeforeEach
    void setUp() throws IOException {
        previousAesKey = AesUtil.AES_KEY;
        AesUtil.AES_KEY = "1234567890abcdef";
        capturedBodies.clear();

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                byte[] reqBytes = exchange.getRequestBody().readAllBytes();
                JsonNode reqJson = MAPPER.readTree(reqBytes);
                capturedBodies.add(reqJson);

                boolean stream = reqJson.path("stream").asBoolean(false);
                if (stream) {
                    String sse = ""
                            + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                            + "\"model\":\"gpt-5.4-mini\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\","
                            + "\"reasoning_content\":\"step 1 \"},\"finish_reason\":null}]}\n\n"
                            + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                            + "\"model\":\"gpt-5.4-mini\",\"choices\":[{\"index\":0,\"delta\":{"
                            + "\"reasoning_content\":\"step 2\"},\"finish_reason\":null}]}\n\n"
                            + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                            + "\"model\":\"gpt-5.4-mini\",\"choices\":[{\"index\":0,\"delta\":{"
                            + "\"content\":\"final answer\"},\"finish_reason\":null}]}\n\n"
                            + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                            + "\"model\":\"gpt-5.4-mini\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":12,\"completion_tokens\":80,\"total_tokens\":92,"
                            + "\"completion_tokens_details\":{\"reasoning_tokens\":64}}}\n\n"
                            + "data: [DONE]\n\n";
                    byte[] body = sse.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                } else {
                    String json = """
                            {
                              "id": "chatcmpl-sync-1",
                              "object": "chat.completion",
                              "created": 1,
                              "model": "gpt-5.4-mini",
                              "choices": [{
                                "index": 0,
                                "message": {
                                  "role": "assistant",
                                  "content": "sync answer",
                                  "reasoning_content": "sync thought"
                                },
                                "finish_reason": "stop"
                              }],
                              "usage": {
                                "prompt_tokens": 20,
                                "completion_tokens": 150,
                                "total_tokens": 170,
                                "completion_tokens_details": {
                                  "reasoning_tokens": 128
                                }
                              }
                            }
                            """;
                    byte[] body = json.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            }
        });
        server.start();

        platform = new ModelPlatform();
        platform.setId(1L);
        platform.setName("argusgate");
        platform.setApiKey(GatewayApiKeyCipher.encrypt("sk-gateway-test-key"));
        platform.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        platform.setIsEnable(true);
        platform.setIsProxyEnable(false);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        AesUtil.AES_KEY = previousAesKey;
    }

    @Test
    void blockingRequestSendsWireReasoningEffortAndExtractsThinkingAndReasoningTokens() {
        AiModel model = chatModelWith(ThinkingCapability.optional(
                List.of("low", "medium", "high"), "none", true));
        GatewayLlmService service = new GatewayLlmService(model, platform);

        LlmChatRequestAssembler assembler = new LlmChatRequestAssembler();
        ChatModelRequest reqParams = ChatModelRequest.builder()
                .userMessage("solve this")
                .returnThinking(true)
                .reasoningEffort("high")
                .wireReasoningEffort("high")
                .build();
        ChatRequest chatRequest = assembler.createChatRequest(service, reqParams, List.of());

        ChatModel chatModel = service.buildChatLLM(ChatModelBuilderProperties.builder()
                .returnThinking(true)
                .reasoningEffort("high")
                .build());
        ChatResponse response = chatModel.chat(chatRequest);

        assertThat(capturedBodies).hasSize(1);
        assertThat(capturedBodies.get(0).path("reasoning_effort").asText()).isEqualTo("high");
        assertThat(response.aiMessage().text()).isEqualTo("sync answer");
        assertThat(response.aiMessage().thinking()).isEqualTo("sync thought");
        assertThat(LLMTokenUtil.extractReasoningTokens(response.metadata().tokenUsage())).isEqualTo(128);
    }

    @Test
    void streamingRequestSendsWireReasoningEffortAndCapturesPartialThinkingAndReasoningTokens() throws Exception {
        AiModel model = chatModelWith(ThinkingCapability.optional(
                List.of("low", "medium", "high"), "medium", true));
        GatewayLlmService service = new GatewayLlmService(model, platform);

        LlmChatRequestAssembler assembler = new LlmChatRequestAssembler();
        ChatModelRequest reqParams = ChatModelRequest.builder()
                .userMessage("think step by step")
                .returnThinking(true)
                .reasoningEffort("medium")
                .wireReasoningEffort("medium")
                .build();
        ChatRequest chatRequest = assembler.createChatRequest(service, reqParams, List.of());

        StreamingChatModel streamingModel = service.buildStreamingChatModel(ChatModelBuilderProperties.builder()
                .returnThinking(true)
                .reasoningEffort("medium")
                .build());

        List<String> thinkingChunks = new CopyOnWriteArrayList<>();
        CompletableFuture<ChatResponse> done = new CompletableFuture<>();
        streamingModel.chat(chatRequest, new StreamingChatResponseHandler() {
            @Override
            public void onPartialResponse(String partialResponse) {
            }

            @Override
            public void onPartialThinking(PartialThinking partialThinking) {
                thinkingChunks.add(partialThinking.text());
            }

            @Override
            public void onCompleteResponse(ChatResponse completeResponse) {
                done.complete(completeResponse);
            }

            @Override
            public void onError(Throwable error) {
                done.completeExceptionally(error);
            }
        });

        ChatResponse finalResponse = done.get(10, TimeUnit.SECONDS);

        assertThat(capturedBodies).hasSize(1);
        assertThat(capturedBodies.get(0).path("stream").asBoolean()).isTrue();
        assertThat(capturedBodies.get(0).path("reasoning_effort").asText()).isEqualTo("medium");
        assertThat(String.join("", thinkingChunks)).isEqualTo("step 1 step 2");
        assertThat(finalResponse.aiMessage().thinking()).isEqualTo("step 1 step 2");
        assertThat(finalResponse.aiMessage().text()).isEqualTo("final answer");
        assertThat(LLMTokenUtil.extractReasoningTokens(finalResponse.metadata().tokenUsage())).isEqualTo(64);
    }

    @Test
    void syncChatModelHandleDefaultsOptionalModelToNoneForBackgroundTasks() {
        AiModel optionalModel = chatModelWith(ThinkingCapability.optional(
                List.of("low", "medium", "high"), "high", true));
        SyncChatModelHandle handle = new SyncChatModelHandle(optionalModel, platform, null, null);

        handle.buildChatLLM(null).chat("extract knowledge graph entities");

        assertThat(capturedBodies).hasSize(1);
        assertThat(capturedBodies.get(0).path("reasoning_effort").asText()).isEqualTo("none");
    }

    @Test
    void syncChatModelHandleOmitsReasoningEffortForNonReasoningModel() {
        AiModel nonReasoningModel = chatModelWith(ThinkingCapability.none());
        SyncChatModelHandle handle = new SyncChatModelHandle(nonReasoningModel, platform, null, null);

        handle.buildChatLLM(null).chat("plain completion");

        assertThat(capturedBodies).hasSize(1);
        assertThat(capturedBodies.get(0).has("reasoning_effort")).isFalse();
    }

    @Test
    void withoutToolSpecificationsPreservesOpenAiReasoningEffort() {
        OpenAiChatRequestParameters original = OpenAiChatRequestParameters.builder()
                .reasoningEffort("high")
                .toolSpecifications(List.of(ToolSpecification.builder().name("ping").description("ping").build()))
                .build();

        ChatRequestParameters stripped = LlmChatRequestAssembler.withoutToolSpecifications(original);

        assertThat(stripped).isInstanceOf(OpenAiChatRequestParameters.class);
        assertThat(((OpenAiChatRequestParameters) stripped).reasoningEffort()).isEqualTo("high");
        assertThat(stripped.toolSpecifications()).isEmpty();
    }

    private AiModel chatModelWith(ThinkingCapability thinking) {
        AiModel model = new AiModel();
        model.setId(10L);
        model.setPlatformId(platform.getId());
        model.setPlatform(platform.getName());
        model.setName("gpt-5.4-mini");
        model.setType("chat");
        model.setIsEnable(true);
        ModelCapabilities caps = ModelCapabilities.defaultsForType("chat");
        caps.setContextWindow(128000);
        caps.setThinking(thinking);
        model.setCapabilities(caps);
        return model;
    }
}
