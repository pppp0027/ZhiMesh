package com.pppp.zhimesh.common.chat.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.validation.annotation.Validated;

@Data
@Validated
public class PromptEditReq {

    @NotBlank
    private String title;

    @NotBlank
    private String remark;
}
