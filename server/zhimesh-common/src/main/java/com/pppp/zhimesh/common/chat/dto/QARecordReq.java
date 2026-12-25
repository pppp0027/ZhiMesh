package com.pppp.zhimesh.common.chat.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.springframework.validation.annotation.Validated;

@Validated
@Data
public class QARecordReq {

    @NotBlank
    private String question;

    private String modelName;
}
