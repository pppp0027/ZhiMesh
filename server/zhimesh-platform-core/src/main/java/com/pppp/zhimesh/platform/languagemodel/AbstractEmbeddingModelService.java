package com.pppp.zhimesh.platform.languagemodel;

import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import dev.langchain4j.model.embedding.EmbeddingModel;

import java.net.InetSocketAddress;

public abstract class AbstractEmbeddingModelService extends CommonModelService {

    protected AbstractEmbeddingModelService(AiModel model, ModelPlatform modelPlatform) {
        super(model, modelPlatform);
    }

    public AbstractEmbeddingModelService setProxyAddress(InetSocketAddress proxyAddress) {
        this.proxyAddress = proxyAddress;
        return this;
    }

    abstract public EmbeddingModel buildModel();
}
