package com.pppp.zhimesh.platform.service;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.util.AesUtil;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.dto.GatewayConnectionTestResp;
import com.pppp.zhimesh.platform.dto.GatewayModelSyncResp;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.model.ModelCapabilities.ThinkingCapability;
import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import com.pppp.zhimesh.platform.util.GatewayApiKeyCipher;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GatewayCatalogSyncServiceTest {

    private HttpServer server;
    private String previousAesKey;
    private ModelPlatformService platformService;
    private AiModelService aiModelService;
    private GatewayCatalogSyncService syncService;
    private ModelPlatform platform;
    private final AtomicReference<String> observedAuth = new AtomicReference<>();

    private static final String REMOTE_MODELS_JSON = """
            {
              "object": "list",
              "data": [
                {
                  "id": "gpt-5.4-mini",
                  "display_name": "GPT-5.4 Mini",
                  "model_type": "chat",
                  "capabilities": {
                    "input_modalities": ["text", "image"],
                    "output_modalities": ["text"],
                    "context_window": 272000,
                    "max_output_tokens": 16384,
                    "tool_calling": true,
                    "structured_output": ["json_object", "json_schema"],
                    "web_search": false,
                    "thinking": {
                      "mode": "OPTIONAL",
                      "supported_efforts": ["low", "medium", "high"],
                      "default_effort": "medium",
                      "compatible_with_tools": true
                    }
                  },
                  "spec": {}
                },
                {
                  "id": "text-embedding-3-small",
                  "display_name": "Embedding Small",
                  "model_type": "embedding",
                  "capabilities": {
                    "input_modalities": ["text"],
                    "context_window": 8191
                  },
                  "spec": {"dimension": 1536}
                }
              ]
            }
            """;

    @BeforeEach
    void setUp() throws Exception {
        previousAesKey = AesUtil.AES_KEY;
        AesUtil.AES_KEY = "1234567890abcdef";
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            try (exchange) {
                observedAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] bytes = REMOTE_MODELS_JSON.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();

        platformService = mock(ModelPlatformService.class);
        aiModelService = mock(AiModelService.class);
        syncService = new GatewayCatalogSyncService();
        ReflectionTestUtils.setField(syncService, "modelPlatformService", platformService);
        ReflectionTestUtils.setField(syncService, "aiModelService", aiModelService);
        ReflectionTestUtils.setField(syncService, "adiProperties", new ZhiMeshProperties());

        platform = new ModelPlatform();
        platform.setId(10L);
        platform.setName("argusgate");
        platform.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        platform.setApiKey(GatewayApiKeyCipher.encrypt("sk-gateway-secret-1234"));
        platform.setIsEnable(true);
        platform.setIsProxyEnable(false);
        platform.setConfig(ModelPlatformConfig.defaultsForArgusGate());
        when(platformService.getByIdOrThrow(10L)).thenReturn(platform);
        when(aiModelService.resolveProxyAddress()).thenReturn(null);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        AesUtil.AES_KEY = previousAesKey;
    }

    @Test
    void testConnectionDecryptsApiKeyAndCountsModels() {
        GatewayConnectionTestResp resp = syncService.testConnection(10L);

        assertThat(resp.isSuccess()).isTrue();
        assertThat(resp.getHttpStatus()).isEqualTo(200);
        assertThat(resp.getModelCount()).isEqualTo(2);
        assertThat(observedAuth.get()).isEqualTo("Bearer sk-gateway-secret-1234");
    }

    @Test
    void dryRunPreviewsDiffWithoutWritingDatabase() {
        when(aiModelService.listByPlatformId(10L)).thenReturn(List.of());

        GatewayModelSyncResp resp = syncService.syncModels(10L, true);

        assertThat(resp.isDryRun()).isTrue();
        assertThat(resp.getRemoteCount()).isEqualTo(2);
        assertThat(resp.getAdded()).hasSize(2);
        assertThat(resp.getUpdated()).isEmpty();
        assertThat(resp.getMissingInGateway()).isEmpty();
        verify(aiModelService, never()).save(any());
        verify(aiModelService, never()).updateById(any(AiModel.class));
        verify(aiModelService, never()).refreshCatalog();
    }

    @Test
    void applySyncUpsertsPreservesAdminCustomizationsAndDisablesMissingSyncedModels() {
        AiModel existingChat = new AiModel();
        existingChat.setId(101L);
        existingChat.setPlatformId(10L);
        existingChat.setName("gpt-5.4-mini");
        existingChat.setTitle("Admin Custom Title");
        existingChat.setType("chat");
        existingChat.setSource(ZhiMeshConstant.ModelSource.GATEWAY_SYNC);
        existingChat.setIsEnable(true);
        existingChat.setIsFree(true);
        existingChat.setSortOrder(5);
        ModelCapabilities oldCaps = ModelCapabilities.defaultsForType("chat");
        oldCaps.setContextWindow(128000);
        oldCaps.setThinking(ThinkingCapability.optional(List.of("low", "medium", "high"), "none", true));
        existingChat.setCapabilities(oldCaps);

        AiModel retiredSynced = new AiModel();
        retiredSynced.setId(102L);
        retiredSynced.setPlatformId(10L);
        retiredSynced.setName("old-retired-model");
        retiredSynced.setTitle("Old Model");
        retiredSynced.setType("chat");
        retiredSynced.setSource(ZhiMeshConstant.ModelSource.GATEWAY_SYNC);
        retiredSynced.setIsEnable(true);

        when(aiModelService.listByPlatformId(10L)).thenReturn(List.of(existingChat, retiredSynced));

        GatewayModelSyncResp resp = syncService.syncModels(10L, false);

        assertThat(resp.isDryRun()).isFalse();
        assertThat(resp.getAdded()).extracting(GatewayModelSyncResp.ModelChangeItem::getName)
                .containsExactly("text-embedding-3-small");
        assertThat(resp.getUpdated()).extracting(GatewayModelSyncResp.ModelChangeItem::getName)
                .containsExactly("gpt-5.4-mini");
        assertThat(resp.getMissingInGateway()).extracting(GatewayModelSyncResp.ModelChangeItem::getName)
                .containsExactly("old-retired-model");

        // Verify updated patch preserves admin title, isEnable, isFree, sortOrder, AND admin default_effort='none'
        ArgumentCaptor<AiModel> updateCaptor = ArgumentCaptor.forClass(AiModel.class);
        verify(aiModelService, org.mockito.Mockito.times(2)).updateById(updateCaptor.capture());
        AiModel updatedChatPatch = updateCaptor.getAllValues().stream()
                .filter(m -> Long.valueOf(101L).equals(m.getId())).findFirst().orElseThrow();
        assertThat(updatedChatPatch.getTitle()).isNull(); // untouched -> preserves "Admin Custom Title"
        assertThat(updatedChatPatch.getIsEnable()).isNull();
        assertThat(updatedChatPatch.getIsFree()).isNull();
        assertThat(updatedChatPatch.getSortOrder()).isNull();
        assertThat(updatedChatPatch.getCapabilities().getContextWindow()).isEqualTo(272000);
        assertThat(updatedChatPatch.getCapabilities().getThinking().getDefaultEffort()).isEqualTo("none");

        // Verify retired synced model was disabled (not deleted)
        AiModel disabledPatch = updateCaptor.getAllValues().stream()
                .filter(m -> Long.valueOf(102L).equals(m.getId())).findFirst().orElseThrow();
        assertThat(disabledPatch.getIsEnable()).isFalse();

        verify(aiModelService).refreshCatalog();
    }
}
