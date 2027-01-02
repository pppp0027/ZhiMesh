package com.pppp.zhimesh.platform.dto;

import lombok.Data;

@Data
public class AiModelSearchReq {
    private Long platformId;
    private String platform;
    private String type;
    private Boolean isEnable;
    private String source;
}
