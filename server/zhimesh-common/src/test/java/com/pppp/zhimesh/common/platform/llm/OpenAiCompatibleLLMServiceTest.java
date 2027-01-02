package com.pppp.zhimesh.common.platform.llm;

import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.AesUtil;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.util.GatewayApiKeyCipher;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiCompatibleLLMServiceTest {

    private final List<String> traces = new CopyOnWriteArrayList<>();
    private final List<String> authHeaders = new CopyOnWriteArrayList<>();
    private final ModelPlatform platform = new ModelPlatform();
    private HttpServer server;
    private GatewayLlmService service;
    private String rawApiKey;
    private String previousAesKey;

    @BeforeEach
    void serveQuotaRejection() throws IOException {
        previousAesKey = AesUtil.AES_KEY;
        AesUtil.AES_KEY = "1234567890abcdef";
        rawApiKey = "sk-test-" + UuidUtil.createShort();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                traces.add(exchange.getRequestHeaders().getFirst(TraceContext.HEADER));
                authHeaders.add(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] body = """
                        {"error":{"code":"LLM_QUOTA_EXCEEDED","message":"token quota exceeded"}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("Retry-After", "60");
                exchange.sendResponseHeaders(429, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        platform.setId(1L);
        platform.setName("argusgate");
        platform.setApiKey(GatewayApiKeyCipher.encrypt(rawApiKey));
        platform.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        platform.setIsEnable(true);
        platform.setIsProxyEnable(false);
        AiModel model = new AiModel();
        model.setPlatformId(1L);
        model.setName("test-model");
        model.setPlatform(platform.getName());
        ModelCapabilities caps = new ModelCapabilities();
        caps.setContextWindow(8192);
        model.setCapabilities(caps);
        service = new GatewayLlmService(model, platform);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        AesUtil.AES_KEY = previousAesKey;
    }

    @Test
    void modelReuseGetsDistinctChildTracesEvenWithALongBusinessTrace() {
        String parent = "a".repeat(64);
        try (var ignored = TraceContext.open(parent)) {
            var model = service.buildChatLLM(new ChatModelBuilderProperties());
            assertThatThrownBy(() -> model.chat("one")).hasMessageContaining("quota");
            assertThatThrownBy(() -> model.chat("two")).hasMessageContaining("quota");
            assertThat(traces).hasSize(2).doesNotHaveDuplicates()
                    .allMatch(trace -> trace.matches("llm_[a-f0-9]{32}"));
            assertThat(authHeaders).containsOnly("Bearer " + rawApiKey);
            assertThat(TraceContext.current()).isEqualTo(parent);
        }
    }

    @Test
    void separateClientsForTheSameTurnDoNotReuseCallIds() {
        try (var ignored = TraceContext.open("shared-turn")) {
            var properties = new ChatModelBuilderProperties();
            var answer = service.buildChatLLM(properties);
            var verdict = service.buildChatLLM(properties);
            assertThatThrownBy(() -> answer.chat("answer")).hasMessageContaining("quota");
            assertThatThrownBy(() -> verdict.chat("verdict")).hasMessageContaining("quota");
            assertThat(traces).hasSize(2).doesNotHaveDuplicates();
        }
    }

    @Test
    void quotaRejectionDoesNotMultiplyRequests() {
        try (var ignored = TraceContext.open("business")) {
            var properties = new ChatModelBuilderProperties();
            var model = service.buildChatLLM(properties);
            assertThatThrownBy(() -> model.chat("hello")).hasMessageContaining("quota");
            assertThat(traces).containsExactly("llm_" + properties.getCallId());
            assertThat(TraceContext.current()).isEqualTo("business");
        }
    }
}
