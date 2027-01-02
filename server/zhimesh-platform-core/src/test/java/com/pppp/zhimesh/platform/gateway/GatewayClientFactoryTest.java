package com.pppp.zhimesh.platform.gateway;

import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import com.pppp.zhimesh.platform.service.SpringMessageSourceStub;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GatewayClientFactoryTest {

    @Test
    void resolvesEndpointUrlsWithoutDuplicatingV1Prefix() {
        assertThat(GatewayClientFactory.resolveEndpointUrl("http://argusgate:8080/v1", "/rerank", true))
                .isEqualTo("http://argusgate:8080/v1/rerank");
        assertThat(GatewayClientFactory.resolveEndpointUrl("http://argusgate:8080/v1/", "/v1/rerank", true))
                .isEqualTo("http://argusgate:8080/v1/rerank");
        assertThat(GatewayClientFactory.resolveEndpointUrl("http://argusgate:8080", "/rerank", true))
                .isEqualTo("http://argusgate:8080/v1/rerank");
        assertThat(GatewayClientFactory.resolveEndpointUrl("http://argusgate:8080/v1", "/models", false))
                .isEqualTo("http://argusgate:8080/v1/models");
        assertThat(GatewayClientFactory.resolveEndpointUrl("http://argusgate:8080/v1/", "/v1/models", false))
                .isEqualTo("http://argusgate:8080/v1/models");
    }

    @Test
    void enforcesProxyFailFastAndMergesCustomHeaders() {
        ModelPlatform platform = new ModelPlatform();
        platform.setName("argusgate");
        platform.setIsProxyEnable(true);
        ModelPlatformConfig cfg = new ModelPlatformConfig();
        cfg.setCustomHeaders(Map.of("X-Tenant", "t1", "X-Override", "from-db"));
        platform.setConfig(cfg);

        assertThatThrownBy(() -> GatewayClientFactory.requireConfiguredProxy(platform, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("requires an HTTP proxy");

        try (SpringMessageSourceStub ignored = SpringMessageSourceStub.install()) {
            assertThatThrownBy(() -> GatewayClientFactory.requireDecryptedApiKey(platform))
                    .isInstanceOf(BaseException.class);
        }

        Map<String, String> merged = GatewayClientFactory.resolveCustomHeaders(
                platform, Map.of("X-Override", "from-yaml", "X-Extra", "v2"));
        assertThat(merged)
                .containsEntry("X-Tenant", "t1")
                .containsEntry("X-Override", "from-yaml")
                .containsEntry("X-Extra", "v2");
    }
}
