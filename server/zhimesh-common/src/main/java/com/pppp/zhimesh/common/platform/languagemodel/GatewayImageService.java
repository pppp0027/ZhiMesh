package com.pppp.zhimesh.common.platform.languagemodel;

import com.pppp.zhimesh.common.chat.entity.Draw;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.platform.gateway.GatewayClientFactory;
import dev.langchain4j.model.image.ImageModel;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.Map;

/**
 * Unified OpenAI-compatible image generation service routing through ArgusGate
 * {@code POST /v1/images/generations}.
 */
@Slf4j
public class GatewayImageService extends AbstractImageModelService {

    private Map<String, String> customHeaders;

    public GatewayImageService(AiModel model, ModelPlatform modelPlatform) {
        super(model, modelPlatform);
    }

    public GatewayImageService setCustomHeaders(Map<String, String> customHeaders) {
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
    public ImageModel buildImageModel(User user, Draw draw) {
        String userUuid = user == null ? "" : user.getUuid();
        String size = draw == null ? null : draw.getGenerateSize();
        String quality = draw == null ? null : draw.getGenerateQuality();
        return GatewayClientFactory.buildImageModel(
                aiModel, platform, userUuid, size, quality, proxyAddress, customHeaders);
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
