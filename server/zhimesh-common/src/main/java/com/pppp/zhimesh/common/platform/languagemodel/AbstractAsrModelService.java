package com.pppp.zhimesh.common.platform.languagemodel;
import com.pppp.zhimesh.platform.languagemodel.CommonModelService;

import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;

import java.net.InetSocketAddress;

public abstract class AbstractAsrModelService extends CommonModelService {

    protected AbstractAsrModelService(AiModel model, ModelPlatform modelPlatform) {
        super(model, modelPlatform);
    }

    public abstract String audioToText(String urlOrPath);

    public AbstractAsrModelService setProxyAddress(InetSocketAddress proxyAddress) {
        this.proxyAddress = proxyAddress;
        return this;
    }
}
