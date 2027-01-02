package com.pppp.zhimesh.common.platform.languagemodel.data;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import lombok.Data;

@Data
public class ModelInfo {
    private Long modelId;
    private Long platformId;
    private String modelName;
    private String modelTitle;
    private Boolean enable;
    private String modelPlatform;
    /** Display metadata derived from the gateway channel record without exposing credentials or API paths. */
    private String platformTitle;
    private String platformIconUrl;
    private String platformHost;
    /**
     * Endpoint type: chat / embedding / rerank / image_gen.
     */
    private String type;
    private Boolean isFree;
    private Integer sortOrder;
    private ModelCapabilities capabilities;
    private ObjectNode spec;
    private String healthStatus;
    private String healthReason;
}
