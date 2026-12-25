package com.pppp.zhimesh.common.platform.helper;

import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.service.SysConfigService;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractAsrModelService;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/**
 * Automatic Speech Recognition (ASR) context class.
 */
@Slf4j
public class AsrModelContext {

    //ModelName to ASR service mapping
    private static volatile Map<String, AbstractAsrModelService> NAME_TO_SERVICE = Map.of();

    private final AbstractAsrModelService current;

    /**
     * 直接由系统设置来决定使用哪个ASR模型，不需要让用户选择。
     * The ASR model is determined directly by system settings, no user selection needed.
     */
    public AsrModelContext() {
        String asrSetting = SysConfigService.getByKey(ZhiMeshConstant.SysConfigKey.ASR_SETTING);
        log.info("asr model setting:{}", asrSetting);
        JsonNode jsonNode = JsonUtil.toJsonNode(asrSetting);
        if (null != jsonNode) {
            String modelName = jsonNode.get("model_name").asText();
            this.current = NAME_TO_SERVICE.get(modelName);
            if (null == this.current) {
                log.error("asr model not found,modelName:{}", modelName);
                throw new BaseException(ErrorEnum.B_ASR_MODEL_NOT_FOUND);
            }
        } else {
            throw new BaseException(ErrorEnum.B_ASR_SETTING_NOT_FOUND);
        }
    }

    public String audioToText(String urlOrUuid) {
        return this.current.audioToText(urlOrUuid);
    }

    public static void replaceAll(Map<String, AbstractAsrModelService> services) {
        NAME_TO_SERVICE = Map.copyOf(services);
    }
}
