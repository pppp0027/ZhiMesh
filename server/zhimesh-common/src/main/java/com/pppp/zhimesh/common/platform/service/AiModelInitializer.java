package com.pppp.zhimesh.common.platform.service;

import com.pppp.zhimesh.common.chat.searchengine.GoogleSearchEngineService;
import com.pppp.zhimesh.common.chat.searchengine.SearchEngineServiceContext;
import com.pppp.zhimesh.common.chat.vo.GoogleSetting;
import com.pppp.zhimesh.common.platform.helper.ImageModelContext;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractImageModelService;
import com.pppp.zhimesh.common.platform.languagemodel.GatewayImageService;
import com.pppp.zhimesh.common.platform.llm.AbstractLLMService;
import com.pppp.zhimesh.common.platform.llm.GatewayLlmService;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.service.ModelCatalogRefreshHook;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.platform.util.LocalCache;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.ModelType.CHAT;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.ModelType.IMAGE_GEN;
import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.SysConfigKey.GOOGLE_SETTING;

@Slf4j
@Service
public class AiModelInitializer implements ModelCatalogRefreshHook {

    @Resource
    private ZhiMeshProperties adiProperties;

    @Resource
    private ModelPlatformService modelPlatformService;

    private InetSocketAddress proxyAddress;

    private List<AiModel> all = List.of();
    private Map<String, ModelPlatform> platforms;
    private final Map<Long, AbstractLLMService> chat = new LinkedHashMap<>();
    private final List<AbstractImageModelService> images = new ArrayList<>();

    @Override
    public synchronized void onModelsLoaded(List<AiModel> enabledModels,
                                            Map<String, ModelPlatform> nameToPlatform,
                                            InetSocketAddress resolvedProxy) {
        if (enabledModels.equals(all) && nameToPlatform.equals(platforms)) {
            return;
        }
        platforms = null;
        all = enabledModels;
        chat.clear();
        images.clear();
        proxyAddress = resolvedProxy;

        Map<Long, ModelPlatform> byId = nameToPlatform.values().stream()
                .collect(Collectors.toMap(ModelPlatform::getId, Function.identity(), (first, other) -> first));

        for (AiModel model : enabledModels) {
            ModelPlatform platform = model.getPlatformId() != null
                    ? byId.get(model.getPlatformId())
                    : nameToPlatform.get(model.getPlatform());
            if (platform == null || !Boolean.TRUE.equals(platform.getIsEnable())) {
                continue;
            }
            model.setPlatform(platform.getName());
            Map<String, String> headers = headerConfigOf(platform.getName());
            if (CHAT.equals(model.getType())) {
                AbstractLLMService llm = new GatewayLlmService(model, platform)
                        .setCustomHeaders(headers)
                        .setProxyAddress(proxyAddress);
                chat.put(model.getId(), llm);
            } else if (IMAGE_GEN.equals(model.getType())) {
                AbstractImageModelService imageSvc = new GatewayImageService(model, platform)
                        .setCustomHeaders(headers)
                        .setProxyAddress(proxyAddress);
                images.add(imageSvc);
            }
        }

        initGoogleSearchEngine();
        LLMContext.replaceAll(List.copyOf(chat.values()));
        ImageModelContext.replaceAll(images);
        LocalCache.MODEL_ID_TO_OBJ = enabledModels.stream().collect(Collectors.toMap(
                AiModel::getId, Function.identity(), (first, other) -> first, ConcurrentHashMap::new));
        platforms = nameToPlatform;
    }

    public synchronized void init(List<AiModel> allModels) {
        Map<Long, ModelPlatform> enabledById = modelPlatformService.listEnabled().stream()
                .collect(Collectors.toMap(ModelPlatform::getId, Function.identity(), (first, other) -> first));
        Map<String, ModelPlatform> enabledByName = enabledById.values().stream()
                .collect(Collectors.toMap(ModelPlatform::getName, Function.identity(), (first, other) -> first));
        List<AiModel> enabled = allModels.stream()
                .filter(model -> Boolean.TRUE.equals(model.getIsEnable())
                        && model.getPlatformId() != null
                        && enabledById.containsKey(model.getPlatformId()))
                .peek(model -> model.setPlatform(enabledById.get(model.getPlatformId()).getName()))
                .toList();
        ZhiMeshProperties.Proxy proxy = adiProperties.getProxy();
        InetSocketAddress resolvedProxy = null;
        if (proxy != null && proxy.isEnable() && StringUtils.isNotBlank(proxy.getHost()) && proxy.getHttpPort() > 0) {
            resolvedProxy = new InetSocketAddress(proxy.getHost(), proxy.getHttpPort());
        }
        onModelsLoaded(enabled, enabledByName, resolvedProxy);
    }

    private Map<String, String> headerConfigOf(String platformName) {
        Map<String, Map<String, String>> platformHeaders =
                adiProperties == null ? null : adiProperties.getPlatformHeaders();
        return platformHeaders == null ? null : platformHeaders.get(platformName);
    }

    private void initGoogleSearchEngine() {
        GoogleSetting setting = JsonUtil.fromJson(LocalCache.CONFIGS.get(GOOGLE_SETTING), GoogleSetting.class);
        if (setting == null || StringUtils.isAnyBlank(setting.getKey(), setting.getCx())) {
            log.info("Google Custom Search is not configured, skipping initialization");
            return;
        }
        SearchEngineServiceContext.addWebSearcher(ZhiMeshConstant.SearchEngineName.GOOGLE, new GoogleSearchEngineService(proxyAddress));
    }
}
