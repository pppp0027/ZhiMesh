package com.pppp.zhimesh.common.platform.llm;

import com.knuddels.jtokkit.api.ModelType;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.gateway.GatewayClientFactory;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;

/**
 * Unified OpenAI-compatible gateway LLM service backed by {@link GatewayClientFactory}
 * (routes all remote chat completions through ArgusGate).
 */
@Slf4j
@Accessors(chain = true)
public class GatewayLlmService extends AbstractLLMService {

    private Map<String, String> customHeaders;

    public GatewayLlmService(AiModel model, ModelPlatform modelPlatform) {
        super(model, modelPlatform);
    }

    public GatewayLlmService setCustomHeaders(Map<String, String> customHeaders) {
        this.customHeaders = customHeaders;
        return this;
    }

    @Override
    public boolean isEnabled() {
        return Boolean.TRUE.equals(aiModel.getIsEnable())
                && platform != null
                && !Boolean.FALSE.equals(platform.getIsEnable())
                && StringUtils.isNotBlank(GatewayClientFactory.decryptApiKey(platform));
    }

    @Override
    public boolean supportsWebSearch() {
        return aiModel != null && aiModel.supportsWebSearch();
    }

    @Override
    protected ChatModel doBuildChatModel(ChatModelBuilderProperties properties) {
        return GatewayClientFactory.buildSyncChatModel(aiModel, platform, properties, proxyAddress, customHeaders);
    }

    @Override
    public StreamingChatModel buildStreamingChatModel(ChatModelBuilderProperties properties) {
        return GatewayClientFactory.buildStreamingChatModel(aiModel, platform, properties, proxyAddress, customHeaders);
    }

    @Override
    protected ChatRequestParameters doCreateChatRequestParameters(ChatRequestParameters defaultParameters,
                                                                  Map<String, Object> customParameters) {
        if (customParameters == null || customParameters.isEmpty()) {
            return defaultParameters;
        }
        Object rawEffort = customParameters.get(ZhiMeshConstant.CustomChatRequestParameterKeys.REASONING_EFFORT);
        if (rawEffort instanceof String effort && StringUtils.isNotBlank(effort)) {
            OpenAiChatRequestParameters openAiParams = OpenAiChatRequestParameters.builder()
                    .reasoningEffort(effort)
                    .build();
            return defaultParameters == null ? openAiParams : openAiParams.overrideWith(defaultParameters);
        }
        log.debug("Ignoring non-standard custom request parameters for gateway platform {}: {}",
                platform.getName(), customParameters.keySet());
        return defaultParameters;
    }

    @Override
    public TokenCountEstimator getTokenEstimator() {
        return new OpenAiTokenCountEstimator(ModelType.GPT_3_5_TURBO.getName());
    }

    @Override
    protected LLMException parseError(Object error) {
        if (error instanceof Exception e) {
            LLMException llmException = new LLMException();
            llmException.setMessage(e.getMessage());
            return llmException;
        }
        return null;
    }
}
