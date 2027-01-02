package com.pppp.zhimesh.common.platform.languagemodel.data;

import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
public class LLMResponseContent {

    public LLMResponseContent(String thinkingContent, String content) {
        this.thinkingContent = thinkingContent;
        this.content = content;
    }

    private String callId;

    private String thinkingContent;

    /**
     * 响应文件内容
     */
    private String content;

}
