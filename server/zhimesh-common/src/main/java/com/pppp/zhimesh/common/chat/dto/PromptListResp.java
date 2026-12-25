package com.pppp.zhimesh.common.chat.dto;

import lombok.Data;

import java.util.List;

@Data
public class PromptListResp {
    private String maxUpdateTime;
    private List<PromptDto> prompts;
}
