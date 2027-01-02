package com.pppp.zhimesh.platform.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import com.pppp.zhimesh.platform.util.GatewayApiKeyCipher;
import lombok.Data;
import org.apache.commons.lang3.StringUtils;

import java.time.LocalDateTime;

/**
 * External DTO for {@link ModelPlatform}. Never serializes {@code apiKey}; exposes only
 * {@code hasApiKey} and {@code apiKeyMasked}.
 */
@Data
public class ModelPlatformDto {

    private Long id;

    private String name;

    private String title;

    private String baseUrl;

    /**
     * Write-only credential input accepted on create/edit; blank on edit keeps the stored key intact.
     */
    @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
    private String apiKey;

    private Boolean hasApiKey;

    private String apiKeyMasked;

    private Boolean isEnable;

    private Boolean isProxyEnable;

    private ModelPlatformConfig config;

    private String remark;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;

    public static ModelPlatformDto fromEntity(ModelPlatform entity) {
        if (entity == null) {
            return null;
        }
        ModelPlatformDto dto = new ModelPlatformDto();
        dto.setId(entity.getId());
        dto.setName(entity.getName());
        dto.setTitle(entity.getTitle());
        dto.setBaseUrl(entity.getBaseUrl());
        boolean configured = StringUtils.isNotBlank(entity.getApiKey());
        dto.setHasApiKey(configured);
        dto.setApiKeyMasked(configured ? GatewayApiKeyCipher.mask(entity.getApiKey()) : "");
        dto.setIsEnable(entity.getIsEnable());
        dto.setIsProxyEnable(entity.getIsProxyEnable());
        dto.setConfig(entity.getEffectiveConfig());
        dto.setRemark(entity.getRemark());
        dto.setCreateTime(entity.getCreateTime());
        dto.setUpdateTime(entity.getUpdateTime());
        return dto;
    }
}
