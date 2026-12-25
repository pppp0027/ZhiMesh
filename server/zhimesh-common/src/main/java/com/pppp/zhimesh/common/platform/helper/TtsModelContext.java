package com.pppp.zhimesh.common.platform.helper;

import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.service.SysConfigService;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractTtsModelService;
import com.pppp.zhimesh.kernel.util.JsonUtil;
import lombok.extern.slf4j.Slf4j;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.function.Consumer;

@Slf4j
public class TtsModelContext {

    //ModelName to TTS service mapping
    private static volatile Map<String, AbstractTtsModelService> NAME_TO_SERVICE = Map.of();

    private final AbstractTtsModelService current;

    /**
     * 直接由系统设置来决定使用哪个TTS模型，不需要让用户选择。
     * The TTS model is determined directly by system settings, no user selection needed.
     */
    public TtsModelContext() {
        String asrSetting = SysConfigService.getByKey(ZhiMeshConstant.SysConfigKey.TTS_SETTING);
        log.info("tts model setting:{}", asrSetting);
        JsonNode jsonNode = JsonUtil.toJsonNode(asrSetting);
        if (null != jsonNode) {
            String modelName = jsonNode.get("model_name").asText();
            this.current = NAME_TO_SERVICE.get(modelName);
            if (null == this.current) {
                log.error("asr model not found,modelName:{}", modelName);
                throw new BaseException(ErrorEnum.B_TTS_MODEL_NOT_FOUND);
            }
        } else {
            throw new BaseException(ErrorEnum.B_TTS_SETTING_NOT_FOUND);
        }
    }

    public static void replaceAll(Map<String, AbstractTtsModelService> services) {
        NAME_TO_SERVICE = Map.copyOf(services);
    }

    /**
     * 开启一个TTS任务
     * Start a TTS job
     *
     * @param jobId      任务ID / Job ID
     * @param voice      声音 / Voice
     * @param onProcess  处理回调 / Process callback
     * @param onComplete 完成回调 / Complete callback
     * @param onError    异常回调 / Error callback
     */
    public void startTtsJob(String jobId, String voice, Consumer<ByteBuffer> onProcess, Consumer<String> onComplete, Consumer<String> onError) {
        log.info("start tts job,jobId:{},voice:{}", jobId, voice);
        current.start(jobId, voice, onProcess, onComplete, onError);
    }

    /**
     * 处理文本
     * Process text
     *
     * @param jobId 任务id / Job ID
     * @param text  文本内容 / Text content
     */
    public void processPartialText(String jobId, String text) {
        current.processByStream(jobId, text);
    }

    /**
     * 主动完成TTS任务，会触发onComplete回调
     * Actively complete the TTS job, which triggers the onComplete callback
     *
     * @param jobId 任务id / Job ID
     */
    public void complete(String jobId) {
        current.complete(jobId);
    }

}
