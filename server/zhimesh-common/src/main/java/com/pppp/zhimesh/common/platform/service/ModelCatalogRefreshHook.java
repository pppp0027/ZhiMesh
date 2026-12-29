package com.pppp.zhimesh.common.platform.service;

import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;

/**
 * Extension hook invoked whenever {@link AiModelService#init()} loads or refreshes
 * the model catalog (including Redis pub/sub invalidations via {@link CacheRefresh}).
 */
@FunctionalInterface
public interface ModelCatalogRefreshHook {

    void onModelsLoaded(List<AiModel> enabledModels,
                        Map<String, ModelPlatform> platformsByName,
                        InetSocketAddress proxyAddress);
}
