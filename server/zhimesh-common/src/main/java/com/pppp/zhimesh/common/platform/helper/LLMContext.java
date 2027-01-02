package com.pppp.zhimesh.common.platform.helper;

import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.model.DefaultModelScene;
import com.pppp.zhimesh.platform.service.ModelHealthService;
import com.pppp.zhimesh.platform.service.SysConfigService;
import com.pppp.zhimesh.platform.util.SpringUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Runtime chat-model service context. Resolves explicitly selected models, or falls back
 * via {@code adi_sys_config.default_models} first and then sorted enabled/healthy models
 * ({@code sort_order ASC, id ASC}).
 */
@Slf4j
public class LLMContext {

    /** Immutable snapshot replaced atomically so request threads never observe a clear/add gap. */
    protected static volatile List<AbstractLLMService> LLM_SERVICES = List.of();

    private static volatile ModelHealthService healthService;

    private LLMContext() {
    }

    private static ModelHealthService getHealthService() {
        if (healthService == null) {
            synchronized (LLMContext.class) {
                if (healthService == null) {
                    healthService = SpringUtil.getBean(ModelHealthService.class);
                }
            }
        }
        return healthService;
    }

    public static synchronized void replaceAll(List<AbstractLLMService> services) {
        LLM_SERVICES = List.copyOf(services);
    }

    public static synchronized void addLLMService(AbstractLLMService llmService) {
        List<AbstractLLMService> updated = new ArrayList<>(LLM_SERVICES);
        updated.add(llmService);
        LLM_SERVICES = List.copyOf(updated);
    }

    public static synchronized void clearByPlatform(String modelPlatform, String modelType) {
        replaceByPlatform(modelPlatform, modelType, List.of());
    }

    public static synchronized void replaceByPlatform(String modelPlatform, String modelType,
                                                      List<AbstractLLMService> replacements) {
        List<AbstractLLMService> updated = LLM_SERVICES.stream()
                .filter(item -> !(platformNameOf(item).equalsIgnoreCase(modelPlatform)
                        && StringUtils.equalsIgnoreCase(item.getAiModel().getType(), modelType)))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        updated.addAll(replacements);
        LLM_SERVICES = List.copyOf(updated);
        log.info("Replaced runtime LLM snapshot for platform:{}, type:{}, count:{}",
                modelPlatform, modelType, replacements.size());
    }

    public static synchronized void remove(String platform, String modelName) {
        List<AbstractLLMService> updated = LLM_SERVICES.stream()
                .filter(item -> !(platformNameOf(item).equals(platform)
                        && item.getAiModel().getName().equalsIgnoreCase(modelName)))
                .toList();
        LLM_SERVICES = List.copyOf(updated);
    }

    public static AiModel getAiModel(String platform, String modelName) {
        return LLM_SERVICES.stream()
                .filter(item -> (StringUtils.isBlank(platform) || platformNameOf(item).equals(platform))
                        && item.getAiModel().getName().equalsIgnoreCase(modelName))
                .findFirst()
                .map(AbstractLLMService::getAiModel)
                .orElse(null);
    }

    public static List<AbstractLLMService> getAllServices() {
        return LLM_SERVICES;
    }

    public static AbstractLLMService getServiceOrDefault(String platform, String modelName) {
        return getServiceByPlatformAndModel(platform, modelName, true);
    }

    public static AbstractLLMService getServiceById(Long modelId, boolean useDefault) {
        AbstractLLMService service = LLM_SERVICES.stream()
                .filter(item -> item.getAiModel().getId().equals(modelId))
                .findFirst()
                .orElse(null);
        // A caller that explicitly selected a model ID must be allowed to make a recovery attempt.
        if (service != null && !useDefault) {
            return service;
        }
        ModelHealthService health = getHealthService();
        if (service != null && health.isHealthy(platformNameOf(service), service.getAiModel().getName())) {
            return service;
        }
        if (useDefault) {
            Optional<AbstractLLMService> fallback = getDefaultService(DefaultModelScene.CHAT);
            if (fallback.isPresent()) {
                log.warn("^^^^^ modelId:{} not found or unhealthy, using fallback model {} ^^^^^",
                        modelId, fallback.get().getAiModel().getName());
                return fallback.get();
            }
            log.error("^^^^^ No available models, please check gateway channel and model configuration ^^^^^");
            throw new BaseException(ErrorEnum.A_ENABLE_MODEL_NOT_FOUND);
        }
        return null;
    }

    public static AbstractLLMService getServiceByPlatformAndModel(String platform, String modelName, boolean useDefault) {
        ModelHealthService health = getHealthService();
        AbstractLLMService service = LLM_SERVICES.stream()
                .filter(item -> (StringUtils.isBlank(platform) || platformNameOf(item).equals(platform))
                        && item.getAiModel().getName().equalsIgnoreCase(modelName)
                        && health.isHealthy(platformNameOf(item), item.getAiModel().getName()))
                .findFirst()
                .orElse(null);
        if (null == service && useDefault) {
            Optional<AbstractLLMService> fallback = getDefaultService(DefaultModelScene.CHAT);
            if (fallback.isPresent()) {
                log.warn("^^^^^ {} not found or unhealthy, using fallback model {} ^^^^^",
                        modelName, fallback.get().getAiModel().getName());
                return fallback.get();
            }
            log.error("^^^^^ No available models, please check gateway channel and model configuration ^^^^^");
            throw new BaseException(ErrorEnum.A_ENABLE_MODEL_NOT_FOUND);
        }
        return service;
    }

    public static Optional<AbstractLLMService> getDefaultService(DefaultModelScene scene) {
        ModelHealthService health = getHealthService();
        Long configuredId = SysConfigService.getDefaultModels().modelIdFor(scene);
        if (configuredId != null && configuredId > 0) {
            Optional<AbstractLLMService> configured = LLM_SERVICES.stream()
                    .filter(s -> configuredId.equals(s.getAiModel().getId())
                            && Boolean.TRUE.equals(s.getAiModel().getIsEnable())
                            && health.isHealthy(platformNameOf(s), s.getAiModel().getName()))
                    .findFirst();
            if (configured.isPresent()) {
                return configured;
            }
            log.warn("Configured default model id={} for scene={} is unavailable or unhealthy; falling back by sort_order",
                    configuredId, scene);
        }
        return getFirstHealthyInOrder(health);
    }

    public static Optional<AbstractLLMService> getFirstEnableAndFree() {
        return getDefaultService(DefaultModelScene.CHAT);
    }

    private static Optional<AbstractLLMService> getFirstHealthyInOrder(ModelHealthService health) {
        for (AbstractLLMService service : LLM_SERVICES) {
            AiModel aiModel = service.getAiModel();
            if (Boolean.TRUE.equals(aiModel.getIsEnable())
                    && health.isHealthy(platformNameOf(service), aiModel.getName())) {
                return Optional.of(service);
            }
        }
        return Optional.empty();
    }

    private static String platformNameOf(AbstractLLMService service) {
        if (service.getPlatform() != null && StringUtils.isNotBlank(service.getPlatform().getName())) {
            return service.getPlatform().getName();
        }
        return StringUtils.defaultString(service.getAiModel().getPlatform());
    }
}
