package com.pppp.zhimesh.common.chat.workflow.node.openaiimage;

import lombok.Data;

@Data
public class OpenAiImageNodeConfig {
    private String modelName;
    private String prompt;
    private String size;
    private String quality;
}
