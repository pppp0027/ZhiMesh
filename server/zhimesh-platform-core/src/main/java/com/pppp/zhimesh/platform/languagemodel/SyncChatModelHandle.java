package com.pppp.zhimesh.platform.languagemodel;

import com.knuddels.jtokkit.api.ModelType;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.gateway.GatewayClientFactory;
import com.pppp.zhimesh.platform.model.ReasoningDecision;
import com.pppp.zhimesh.platform.model.ReasoningPolicyResolver;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.net.InetSocketAddress;
import java.util.Map;

/**
 * Lightweight synchronous {@link ChatModel} and {@link TokenCountEstimator} handle
 * shared across {@code core}, {@code knowledge}, and {@code indexing-worker} via
 * {@link GatewayClientFactory}.
 */
@Slf4j
public class SyncChatModelHandle {

    @Getter
    private final AiModel aiModel;

    @Getter
    private final ModelPlatform platform;

    private final InetSocketAddress proxyAddress;
    private final Map<String, String> customHeaders;

    public SyncChatModelHandle(AiModel aiModel,
                               ModelPlatform platform,
                               InetSocketAddress proxyAddress,
                               Map<String, String> customHeaders) {
        this.aiModel = aiModel;
        this.platform = platform;
        this.proxyAddress = proxyAddress;
        this.customHeaders = customHeaders;
    }

    public boolean isEnabled() {
        return Boolean.TRUE.equals(aiModel.getIsEnable())
                && platform != null
                && Boolean.TRUE.equals(platform.getIsEnable())
                && StringUtils.isNotBlank(GatewayClientFactory.decryptApiKey(platform));
    }

    public ChatModel buildChatLLM(ChatModelBuilderProperties properties) {
        ChatModelBuilderProperties effective = properties;
        if (effective == null) {
            effective = new ChatModelBuilderProperties();
            effective.setTemperature(0.7);
            log.info("llmBuilderProperties is null, set default temperature:{}", effective.getTemperature());
        }
        if (effective.getTemperature() == null || effective.getTemperature() <= 0 || effective.getTemperature() > 1) {
            effective.setTemperature(0.7);
            log.info("llmBuilderProperties temperature is invalid, set default temperature:{}", effective.getTemperature());
        }
        if (StringUtils.isBlank(effective.getReasoningEffort()) && aiModel != null) {
            ReasoningDecision decision = ReasoningPolicyResolver.resolveForBackgroundSync(
                    aiModel.getEffectiveCapabilities().getThinking());
            if (decision.sendWireEffort()) {
                effective.setReasoningEffort(decision.wireEffort());
            }
        }
        return GatewayClientFactory.buildSyncChatModel(aiModel, platform, effective, proxyAddress, customHeaders);
    }

    public TokenCountEstimator resolveTokenCountEstimator() {
        String tokenEstimatorName = TokenEstimatorThreadLocal.getTokenEstimator();
        TokenCountEstimator defaultEstimator = getTokenEstimator();
        if (StringUtils.isBlank(tokenEstimatorName) && defaultEstimator != null) {
            return defaultEstimator;
        }
        return TokenEstimatorFactory.create(tokenEstimatorName);
    }

    public TokenCountEstimator getTokenEstimator() {
        return new OpenAiTokenCountEstimator(ModelType.GPT_3_5_TURBO.getName());
    }
}
