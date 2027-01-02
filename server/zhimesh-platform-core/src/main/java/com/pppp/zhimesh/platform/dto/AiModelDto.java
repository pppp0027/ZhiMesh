package com.pppp.zhimesh.platform.dto;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.validation.AiModelAddGroup;
import com.pppp.zhimesh.platform.validation.AiModelEditGroup;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDateTime;

@Validated
@Data
public class AiModelDto {

    @NotNull(groups = AiModelEditGroup.class)
    private Long id;

    private Long platformId;

    /** Optional platform name for display or legacy lookup when platformId is omitted. */
    private String platform;

    @NotBlank(groups = AiModelAddGroup.class)
    private String type;

    @NotBlank(groups = AiModelAddGroup.class)
    private String name;

    private String title;

    private ModelCapabilities capabilities;

    private ObjectNode spec;

    private String source;

    private Boolean isEnable;

    private Boolean isFree;

    private Integer sortOrder;

    private String remark;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
