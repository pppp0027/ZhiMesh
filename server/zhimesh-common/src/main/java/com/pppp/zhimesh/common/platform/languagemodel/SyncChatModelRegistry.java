package com.pppp.zhimesh.common.platform.languagemodel;

import com.pppp.zhimesh.common.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.service.ModelCatalogRefreshHook;
import com.pppp.zhimesh.common.platform.service.ModelHealthService;
import com.pppp.zhimesh.common.platform.util.LocalCache;
import com.pppp.zhimesh.common.platform.util.SpringUtil;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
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

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.ModelType.TEXT;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.ModelType.VISION;

/**
 * Shared synchronous chat-model registry populated on {@link ModelCatalogRefreshHook}
 * in every service process ({@code core}, {@code knowledge}, {@code indexing-worker}).
 *
 * <p>Mirrors {@code LLMContext} lookup semantics (health filtering and free-model
 * fallback) while remaining completely independent of core's streaming/tool-loop
 * {@code AbstractLLMService}.</p>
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
        Map<Long, SyncChatModelHandle> resolved = new LinkedHashMap<>();
        registerForType(resolved, enabledModels, platformsByName, TEXT, proxyAddress);
        registerForType(resolved, enabledModels, platformsByName, VISION, proxyAddress);
        HANDLES = List.copyOf(resolved.values());
        LocalCache.MODEL_ID_TO_OBJ = enabledModels.stream().collect(Collectors.toMap(
                AiModel::getId, Function.identity(), (first, other) -> first, ConcurrentHashMap::new));
    }

    private void registerForType(Map<Long, SyncChatModelHandle> target,
                                 List<AiModel> enabledModels,
                                 Map<String, ModelPlatform> platformsByName,
                                 String modelType,
                                 InetSocketAddress proxyAddress) {
        Map<String, Map<String, String>> platformHeaders =
                adiProperties == null ? null : adiProperties.getPlatformHeaders();
        // OpenAI-compatible platforms first, matching AiModelInitializer order
        for (ModelPlatform platform : platformsByName.values()) {
            if (Boolean.TRUE.equals(platform.getIsOpenaiApiCompatible())) {
                Map<String, String> headers = platformHeaders == null ? null : platformHeaders.get(platform.getName());
                registerPlatform(target, enabledModels, platform, modelType, proxyAddress, headers);
            }
        }
        registerNamedPlatform(target, enabledModels, platformsByName, ZhiMeshConstant.ModelPlatform.DEEPSEEK, modelType, proxyAddress);
        registerNamedPlatform(target, enabledModels, platformsByName, ZhiMeshConstant.ModelPlatform.OPENAI, modelType, proxyAddress);
        registerNamedPlatform(target, enabledModels, platformsByName, ZhiMeshConstant.ModelPlatform.DASHSCOPE, modelType, proxyAddress);
        registerNamedPlatform(target, enabledModels, platformsByName, ZhiMeshConstant.ModelPlatform.OLLAMA, modelType, null);
        registerNamedPlatform(target, enabledModels, platformsByName, ZhiMeshConstant.ModelPlatform.SILICONFLOW, modelType, null);
    }

    private void registerNamedPlatform(Map<Long, SyncChatModelHandle> target,
                                       List<AiModel> enabledModels,
                                       Map<String, ModelPlatform> platformsByName,
                                       String platformName,
                                       String modelType,
                                       InetSocketAddress proxyAddress) {
        ModelPlatform platform = platformsByName.get(platformName);
        if (platform == null) {
            return;
        }
        registerPlatform(target, enabledModels, platform, modelType, proxyAddress, null);
    }

    private void registerPlatform(Map<Long, SyncChatModelHandle> target,
                                  List<AiModel> enabledModels,
                                  ModelPlatform platform,
                                  String modelType,
                                  InetSocketAddress proxyAddress,
                                  Map<String, String> customHeaders) {
        for (AiModel model : enabledModels) {
            if (modelType.equals(model.getType()) && platform.getName().equals(model.getPlatform())) {
                target.put(model.getId(), new SyncChatModelHandle(model, platform, proxyAddress, customHeaders));
            }
        }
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
            Optional<SyncChatModelHandle> fallback = getFirstEnableAndFree();
            if (fallback.isPresent()) {
                log.warn("^^^^^ modelId:{} not found or unhealthy, using the first available model {} ^^^^^",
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
            Optional<SyncChatModelHandle> fallback = getFirstEnableAndFree();
            if (fallback.isPresent()) {
                log.warn("^^^^^ {} not found or unhealthy, using the first available free model {} ^^^^^",
                        modelName, fallback.get().getAiModel().getName());
                return fallback.get();
            }
            log.error("^^^^^ No available models, please check platform and model configuration ^^^^^");
            throw new BaseException(ErrorEnum.A_ENABLE_MODEL_NOT_FOUND);
        }
        return handle;
    }

    public static Optional<SyncChatModelHandle> getFirstEnableAndFree() {
        ModelHealthService health = getHealthService();
        SyncChatModelHandle freeObj = null;
        SyncChatModelHandle enableObj = null;
        for (SyncChatModelHandle handle : HANDLES) {
            AiModel aiModel = handle.getAiModel();
            if (Boolean.TRUE.equals(aiModel.getIsEnable())
                    && health.isHealthy(handle.getPlatform().getName(), aiModel.getName())) {
                if (Boolean.TRUE.equals(aiModel.getIsFree())) {
                    freeObj = handle;
                    break;
                } else if (enableObj == null) {
                    enableObj = handle;
                }
            }
        }
        if (freeObj != null) {
            return Optional.of(freeObj);
        }
        return Optional.ofNullable(enableObj);
    }
}
