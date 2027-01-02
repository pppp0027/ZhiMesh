package com.pppp.zhimesh.platform.model;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import lombok.Data;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Structured gateway channel behavior persisted in {@code adi_model_platform.config} (snake_case JSONB).
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class ModelPlatformConfig {

    public static final String GATEWAY_KIND_ARGUSGATE = "argusgate";

    @JsonAlias("gateway_kind")
    private String gatewayKind;

    @JsonAlias("models_path")
    private String modelsPath = "/models";

    @JsonAlias("max_retries")
    private Integer maxRetries;

    @JsonAlias("trace_child_prefix")
    private String traceChildPrefix;

    @JsonAlias("timeout_seconds")
    private Integer timeoutSeconds = 120;

    @JsonAlias("custom_headers")
    private Map<String, String> customHeaders = new LinkedHashMap<>();

    public static ModelPlatformConfig defaultsForArgusGate() {
        ModelPlatformConfig cfg = new ModelPlatformConfig();
        cfg.setGatewayKind(GATEWAY_KIND_ARGUSGATE);
        cfg.setModelsPath("/models");
        cfg.setMaxRetries(0);
        cfg.setTraceChildPrefix("llm_");
        cfg.setTimeoutSeconds(120);
        return cfg;
    }

    @JsonIgnore
    public boolean isArgusGate() {
        return GATEWAY_KIND_ARGUSGATE.equalsIgnoreCase(StringUtils.trimToEmpty(gatewayKind));
    }

    @JsonIgnore
    public boolean isArgusGateFor(ModelPlatform platform) {
        if (StringUtils.isNotBlank(gatewayKind)) {
            return GATEWAY_KIND_ARGUSGATE.equalsIgnoreCase(gatewayKind.strip());
        }
        return platform != null && GATEWAY_KIND_ARGUSGATE.equalsIgnoreCase(StringUtils.trimToEmpty(platform.getName()));
    }

    @JsonIgnore
    public String effectiveModelsPath() {
        if (StringUtils.isBlank(modelsPath)) {
            return "/models";
        }
        String trimmed = modelsPath.strip();
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    @JsonIgnore
    public int effectiveMaxRetries(ModelPlatform platform) {
        if (maxRetries != null) {
            return Math.max(0, maxRetries);
        }
        return isArgusGateFor(platform) ? 0 : 1;
    }

    @JsonIgnore
    public String effectiveTraceChildPrefix(ModelPlatform platform) {
        if (traceChildPrefix != null) {
            return traceChildPrefix.strip();
        }
        return isArgusGateFor(platform) ? "llm_" : "";
    }

    @JsonIgnore
    public int effectiveTimeoutSeconds() {
        return timeoutSeconds != null && timeoutSeconds > 0 ? timeoutSeconds : 120;
    }
}
