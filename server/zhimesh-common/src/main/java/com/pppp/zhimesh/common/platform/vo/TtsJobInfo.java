package com.pppp.zhimesh.common.platform.vo;

import com.pppp.zhimesh.common.platform.helper.TtsModelContext;
import lombok.Data;

/**
 * TTS任务中的各种临时数据
 */
@Data
public class TtsJobInfo {
    private String jobId;
    private TtsModelContext ttsModelContext;
    private String filePath;
}
