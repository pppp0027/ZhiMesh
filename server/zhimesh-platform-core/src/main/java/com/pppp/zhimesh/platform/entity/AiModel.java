package com.pppp.zhimesh.platform.entity;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.kernel.base.BaseEntity;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import com.pppp.zhimesh.platform.typehandler.ModelCapabilitiesTypeHandler;
import com.pppp.zhimesh.platform.typehandler.ObjectNodeTypeHandler;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.apache.ibatis.type.JdbcType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName(value = "adi_ai_model", autoResultMap = true)
@Schema(title = "AiModel对象 | AiModel Object", description = "AI模型表 | AI Model Table")
public class AiModel extends BaseEntity {

    @Schema(title = "所属网关通道ID | Owning Gateway Channel ID")
    @TableField("platform_id")
    private Long platformId;

    /**
     * Resolved platform name populated from {@link ModelPlatform#getName()} for
     * runtime logging, health-cache keys, billing snapshots, and DTO display.
     * Not a database column on {@code adi_ai_model}.
     */
    @TableField(exist = false)
    private String platform;

    @Schema(title = "模型名称 | Model Name")
    @TableField("name")
    private String name;

    @Schema(title = "模型标题 | Model Title")
    @TableField("title")
    private String title;

    @Schema(title = "端点类型: chat, embedding, rerank, image_gen")
    @TableField("type")
    private String type;

    @Schema(title = "结构化能力声明 | Structured Capabilities JSON")
    @TableField(value = "capabilities", jdbcType = JdbcType.JAVA_OBJECT, typeHandler = ModelCapabilitiesTypeHandler.class)
    private ModelCapabilities capabilities;

    @Schema(title = "端点专属规格 | Endpoint-specific Specs JSON")
    @TableField(value = "spec", jdbcType = JdbcType.JAVA_OBJECT, typeHandler = ObjectNodeTypeHandler.class)
    private ObjectNode spec;

    @Schema(title = "来源: MANUAL, GATEWAY_SYNC")
    @TableField("source")
    private String source;

    @Schema(title = "是否免费 | Is Free")
    @TableField("is_free")
    private Boolean isFree;

    @Schema(title = "是否启用 | Is Enabled")
    @TableField("is_enable")
    private Boolean isEnable;

    @Schema(title = "排序优先级（升序） | Display and Fallback Sort Order (Ascending)")
    @TableField("sort_order")
    private Integer sortOrder;

    @Schema(title = "说明 | Description")
    @TableField("remark")
    private String remark;

    public ModelCapabilities getEffectiveCapabilities() {
        return capabilities != null ? capabilities : ModelCapabilities.defaultsForType(type);
    }

    public int getContextWindow() {
        return getEffectiveCapabilities().effectiveContextWindow(ZhiMeshConstant.LLM_MAX_INPUT_TOKENS_DEFAULT);
    }

    public boolean supportsImageInput() {
        return getEffectiveCapabilities().supportsImageInput();
    }

    public boolean supportsWebSearch() {
        return getEffectiveCapabilities().isWebSearchEnabled();
    }

    public boolean supportsStructuredOutput(String format) {
        return getEffectiveCapabilities().supportsStructuredOutput(format);
    }

    /**
     * Reads {@code spec.dimension} for embedding models; returns null when absent.
     */
    public Integer getEmbeddingDimension() {
        if (spec == null || spec.isEmpty()) {
            return null;
        }
        JsonNode dim = spec.get("dimension");
        if (dim == null || dim.isNull()) {
            return null;
        }
        int val = dim.asInt(0);
        return val > 0 ? val : null;
    }

    /**
     * Reads {@code spec.max_images} for image generation models (defaults to 1).
     */
    public int getMaxImages() {
        if (spec == null || spec.isEmpty()) {
            return 1;
        }
        JsonNode maxImages = spec.get("max_images");
        if (maxImages == null || maxImages.isNull()) {
            return 1;
        }
        try {
            return Math.max(1, maxImages.asInt(1));
        } catch (Exception e) {
            return 1;
        }
    }

    /**
     * Extracts allowed size values from {@code spec.sizes} (objects with {@code value} or plain strings).
     */
    public List<String> getSizes() {
        if (spec == null || spec.isEmpty()) {
            return Collections.emptyList();
        }
        JsonNode sizes = spec.get("sizes");
        if (sizes == null || !sizes.isArray() || sizes.isEmpty()) {
            sizes = spec.get("image_sizes");
        }
        if (sizes == null || !sizes.isArray() || sizes.isEmpty()) {
            return Collections.emptyList();
        }
        List<String> result = new ArrayList<>();
        for (JsonNode item : sizes) {
            if (item.isTextual()) {
                result.add(item.asText());
            } else {
                JsonNode value = item.get("value");
                if (value != null && !value.isNull()) {
                    result.add(value.asText());
                }
            }
        }
        return result;
    }
}
