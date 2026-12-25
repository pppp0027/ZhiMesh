package com.pppp.zhimesh.common.platform.vo;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

@Data
public class WanxBackgroundGenerationParams {
    @JsonProperty("base_image_url")
    private String baseImageUrl;
    @JsonProperty("ref_image_url")
    private String refImageUrl;
    @JsonProperty("ref_prompt")
    private String refPrompt;
}
