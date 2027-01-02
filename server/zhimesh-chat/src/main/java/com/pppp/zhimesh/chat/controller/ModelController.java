package com.pppp.zhimesh.chat.controller;

import com.pppp.zhimesh.common.platform.helper.ImageModelContext;
import com.pppp.zhimesh.common.platform.languagemodel.data.ImageModelInfo;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMModelInfo;
import com.pppp.zhimesh.common.platform.languagemodel.data.ModelInfo;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.dto.ModelPlatformDto;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.service.AiModelService;
import com.pppp.zhimesh.platform.service.ModelHealthService;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.annotation.Resource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/model")
public class ModelController {

    @Resource
    private ModelPlatformService modelPlatformService;

    @Resource
    private AiModelService aiModelService;

    @Resource
    private ModelHealthService healthService;

    @Operation(summary = "支持的聊天模型列表 | Supported Chat Model List")
    @GetMapping(value = "/llms")
    public List<LLMModelInfo> llms() {
        Map<Long, ModelPlatform> enabledPlatforms = enabledPlatformMap();
        return aiModelService.listEnabledByType(ZhiMeshConstant.ModelType.CHAT).stream().map(aiModel -> {
            LLMModelInfo modelInfo = new LLMModelInfo();
            populateBaseInfo(modelInfo, aiModel, enabledPlatforms.get(aiModel.getPlatformId()));
            ModelHealthService.HealthCheckResult health = healthService.getResult(
                    modelInfo.getModelPlatform(), aiModel.getName());
            modelInfo.setHealthStatus(health.getStatus().name());
            modelInfo.setHealthReason(health.getFailReason());
            return modelInfo;
        }).toList();
    }

    @Operation(summary = "支持的生图模型列表 | Supported Image Generation Model List")
    @GetMapping(value = "/imageModels")
    public List<ImageModelInfo> imageModels() {
        Map<Long, ModelPlatform> enabledPlatforms = enabledPlatformMap();
        return ImageModelContext.LLM_SERVICES.stream()
                .filter(item -> Boolean.TRUE.equals(item.getAiModel().getIsEnable())
                        && enabledPlatforms.containsKey(item.getAiModel().getPlatformId()))
                .map(item -> {
                    AiModel aiModel = item.getAiModel();
                    ImageModelInfo modelInfo = new ImageModelInfo();
                    populateBaseInfo(modelInfo, aiModel, enabledPlatforms.get(aiModel.getPlatformId()));
                    return modelInfo;
                }).toList();
    }

    @Operation(summary = "可用的重排模型列表 | Enabled Rerank Model List")
    @GetMapping(value = "/rerankModels")
    public List<ModelInfo> rerankModels() {
        Map<Long, ModelPlatform> enabledPlatforms = enabledPlatformMap();
        return aiModelService.listEnabledByType(ZhiMeshConstant.ModelType.RERANK).stream().map(aiModel -> {
            ModelInfo modelInfo = new ModelInfo();
            populateBaseInfo(modelInfo, aiModel, enabledPlatforms.get(aiModel.getPlatformId()));
            return modelInfo;
        }).toList();
    }

    @Operation(summary = "模型网关通道列表 | Model Gateway Channel List")
    @GetMapping(value = "/platforms")
    public List<ModelPlatformDto> platforms() {
        return modelPlatformService.listEnabled().stream()
                .map(ModelPlatformDto::fromEntity)
                .toList();
    }

    private void populateBaseInfo(ModelInfo modelInfo, AiModel aiModel, ModelPlatform platform) {
        modelInfo.setModelId(aiModel.getId());
        modelInfo.setPlatformId(aiModel.getPlatformId());
        modelInfo.setModelName(aiModel.getName());
        modelInfo.setModelTitle(aiModel.getTitle());
        modelInfo.setModelPlatform(platform != null ? platform.getName() : aiModel.getPlatform());
        modelInfo.setEnable(aiModel.getIsEnable());
        modelInfo.setType(aiModel.getType());
        modelInfo.setIsFree(aiModel.getIsFree());
        modelInfo.setSortOrder(aiModel.getSortOrder());
        modelInfo.setCapabilities(aiModel.getEffectiveCapabilities());
        modelInfo.setSpec(aiModel.getSpec());
        applyPlatformMetadata(modelInfo, platform);
    }

    private Map<Long, ModelPlatform> enabledPlatformMap() {
        return modelPlatformService.listEnabled().stream()
                .collect(Collectors.toMap(ModelPlatform::getId, Function.identity(), (first, ignored) -> first));
    }

    private static void applyPlatformMetadata(ModelInfo modelInfo, ModelPlatform platform) {
        if (platform == null) {
            return;
        }
        modelInfo.setPlatformTitle(platform.getTitle());
        try {
            URI baseUri = new URI(platform.getBaseUrl());
            String scheme = baseUri.getScheme();
            String host = baseUri.getHost();
            if (host == null || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                return;
            }
            modelInfo.setPlatformHost(host);
            modelInfo.setPlatformIconUrl(new URI(
                    scheme, null, host, baseUri.getPort(), "/favicon.ico", null, null).toASCIIString());
        } catch (NullPointerException | URISyntaxException ignored) {
            // A missing or non-HTTP base URL simply falls back to the frontend's platform monogram.
        }
    }
}
