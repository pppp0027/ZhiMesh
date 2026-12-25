package com.pppp.zhimesh.common.chat.dto;

import com.pppp.zhimesh.common.platform.vo.AudioConfig;
import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.validation.annotation.Validated;

import java.util.List;

@AllArgsConstructor
@NoArgsConstructor
@Builder
@Data
@Validated
public class CharacterAddReq {

    @NotBlank
    private String title;

    private String remark;

    @NotBlank(message = "Role instructions / system prompt cannot be empty")
    private String aiSystemMessage;

    private List<Long> mcpIds;

    private List<Long> kbIds;

    private AudioConfig audioConfig;

    private Boolean isEnableThinking;

    private Boolean isEnableWebSearch;

    private Boolean isAgentic;

    private String toolPolicy;
}
