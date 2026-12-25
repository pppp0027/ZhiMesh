package com.pppp.zhimesh.common.chat.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class RegenerateImageReq {
    private String uuid;
}
