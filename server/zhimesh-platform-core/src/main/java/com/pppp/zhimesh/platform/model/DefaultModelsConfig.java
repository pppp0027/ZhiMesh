package com.pppp.zhimesh.platform.model;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * Scenario-based default model IDs stored under {@code adi_sys_config.name = 'default_models'}.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class DefaultModelsConfig {

    @JsonAlias("chat_model_id")
    private Long chatModelId;

    @JsonAlias("kb_ingest_model_id")
    private Long kbIngestModelId;

    @JsonAlias("intent_router_model_id")
    private Long intentRouterModelId;

    @JsonAlias("rerank_model_id")
    private Long rerankModelId;

    @JsonAlias("image_gen_model_id")
    private Long imageGenModelId;

    public Long modelIdFor(DefaultModelScene scene) {
        if (scene == null) {
            return null;
        }
        return switch (scene) {
            case CHAT -> chatModelId;
            case KB_INGEST -> kbIngestModelId;
            case INTENT_ROUTER -> intentRouterModelId;
            case RERANK -> rerankModelId;
            case IMAGE_GEN -> imageGenModelId;
        };
    }
}
