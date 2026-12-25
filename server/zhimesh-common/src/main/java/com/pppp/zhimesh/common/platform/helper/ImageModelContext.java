package com.pppp.zhimesh.common.platform.helper;

import com.pppp.zhimesh.common.platform.languagemodel.AbstractImageModelService;
import lombok.extern.slf4j.Slf4j;

import java.util.List;

/**
 * image model service上下文类（策略模式）
 * Image model service context class (Strategy pattern)
 */
@Slf4j
public class ImageModelContext {

    /**
     * AI图片模型
     * AI image model services
     */
    public static volatile List<AbstractImageModelService> LLM_SERVICES = List.of();

    private ImageModelContext() {
    }

    public static void replaceAll(List<AbstractImageModelService> services) {
        LLM_SERVICES = List.copyOf(services);
    }

    public static AbstractImageModelService getFirstModelService(String platform) {
        return LLM_SERVICES.stream()
                .filter(item -> item.getAiModel().getPlatform().equalsIgnoreCase(platform) && Boolean.TRUE.equals(item.getAiModel().getIsEnable()))
                .findFirst().orElse(null);
    }

    public static AbstractImageModelService getOrDefault(String modelName) {
        return getBy(modelName, true);
    }

    public static AbstractImageModelService getBy(String modelName, boolean useDefault) {
        AbstractImageModelService service = LLM_SERVICES.stream().filter(item -> item.getAiModel().getName().equalsIgnoreCase(modelName)).findFirst().orElse(null);
        if (null == service && useDefault) {
            log.warn("︿︿︿ Can not find {}, fallback to first enabled image model ︿︿︿", modelName);
            return LLM_SERVICES.stream()
                    .filter(item -> Boolean.TRUE.equals(item.getAiModel().getIsEnable()))
                    .findFirst().orElse(null);
        }
        return service;
    }
}
