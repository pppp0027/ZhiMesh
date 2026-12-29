package com.pppp.zhimesh.common.platform.service;
import com.pppp.zhimesh.platform.service.ModelCatalogRefreshHook;
import com.pppp.zhimesh.platform.service.ModelPlatformService;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractAsrModelService;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractImageModelService;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractTtsModelService;
import com.pppp.zhimesh.common.platform.languagemodel.DashScopeAsrService;
import com.pppp.zhimesh.common.platform.languagemodel.DashScopeLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.DashScopeTtsService;
import com.pppp.zhimesh.common.platform.languagemodel.DashScopeWanxService;
import com.pppp.zhimesh.common.platform.languagemodel.DeepSeekLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.OllamaLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.OpenAiAsrService;
import com.pppp.zhimesh.common.platform.languagemodel.OpenAiCompatibleLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.OpenAiImageService;
import com.pppp.zhimesh.common.platform.languagemodel.OpenAiLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.OpenAiTtsService;
import com.pppp.zhimesh.common.platform.languagemodel.SiliconflowAsrService;
import com.pppp.zhimesh.common.platform.languagemodel.SiliconflowImageModelService;
import com.pppp.zhimesh.common.platform.languagemodel.SiliconflowLLMService;
import com.pppp.zhimesh.common.platform.languagemodel.SiliconflowTtsService;

import com.pppp.zhimesh.platform.config.ZhiMeshProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.helper.AsrModelContext;
import com.pppp.zhimesh.common.platform.helper.ImageModelContext;
import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.helper.TtsModelContext;

import com.pppp.zhimesh.common.chat.searchengine.GoogleSearchEngineService;
import com.pppp.zhimesh.common.chat.searchengine.SearchEngineServiceContext;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import com.pppp.zhimesh.platform.util.LocalCache;
import com.pppp.zhimesh.common.chat.vo.GoogleSetting;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.pppp.zhimesh.kernel.constant.ZhiMeshConstant.ModelType.*;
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
    private final Map<String, AbstractAsrModelService> speech = new HashMap<>();
    private final Map<String, AbstractTtsModelService> voices = new HashMap<>();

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
        speech.clear();
        voices.clear();
        proxyAddress = resolvedProxy;
        initLLMServiceList(nameToPlatform, TEXT);
        initLLMServiceList(nameToPlatform, VISION);
        initImageModelServiceList(nameToPlatform);
        initAsrModelServiceList(nameToPlatform);
        initTtsModelServiceList(nameToPlatform);
        LLMContext.replaceAll(List.copyOf(chat.values()));
        ImageModelContext.replaceAll(images);
        AsrModelContext.replaceAll(speech);
        TtsModelContext.replaceAll(voices);
        LocalCache.MODEL_ID_TO_OBJ = enabledModels.stream().collect(Collectors.toMap(
                AiModel::getId, Function.identity(), (first, other) -> first, ConcurrentHashMap::new));
        platforms = nameToPlatform;
    }

    /**
     * 模型及其配置初始化
     *
     * @param allModels
     */
    public synchronized void init(List<AiModel> allModels) {
        Map<String, ModelPlatform> nameToPlatform = modelPlatformService.listAll().stream()
                .collect(Collectors.toMap(ModelPlatform::getName, Function.identity(), (first, other) -> first));
        List<AiModel> enabled = allModels.stream()
                .filter(model -> Boolean.TRUE.equals(model.getIsEnable())
                        && nameToPlatform.containsKey(model.getPlatform()))
                .toList();
        ZhiMeshProperties.Proxy proxy = adiProperties.getProxy();
        InetSocketAddress resolvedProxy = null;
        if (proxy != null && proxy.isEnable() && StringUtils.isNotBlank(proxy.getHost()) && proxy.getHttpPort() > 0) {
            resolvedProxy = new InetSocketAddress(proxy.getHost(), proxy.getHttpPort());
            log.info("Global HTTP proxy configured for platforms that explicitly enable proxy routing");
        } else if (proxy != null && proxy.isEnable()) {
            log.warn("Global HTTP proxy is enabled but host or port is invalid; platforms that require a proxy will fail their health check instead of falling back to direct routing");
        }
        onModelsLoaded(enabled, nameToPlatform, resolvedProxy);
    }

    /**
     * 初始化大语言模型列表
     *
     * @param nameToPlatform 模型平台名称与模型平台详情映射
     * @param modelType      模型类型：text | vision
     */
    private void initLLMServiceList(Map<String, ModelPlatform> nameToPlatform, String modelType) {

// OpenAI API compatible model
        // OpenAi api 兼容模型
        nameToPlatform.values().stream()
                .filter(platform -> Boolean.TRUE.equals(platform.getIsOpenaiApiCompatible()))
                .forEach(platform -> initLLMService(platform.getName(), modelType,
                        model -> new OpenAiCompatibleLLMService(model, platform)
                                .setCustomHeaders(headerConfigOf(platform.getName())).setProxyAddress(proxyAddress)));

        //deepseek
        initLLMService(ZhiMeshConstant.ModelPlatform.DEEPSEEK, modelType, model -> new DeepSeekLLMService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.DEEPSEEK)).setProxyAddress(proxyAddress));

        //openai
        initLLMService(ZhiMeshConstant.ModelPlatform.OPENAI, modelType, model -> new OpenAiLLMService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.OPENAI)).setProxyAddress(proxyAddress));

        //dashscope
        initLLMService(ZhiMeshConstant.ModelPlatform.DASHSCOPE, modelType, model -> new DashScopeLLMService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.DASHSCOPE)).setProxyAddress(proxyAddress));

        //ollama
        initLLMService(ZhiMeshConstant.ModelPlatform.OLLAMA, modelType, model -> new OllamaLLMService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.OLLAMA)));

        // 硅基流动
        initLLMService(ZhiMeshConstant.ModelPlatform.SILICONFLOW, modelType, model -> new SiliconflowLLMService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.SILICONFLOW)));
    }

    /**
     * 读取 zhimesh.platform-headers 中某个平台的自定义请求头配置。
     * Reads the custom-header config of one platform from zhimesh.platform-headers.
     */
    private Map<String, String> headerConfigOf(String platformName) {
        Map<String, Map<String, String>> platformHeaders = adiProperties.getPlatformHeaders();
        return platformHeaders == null ? null : platformHeaders.get(platformName);
    }

    /**
     * 初始化图片服务、搜索服务
     *
     * @param nameToPlatform 模型平台名称与模型平台详情映射
     */
    private void initImageModelServiceList(Map<String, ModelPlatform> nameToPlatform) {

        initImageModelService(ZhiMeshConstant.ModelPlatform.OPENAI, model -> new OpenAiImageService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.OPENAI)).setProxyAddress(proxyAddress));
        initImageModelService(ZhiMeshConstant.ModelPlatform.DASHSCOPE, model -> new DashScopeWanxService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.DASHSCOPE)));
        initImageModelService(ZhiMeshConstant.ModelPlatform.SILICONFLOW, model -> new SiliconflowImageModelService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.SILICONFLOW)));

        initGoogleSearchEngine();
    }

    private void initGoogleSearchEngine() {
        GoogleSetting setting = JsonUtil.fromJson(LocalCache.CONFIGS.get(GOOGLE_SETTING), GoogleSetting.class);
        if (setting == null || StringUtils.isAnyBlank(setting.getKey(), setting.getCx())) {
            log.info("Google Custom Search is not configured, skipping initialization");
            return;
        }
        SearchEngineServiceContext.addWebSearcher(ZhiMeshConstant.SearchEngineName.GOOGLE, new GoogleSearchEngineService(proxyAddress));
    }
    /**
     * 初始化语音识别服务
     *
     * @param nameToPlatform 模型平台名称与模型平台详情映射
     */
    private void initAsrModelServiceList(Map<String, ModelPlatform> nameToPlatform) {
        initAsrModelService(ZhiMeshConstant.ModelPlatform.DASHSCOPE, model -> new DashScopeAsrService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.DASHSCOPE)));
        initAsrModelService(ZhiMeshConstant.ModelPlatform.SILICONFLOW, model -> new SiliconflowAsrService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.SILICONFLOW)));
        initAsrModelService(ZhiMeshConstant.ModelPlatform.OPENAI, model -> new OpenAiAsrService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.OPENAI)).setProxyAddress(proxyAddress));
    }

    /**
     * 初始化语音合成服务
     *
     * @param nameToPlatform 模型平台名称与模型平台详情映射
     */
    private void initTtsModelServiceList(Map<String, ModelPlatform> nameToPlatform) {
        initTtsModelService(ZhiMeshConstant.ModelPlatform.DASHSCOPE, model -> new DashScopeTtsService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.DASHSCOPE)));
        initTtsModelService(ZhiMeshConstant.ModelPlatform.SILICONFLOW, model -> new SiliconflowTtsService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.SILICONFLOW)));
        initTtsModelService(ZhiMeshConstant.ModelPlatform.OPENAI, model -> new OpenAiTtsService(model, nameToPlatform.get(ZhiMeshConstant.ModelPlatform.OPENAI)).setProxyAddress(proxyAddress));
    }

    private void initLLMService(String platform, String modelType, Function<AiModel, AbstractLLMService> function) {
        List<AiModel> models = all.stream().filter(item -> item.getType().equals(modelType) && item.getPlatform().equals(platform)).toList();
        for (AiModel model : models) {
            chat.put(model.getId(), function.apply(model));
        }
    }

    private void initImageModelService(String platform, Function<AiModel, AbstractImageModelService> function) {
        List<AiModel> models = all.stream().filter(item -> item.getType().equals(IMAGE) && item.getPlatform().equals(platform)).toList();
        for (AiModel model : models) {
            log.info("add image model,model:{}", model);
            images.add(function.apply(model));
        }
    }

    private void initAsrModelService(String platform, Function<AiModel, AbstractAsrModelService> function) {
        List<AiModel> models = all.stream().filter(item -> item.getType().equals(ZhiMeshConstant.ModelType.ASR) && item.getPlatform().equals(platform)).toList();
        for (AiModel model : models) {
            log.info("add asr model,model:{}", model);
            speech.put(model.getName(), function.apply(model));
        }
    }

    private void initTtsModelService(String platform, Function<AiModel, AbstractTtsModelService> function) {
        List<AiModel> models = all.stream().filter(item -> item.getType().equals(ZhiMeshConstant.ModelType.TTS) && item.getPlatform().equals(platform)).toList();
        for (AiModel model : models) {
            log.info("add tts model,model:{}", model);
            voices.put(model.getName(), function.apply(model));
        }
    }
}
