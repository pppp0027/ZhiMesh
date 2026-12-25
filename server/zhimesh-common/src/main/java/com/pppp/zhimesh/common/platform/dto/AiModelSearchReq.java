package com.pppp.zhimesh.common.platform.dto;

import lombok.Data;

@Data
public class AiModelSearchReq {
    private String type;
    private String platform;
    private Boolean isEnable;
}
