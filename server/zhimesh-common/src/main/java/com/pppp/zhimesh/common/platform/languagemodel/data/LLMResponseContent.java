package com.pppp.zhimesh.common.platform.languagemodel.data;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class LLMResponseContent {

    public LLMResponseContent(String thinkingContent, String content, String audioPath) {
        this.thinkingContent = thinkingContent;
        this.content = content;
        this.audioPath = audioPath;
    }

    private String callId;

    private String thinkingContent;

    /**
     * 响应文件内容
     */
    private String content;

    /**
     * 由响应文件生成的音频文件路径，本地绝对路径或OSS url
     * ps: 文件可能不存在
     */
    private String audioPath;

}
