package com.pppp.zhimesh.platform.languagemodel;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.model.DefaultModelScene;
import com.pppp.zhimesh.platform.service.ModelCatalogRefreshHook;
import com.pppp.zhimesh.platform.service.ModelHealthService;
import com.pppp.zhimesh.platform.service.SysConfigService;
import com.pppp.zhimesh.platform.util.LocalCache;
import com.pppp.zhimesh.platform.util.SpringUtil;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Shared synchronous chat-model registry populated on {@link ModelCatalogRefreshHook}
 * in every service process ({@code core}, {@code knowledge}, {@code indexing-worker}).
 *
 * <p>All remote models route uniformly through OpenAI-compatible / ArgusGate gateway
 * channels without vendor-specific branching. Default selection prefers explicit
 * {@code adi_sys_config.default_models} before falling back by {@code sort_order, id}.</p>
 */
@Slf4j
@Component
public class SyncChatModelRegistry implements ModelCatalogRefreshHook {

    protected static volatile List<SyncChatModelHandle> HANDLES = List.of();
    private static volatile ModelHealthService healthService;

    @Resource
    private ZhiMeshProperties adiProperties;

    @Override
    public synchronized void onModelsLoaded(List<AiModel> enabledModels,
                                            Map<String, ModelPlatform> platformsByName,
                                            InetSocketAddress proxyAddress) {
        Map<Long, ModelPlatform> platformsById = platformsByName.values().stream()
                .collect(Collectors.toMap(ModelPlatform::getId, Function.identity(), (first, other) -> first));
        Map<String, Map<String, String>> platformHeaders =
                adiProperties == null ? null : adiProperties.getPlatformHeaders();

        Map<Long, SyncChatModelHandle> resolved = new LinkedHashMap<>();
        for (AiModel model : enabledModels) {
            if (!ZhiMeshConstant.ModelType.CHAT.equals(model.getType())) {
                continue;
            }
            ModelPlatform platform = model.getPlatformId() != null
                    ? platformsById.get(model.getPlatformId())
                    : platformsByName.get(model.getPlatform());
            if (platform == null || !Boolean.TRUE.equals(platform.getIsEnable())) {
                continue;
            }
            model.setPlatform(platform.getName());
            Map<String, String> headers = platformHeaders == null ? null : platformHeaders.get(platform.getName());
            resolved.put(model.getId(), new SyncChatModelHandle(model, platform, proxyAddress, headers));
        }
        HANDLES = List.copyOf(resolved.values());
        LocalCache.MODEL_ID_TO_OBJ = enabledModels.stream().collect(Collectors.toMap(
                AiModel::getId, Function.identity(), (first, other) -> first, ConcurrentHashMap::new));
    }

    private static ModelHealthService getHealthService() {
        if (healthService == null) {
            synchronized (SyncChatModelRegistry.class) {
                if (healthService == null) {
                    healthService = SpringUtil.getBean(ModelHealthService.class);
                }
            }
        }
        return healthService;
    }

    public static synchronized void replaceAll(List<SyncChatModelHandle> handles) {
        HANDLES = handles == null ? List.of() : List.copyOf(handles);
    }

    public static synchronized void addHandle(SyncChatModelHandle handle) {
        List<SyncChatModelHandle> updated = new ArrayList<>(HANDLES);
        updated.add(handle);
        HANDLES = List.copyOf(updated);
    }

    public static List<SyncChatModelHandle> getAllHandles() {
        return HANDLES;
    }

    public static SyncChatModelHandle getHandleOrDefault(String platform, String modelName) {
        return getHandleByPlatformAndModel(platform, modelName, true);
    }

    public static SyncChatModelHandle getHandleById(Long modelId, boolean useDefault) {
        SyncChatModelHandle handle = HANDLES.stream()
                .filter(item -> item.getAiModel().getId().equals(modelId))
                .findFirst()
                .orElse(null);
        if (handle != null && !useDefault) {
            return handle;
        }
        ModelHealthService health = getHealthService();
        if (handle != null && health.isHealthy(handle.getPlatform().getName(), handle.getAiModel().getName())) {
            return handle;
        }
        if (useDefault) {
            Optional<SyncChatModelHandle> fallback = getDefaultHandle(DefaultModelScene.KB_INGEST);
            if (fallback.isPresent()) {
                log.warn("^^^^^ modelId:{} not found or unhealthy, using fallback model {} ^^^^^",
                        modelId, fallback.get().getAiModel().getName());
                return fallback.get();
            }
            log.error("^^^^^ No available models, please check platform and model configuration ^^^^^");
            throw new BaseException(ErrorEnum.A_ENABLE_MODEL_NOT_FOUND);
        }
        return null;
    }

    public static SyncChatModelHandle getHandleByPlatformAndModel(String platform, String modelName, boolean useDefault) {
        ModelHealthService health = getHealthService();
        SyncChatModelHandle handle = HANDLES.stream()
                .filter(item -> (StringUtils.isBlank(platform) || item.getPlatform().getName().equals(platform))
                        && item.getAiModel().getName().equalsIgnoreCase(modelName)
                        && health.isHealthy(item.getPlatform().getName(), item.getAiModel().getName()))
                .findFirst()
                .orElse(null);
        if (handle == null && useDefault) {
            Optional<SyncChatModelHandle> fallback = getDefaultHandle(DefaultModelScene.KB_INGEST);
            if (fallback.isPresent()) {
                log.warn("^^^^^ {} not found or unhealthy, using fallback model {} ^^^^^",
                        modelName, fallback.get().getAiModel().getName());
                return fallback.get();
            }
            log.error("^^^^^ No available models, please check platform and model configuration ^^^^^");
            throw new BaseException(ErrorEnum.A_ENABLE_MODEL_NOT_FOUND);
        }
        return handle;
    }

    public static Optional<SyncChatModelHandle> getDefaultHandle(DefaultModelScene scene) {
        ModelHealthService health = getHealthService();
        Long configuredId = SysConfigService.getDefaultModels().modelIdFor(scene);
        if (configuredId != null && configuredId > 0) {
            Optional<SyncChatModelHandle> configured = HANDLES.stream()
                    .filter(h -> configuredId.equals(h.getAiModel().getId())
                            && Boolean.TRUE.equals(h.getAiModel().getIsEnable())
                            && health.isHealthy(h.getPlatform().getName(), h.getAiModel().getName()))
                    .findFirst();
            if (configured.isPresent()) {
                return configured;
            }
            log.warn("Configured default model id={} for scene={} is unavailable or unhealthy; falling back by sort_order",
                    configuredId, scene);
        }
        return getFirstHealthyInOrder(health);
    }

    public static Optional<SyncChatModelHandle> getFirstEnableAndFree() {
        return getDefaultHandle(DefaultModelScene.CHAT);
    }

    private static Optional<SyncChatModelHandle> getFirstHealthyInOrder(ModelHealthService health) {
        for (SyncChatModelHandle handle : HANDLES) {
            AiModel aiModel = handle.getAiModel();
            if (Boolean.TRUE.equals(aiModel.getIsEnable())
                    && health.isHealthy(handle.getPlatform().getName(), aiModel.getName())) {
                return Optional.of(handle);
            }
        }
        return Optional.empty();
    }
}
