package com.pppp.zhimesh.common.chat.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class SearchReq {

    @NotBlank
    private String keyword;
}
