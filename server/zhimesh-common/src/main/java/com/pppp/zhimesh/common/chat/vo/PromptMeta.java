package com.pppp.zhimesh.common.chat.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@AllArgsConstructor
public class PromptMeta {
    private Integer inputTokens;
    private String uuid;
}
