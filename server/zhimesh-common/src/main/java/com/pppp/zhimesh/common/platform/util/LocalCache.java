package com.pppp.zhimesh.common.platform.util;

import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.vo.RequestRateLimit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class LocalCache {
    public static volatile Map<String, String> CONFIGS = new ConcurrentHashMap<>();

    public static volatile RequestRateLimit TEXT_RATE_LIMIT_CONFIG;

    public static volatile RequestRateLimit IMAGE_RATE_LIMIT_CONFIG;

    public static volatile Map<Long, AiModel> MODEL_ID_TO_OBJ = new ConcurrentHashMap<>();
}
