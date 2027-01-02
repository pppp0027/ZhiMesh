package com.pppp.zhimesh.platform.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.dto.GatewayConnectionTestResp;
import com.pppp.zhimesh.platform.dto.GatewayModelSyncResp;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.gateway.GatewayClientFactory;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import com.pppp.zhimesh.platform.model.ReasoningEffort;
import com.pppp.zhimesh.platform.model.ThinkingMode;
import com.pppp.zhimesh.platform.typehandler.ModelCapabilitiesTypeHandler;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Tests connectivity and synchronizes authorized logical models from an ArgusGate
 * (OpenAI-compatible) {@code GET /v1/models} endpoint.
 */
@Slf4j
@Service
public class GatewayCatalogSyncService {

    private static final ObjectMapper SNAKE_MAPPER = ModelCapabilitiesTypeHandler.SNAKE_CASE_MAPPER;

    @Resource
    private ModelPlatformService modelPlatformService;

    @Resource
    private AiModelService aiModelService;

    @Resource
    private ZhiMeshProperties adiProperties;

    public GatewayConnectionTestResp testConnection(Long platformId) {
        ModelPlatform platform = modelPlatformService.getByIdOrThrow(platformId);
        if (StringUtils.isBlank(platform.getBaseUrl())) {
            return GatewayConnectionTestResp.builder()
                    .success(false)
                    .httpStatus(0)
                    .latencyMs(0)
                    .modelCount(0)
                    .message("Gateway base_url is empty")
                    .build();
        }
        long startNs = System.nanoTime();
        try {
            HttpResponse<String> response = fetchModelsEndpoint(platform);
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return GatewayConnectionTestResp.builder()
                        .success(false)
                        .httpStatus(response.statusCode())
                        .latencyMs(latencyMs)
                        .modelCount(0)
                        .message("Gateway returned HTTP " + response.statusCode())
                        .build();
            }
            List<RemoteModelEntry> models = parseRemoteModels(response.body());
            return GatewayConnectionTestResp.builder()
                    .success(true)
                    .httpStatus(response.statusCode())
                    .latencyMs(latencyMs)
                    .modelCount(models.size())
                    .message("OK")
                    .build();
        } catch (Exception e) {
            long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
            log.warn("Gateway connection test failed for platform {}: {}", platform.getName(), e.getMessage());
            return GatewayConnectionTestResp.builder()
                    .success(false)
                    .httpStatus(0)
                    .latencyMs(latencyMs)
                    .modelCount(0)
                    .message(StringUtils.defaultIfBlank(e.getMessage(), e.getClass().getSimpleName()))
                    .build();
        }
    }

    public GatewayModelSyncResp syncModels(Long platformId, boolean dryRun) {
        ModelPlatform platform = modelPlatformService.getByIdOrThrow(platformId);
        if (StringUtils.isBlank(platform.getBaseUrl())) {
            throw new BaseException(ErrorEnum.A_PARAMS_ERROR);
        }
        HttpResponse<String> response;
        try {
            response = fetchModelsEndpoint(platform);
        } catch (Exception e) {
            log.warn("Gateway /models fetch failed for platform {}: {}", platform.getName(), e.getMessage());
            throw new IllegalStateException("Failed to fetch gateway models: " + e.getMessage(), e);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("Gateway /models returned HTTP " + response.statusCode());
        }

        List<RemoteModelEntry> remoteModels = parseRemoteModels(response.body());
        List<AiModel> existingList = aiModelService.listByPlatformId(platform.getId());
        Map<String, AiModel> existingByName = new LinkedHashMap<>();
        for (AiModel item : existingList) {
            existingByName.put(item.getName(), item);
        }

        List<GatewayModelSyncResp.ModelChangeItem> added = new ArrayList<>();
        List<GatewayModelSyncResp.ModelChangeItem> updated = new ArrayList<>();
        List<GatewayModelSyncResp.ModelChangeItem> missingInGateway = new ArrayList<>();
        int unchangedCount = 0;
        boolean dbChanged = false;

        Set<String> seenRemoteNames = new LinkedHashSet<>();
        for (RemoteModelEntry remote : remoteModels) {
            if (!seenRemoteNames.add(remote.name())) {
                continue;
            }
            AiModel existing = existingByName.get(remote.name());
            if (existing == null) {
                Long insertedId = null;
                if (!dryRun) {
                    AiModel created = new AiModel();
                    created.setPlatformId(platform.getId());
                    created.setName(remote.name());
                    created.setTitle(remote.title());
                    created.setType(remote.type());
                    created.setCapabilities(remote.capabilities());
                    created.setSpec(remote.spec());
                    created.setSource(ZhiMeshConstant.ModelSource.GATEWAY_SYNC);
                    created.setIsFree(false);
                    created.setIsEnable(false);
                    created.setSortOrder(0);
                    created.setRemark("");
                    aiModelService.save(created);
                    insertedId = created.getId();
                    dbChanged = true;
                }
                added.add(GatewayModelSyncResp.ModelChangeItem.builder()
                        .modelId(insertedId)
                        .name(remote.name())
                        .title(remote.title())
                        .type(remote.type())
                        .capabilities(remote.capabilities())
                        .spec(remote.spec())
                        .detail("new")
                        .build());
                continue;
            }

            ModelCapabilities mergedCaps = mergeCapabilitiesPreservingAdminDefaultEffort(
                    existing.getEffectiveCapabilities(), remote.capabilities());
            ObjectNode existingSpec = existing.getSpec() == null ? SNAKE_MAPPER.createObjectNode() : existing.getSpec();
            boolean changed = !Objects.equals(existing.getType(), remote.type())
                    || !Objects.equals(existing.getEffectiveCapabilities(), mergedCaps)
                    || !Objects.equals(existingSpec, remote.spec());
            if (!changed) {
                unchangedCount++;
                continue;
            }
            if (!dryRun) {
                AiModel patch = new AiModel();
                patch.setId(existing.getId());
                patch.setType(remote.type());
                patch.setCapabilities(mergedCaps);
                patch.setSpec(remote.spec());
                if (StringUtils.isBlank(existing.getTitle())) {
                    patch.setTitle(remote.title());
                }
                // Preserve admin-managed title, isEnable, isFree, sortOrder, and valid defaultEffort.
                aiModelService.updateById(patch);
                dbChanged = true;
            }
            updated.add(GatewayModelSyncResp.ModelChangeItem.builder()
                    .modelId(existing.getId())
                    .name(existing.getName())
                    .title(StringUtils.isNotBlank(existing.getTitle()) ? existing.getTitle() : remote.title())
                    .type(remote.type())
                    .capabilities(mergedCaps)
                    .spec(remote.spec())
                    .detail("capabilities/spec updated")
                    .build());
        }

        for (AiModel existing : existingList) {
            if (seenRemoteNames.contains(existing.getName())) {
                continue;
            }
            if (!ZhiMeshConstant.ModelSource.GATEWAY_SYNC.equalsIgnoreCase(existing.getSource())) {
                continue;
            }
            if (!dryRun && Boolean.TRUE.equals(existing.getIsEnable())) {
                AiModel disablePatch = new AiModel();
                disablePatch.setId(existing.getId());
                disablePatch.setIsEnable(false);
                aiModelService.updateById(disablePatch);
                dbChanged = true;
            }
            missingInGateway.add(GatewayModelSyncResp.ModelChangeItem.builder()
                    .modelId(existing.getId())
                    .name(existing.getName())
                    .title(existing.getTitle())
                    .type(existing.getType())
                    .capabilities(existing.getEffectiveCapabilities())
                    .spec(existing.getSpec())
                    .detail("absent from gateway /models; disabled without deleting history")
                    .build());
        }

        if (!dryRun && dbChanged) {
            aiModelService.refreshCatalog();
        }

        return GatewayModelSyncResp.builder()
                .dryRun(dryRun)
                .remoteCount(seenRemoteNames.size())
                .added(added)
                .updated(updated)
                .missingInGateway(missingInGateway)
                .unchangedCount(unchangedCount)
                .build();
    }

    private HttpResponse<String> fetchModelsEndpoint(ModelPlatform platform) throws Exception {
        ModelPlatformConfig config = platform.getEffectiveConfig();
        String url = GatewayClientFactory.resolveEndpointUrl(
                platform.getBaseUrl(), config.effectiveModelsPath(), false);
        InetSocketAddress proxy = aiModelService.resolveProxyAddress();
        HttpClient client = GatewayClientFactory.buildJdkHttpClient(platform, proxy, Duration.ofSeconds(5));
        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(Math.min(30, config.effectiveTimeoutSeconds())))
                .header("Accept", "application/json")
                .GET();

        String apiKey = GatewayClientFactory.decryptApiKey(platform);
        if (StringUtils.isNotBlank(apiKey)) {
            reqBuilder.header("Authorization", "Bearer " + apiKey);
        }
        Map<String, String> yamlHeaders = adiProperties != null && adiProperties.getPlatformHeaders() != null
                ? adiProperties.getPlatformHeaders().get(platform.getName())
                : null;
        Map<String, String> headers = TraceContext.headers(
                GatewayClientFactory.resolveCustomHeaders(platform, yamlHeaders));
        headers.forEach(reqBuilder::header);

        return client.send(reqBuilder.build(), HttpResponse.BodyHandlers.ofString());
    }

    List<RemoteModelEntry> parseRemoteModels(String responseBody) {
        if (StringUtils.isBlank(responseBody)) {
            return List.of();
        }
        try {
            JsonNode root = SNAKE_MAPPER.readTree(responseBody);
            JsonNode data = root.path("data");
            if (!data.isArray()) {
                return List.of();
            }
            List<RemoteModelEntry> result = new ArrayList<>();
            for (JsonNode item : data) {
                String id = StringUtils.trimToEmpty(item.path("id").asText(""));
                if (id.isEmpty()) {
                    continue;
                }
                String rawType = item.hasNonNull("model_type")
                        ? item.path("model_type").asText("")
                        : item.path("type").asText("");
                String normalizedType = normalizeModelType(rawType);
                if (normalizedType == null) {
                    continue;
                }
                String title = StringUtils.defaultIfBlank(
                        StringUtils.trimToEmpty(item.path("display_name").asText("")), id);

                ModelCapabilities capabilities;
                JsonNode capsNode = item.get("capabilities");
                if (capsNode != null && capsNode.isObject() && !capsNode.isEmpty()) {
                    capabilities = SNAKE_MAPPER.treeToValue(capsNode, ModelCapabilities.class);
                    if (capabilities == null) {
                        capabilities = ModelCapabilities.defaultsForType(normalizedType);
                    }
                    capabilities.normalizedAndValidated();
                } else {
                    capabilities = ModelCapabilities.defaultsForType(normalizedType);
                }

                ObjectNode spec = SNAKE_MAPPER.createObjectNode();
                JsonNode specNode = item.get("spec");
                if (specNode instanceof ObjectNode obj) {
                    spec = obj.deepCopy();
                }
                result.add(new RemoteModelEntry(id, title, normalizedType, capabilities, spec));
            }
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("Invalid gateway /models payload: " + e.getMessage(), e);
        }
    }

    static String normalizeModelType(String rawType) {
        if (StringUtils.isBlank(rawType)) {
            return ZhiMeshConstant.ModelType.CHAT;
        }
        return switch (rawType.strip().toLowerCase(Locale.ROOT)) {
            case "chat", "text", "vision" -> ZhiMeshConstant.ModelType.CHAT;
            case "embedding" -> ZhiMeshConstant.ModelType.EMBEDDING;
            case "rerank" -> ZhiMeshConstant.ModelType.RERANK;
            case "image", "image_gen" -> ZhiMeshConstant.ModelType.IMAGE_GEN;
            default -> null;
        };
    }

    /**
     * Applies gateway capability updates while preserving an administrator's previously chosen
     * {@code thinking.defaultEffort} if it remains valid under the new thinking mode/efforts.
     */
    static ModelCapabilities mergeCapabilitiesPreservingAdminDefaultEffort(ModelCapabilities existing,
                                                                           ModelCapabilities incoming) {
        ModelCapabilities copy;
        try {
            copy = SNAKE_MAPPER.readValue(SNAKE_MAPPER.writeValueAsString(incoming), ModelCapabilities.class);
        } catch (Exception e) {
            copy = incoming;
        }
        if (existing == null || existing.getThinking() == null || copy.getThinking() == null) {
            return copy.normalizedAndValidated();
        }
        String adminDefault = existing.getThinking().getDefaultEffort();
        ModelCapabilities.ThinkingCapability targetThinking = copy.getThinking();
        if (StringUtils.isNotBlank(adminDefault)) {
            if (targetThinking.getMode() == ThinkingMode.OPTIONAL
                    && (ReasoningEffort.NONE.code().equals(adminDefault)
                    || targetThinking.getSupportedEfforts().contains(adminDefault))) {
                targetThinking.setDefaultEffort(adminDefault);
            } else if (targetThinking.getMode() == ThinkingMode.ALWAYS_ON
                    && targetThinking.getSupportedEfforts().contains(adminDefault)) {
                targetThinking.setDefaultEffort(adminDefault);
            }
        }
        return copy.normalizedAndValidated();
    }

    record RemoteModelEntry(String name,
                            String title,
                            String type,
                            ModelCapabilities capabilities,
                            ObjectNode spec) {
    }
}
