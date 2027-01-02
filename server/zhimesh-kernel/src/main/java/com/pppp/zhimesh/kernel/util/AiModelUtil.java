package com.pppp.zhimesh.kernel.util;

import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;

public class AiModelUtil {

    private AiModelUtil() {
    }

    public static boolean checkModelType(String modelType) {
        return ZhiMeshConstant.ModelType.getModelType().contains(modelType);
    }
}
