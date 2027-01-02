package com.pppp.zhimesh.platform.languagemodel;

import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.gateway.GatewayClientFactory;
import dev.langchain4j.model.embedding.EmbeddingModel;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;

/**
 * Unified OpenAI-compatible remote embedding model adapter (routes through ArgusGate {@code /v1/embeddings}).
 */
@Slf4j
@Accessors(chain = true)
public class OpenAiEmbeddingModelService extends AbstractEmbeddingModelService {

    public OpenAiEmbeddingModelService(AiModel model, ModelPlatform modelPlatform) {
        super(model, modelPlatform);
    }

    @Override
    public EmbeddingModel buildModel() {
        return GatewayClientFactory.buildEmbeddingModel(aiModel, platform, proxyAddress, null);
    }
}
