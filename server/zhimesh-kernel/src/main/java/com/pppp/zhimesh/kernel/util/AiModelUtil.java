package com.pppp.zhimesh.kernel.util;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import org.apache.commons.lang3.StringUtils;

public class AiModelUtil {

    private AiModelUtil() {
    }

    public static boolean checkModelType(String modelType) {
        return ZhiMeshConstant.ModelType.getModelType().contains(modelType);
    }

    public static boolean checkModelPlatform(String platform) {
        return ZhiMeshConstant.ModelPlatform.getModelConstants().contains(platform);
    }
}
