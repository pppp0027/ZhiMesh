package com.pppp.zhimesh.platform.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.pppp.zhimesh.kernel.base.BaseEntity;
import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import com.pppp.zhimesh.platform.typehandler.ModelPlatformConfigTypeHandler;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.apache.ibatis.type.JdbcType;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "adi_model_platform", autoResultMap = true)
@Schema(title = "ModelPlatform对象 | ModelPlatform Object", description = "模型网关通道表 | Model Gateway Channel Table")
public class ModelPlatform extends BaseEntity {

    @Schema(title = "通道标识 | Channel Name")
    @TableField("name")
    private String name;

    @Schema(title = "通道显示名 | Channel Title")
    @TableField("title")
    private String title;

    @Schema(title = "网关基础地址 | Gateway Base URL")
    @TableField("base_url")
    private String baseUrl;

    @Schema(title = "AES 加密后的 API Key | AES-encrypted API Key")
    @TableField("api_key")
    private String apiKey;

    @Schema(title = "是否启用通道 | Is Channel Enabled")
    @TableField("is_enable")
    private Boolean isEnable;

    @Schema(title = "是否启用代理 | Enable Proxy")
    @TableField("is_proxy_enable")
    private Boolean isProxyEnable;

    @Schema(title = "结构化通道配置 | Structured Channel Config JSON")
    @TableField(value = "config", jdbcType = JdbcType.JAVA_OBJECT, typeHandler = ModelPlatformConfigTypeHandler.class)
    private ModelPlatformConfig config;

    @Schema(title = "备注 | Remark")
    @TableField("remark")
    private String remark;

    public ModelPlatformConfig getEffectiveConfig() {
        return config != null ? config : ModelPlatformConfig.defaultsForArgusGate();
    }
}
