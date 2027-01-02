package com.pppp.zhimesh.common.platform.helper;

import com.pppp.zhimesh.common.platform.languagemodel.AbstractImageModelService;
import com.pppp.zhimesh.platform.model.DefaultModelScene;
import com.pppp.zhimesh.platform.service.SysConfigService;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.List;

/**
 * Runtime image_gen model service context.
 */
@Slf4j
public class ImageModelContext {

    public static volatile List<AbstractImageModelService> LLM_SERVICES = List.of();

    private ImageModelContext() {
    }

    public static void replaceAll(List<AbstractImageModelService> services) {
        LLM_SERVICES = List.copyOf(services);
    }

    public static AbstractImageModelService getOrDefault(String modelName) {
        return getBy(modelName, true);
    }

    public static AbstractImageModelService getBy(String modelName, boolean useDefault) {
        AbstractImageModelService service = null;
        if (StringUtils.isNotBlank(modelName)) {
            service = LLM_SERVICES.stream()
                    .filter(item -> item.getAiModel().getName().equalsIgnoreCase(modelName))
                    .findFirst()
                    .orElse(null);
        }
        if (null == service && useDefault) {
            Long configuredId = SysConfigService.getDefaultModels().modelIdFor(DefaultModelScene.IMAGE_GEN);
            if (configuredId != null && configuredId > 0) {
                service = LLM_SERVICES.stream()
                        .filter(item -> configuredId.equals(item.getAiModel().getId())
                                && Boolean.TRUE.equals(item.getAiModel().getIsEnable()))
                        .findFirst()
                        .orElse(null);
                if (service != null) {
                    return service;
                }
            }
            log.warn("︿︿︿ Can not find image_gen model {}, fallback to first enabled image_gen model ︿︿︿", modelName);
            return LLM_SERVICES.stream()
                    .filter(item -> Boolean.TRUE.equals(item.getAiModel().getIsEnable()))
                    .findFirst()
                    .orElse(null);
        }
        return service;
    }
}
