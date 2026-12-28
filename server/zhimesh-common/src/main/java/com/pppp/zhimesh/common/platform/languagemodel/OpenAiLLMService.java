package com.pppp.zhimesh.common.platform.languagemodel;

import com.knuddels.jtokkit.api.ModelType;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.common.platform.languagemodel.data.LLMException;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import lombok.experimental.Accessors;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * OpenAi LLM service
 */
@Slf4j
@Accessors(chain = true)
public class OpenAiLLMService extends AbstractLLMService {

    /**
     * 平台级自定义请求头，来自 zhimesh.platform-headers.<platform> 配置。
     * Platform-level custom headers from the zhimesh.platform-headers.<platform> config.
     */
    private Map<String, String> customHeaders;

    public OpenAiLLMService(AiModel model, ModelPlatform modelPlatform) {
        super(model, modelPlatform);
    }

    /**
     * 与 {@link AbstractLLMService#setProxyAddress} 同款的手写链式 setter，
     * 供 AiModelInitializer 按平台配置注入。
     * <p>
     * Hand-written chained setter mirroring {@link AbstractLLMService#setProxyAddress},
     * used by AiModelInitializer to inject per-platform config.
     */
    public OpenAiLLMService setCustomHeaders(Map<String, String> customHeaders) {
        this.customHeaders = customHeaders;
        return this;
    }

    @Override
    public boolean isEnabled() {
        return StringUtils.isNotBlank(platform.getApiKey()) && aiModel.getIsEnable();
    }

    @Override
    protected ChatModel doBuildChatModel(ChatModelBuilderProperties properties) {
        if (StringUtils.isBlank(platform.getApiKey())) {
            throw new BaseException(ErrorEnum.B_LLM_SECRET_KEY_NOT_SET);
        }
        requireConfiguredProxy();
        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
                .baseUrl(platform.getBaseUrl())
                .modelName(aiModel.getName())
                .temperature(properties.getTemperature())
                // ArgusGate owns failover. SDK retries would replay quota rejections and billable calls.
                .maxRetries(isArgusGate() ? 0 : properties.getMaxRetriesWithDefault(1))
                .timeout(properties.getTimeoutWithDefault(Duration.ofSeconds(60)))
                .apiKey(platform.getApiKey());
        if (StringUtils.isNotBlank(platform.getBaseUrl())) {
            builder.baseUrl(platform.getBaseUrl());
        }
        configureTransport(properties, builder::httpClientBuilder);
        builder.customHeaders(TraceContext.headers(customHeaders));
        return builder.build();
    }

    @Override
    public StreamingChatModel buildStreamingChatModel(ChatModelBuilderProperties properties) {
        if (StringUtils.isBlank(platform.getApiKey())) {
            throw new BaseException(ErrorEnum.B_LLM_SECRET_KEY_NOT_SET);
        }
        requireConfiguredProxy();
        double temperature = properties.getTemperatureWithDefault(0.7);
        OpenAiStreamingChatModel.OpenAiStreamingChatModelBuilder builder = OpenAiStreamingChatModel
                .builder()
                .baseUrl(platform.getBaseUrl())
                .modelName(aiModel.getName())
                .temperature(temperature)
                .apiKey(platform.getApiKey())
                .timeout(properties.getTimeoutWithDefault(Duration.ofSeconds(60)));
        configureTransport(properties, builder::httpClientBuilder);
        builder.customHeaders(TraceContext.headers(customHeaders));
        return builder.build();
    }

    private boolean isArgusGate() {
        return "argusgate".equals(platform.getName());
    }

    private void configureTransport(ChatModelBuilderProperties properties,
                                    java.util.function.Consumer<JdkHttpClientBuilder> configure) {
        boolean proxy = proxyAddress != null && Boolean.TRUE.equals(platform.getIsProxyEnable());
        if (!proxy && !isArgusGate()) {
            return;
        }
        var transport = isArgusGate() ? new ArgusGateClientBuilder(properties.getCallId()) : JdkHttpClient.builder();
        if (proxy) {
            transport.httpClientBuilder(HttpClient.newBuilder().proxy(ProxySelector.of(proxyAddress)));
        }
        configure.accept(transport);
    }

    // LangChain4j may evaluate a header supplier more than once per request.
    // Allocate exactly one child trace at the HTTP boundary, including on model reuse.
    private static final class ArgusGateClientBuilder extends JdkHttpClientBuilder {
        private final String businessTrace = TraceContext.current();
        private final AtomicBoolean first = new AtomicBoolean(true);
        private final String recordUuid;

        private ArgusGateClientBuilder(String recordUuid) {
            this.recordUuid = recordUuid;
        }

        @Override
        public JdkHttpClient build() {
            return new JdkHttpClient(this) {
                @Override
                public SuccessfulHttpResponse execute(HttpRequest request) {
                    return super.execute(traced(request));
                }

                @Override
                public void execute(HttpRequest request, ServerSentEventParser parser, ServerSentEventListener listener) {
                    super.execute(traced(request), parser, listener);
                }
            };
        }

        private HttpRequest traced(HttpRequest request) {
            String callId = first.getAndSet(false) ? recordUuid : UuidUtil.createShort();
            String gatewayTrace = "llm_" + callId;
            var headers = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
            headers.putAll(request.headers());
            headers.put(TraceContext.HEADER, List.of(gatewayTrace));
            log.info("ArgusGate businessTrace={} callId={} gatewayTrace={} recordUuid={}",
                    businessTrace, callId, gatewayTrace, recordUuid);
            return HttpRequest.builder().method(request.method()).url(request.url())
                    .headers(headers).body(request.body()).build();
        }
    }

    /**
     * A platform that explicitly requires a proxy must never silently fall
     * back to a direct route. Besides making deployment failures hard to
     * diagnose, that fallback can send requests through an unintended egress.
     */
    private void requireConfiguredProxy() {
        if (Boolean.TRUE.equals(platform.getIsProxyEnable()) && proxyAddress == null) {
            throw new IllegalStateException("Platform " + platform.getName()
                    + " requires an HTTP proxy, but zhimesh.proxy host/port is not configured");
        }
    }

    @Override
    protected ChatRequestParameters doCreateChatRequestParameters(ChatRequestParameters defaultParameters, Map<String, Object> customParameters) {
// Platforms compatible with OpenAI API may need custom parameters
        // 兼容 OpenAi api 的平台可能会需要自定义参数
        // An OpenAI-compatible endpoint only guarantees the standard OpenAI schema.
        // Project-specific switches are rejected by providers such as Google AI Studio.
        // Provider implementations that support custom fields must override this method.
        if (customParameters != null && !customParameters.isEmpty()) {
            log.debug("Ignoring unsupported custom request parameters for OpenAI-compatible platform {}: {}",
                    platform.getName(), customParameters.keySet());
        }
        return defaultParameters;
    }

    /**
     * Builds OpenAI-format parameters for a provider that explicitly supports the
     * supplied custom fields.
     */
    protected ChatRequestParameters createOpenAiChatRequestParameters(ChatRequestParameters defaultParameters,
                                                                       Map<String, Object> customParameters) {
        if (customParameters == null || customParameters.isEmpty()) {
            return defaultParameters;
        }
        ChatRequestParameters openAiChatRequestParameters = OpenAiChatRequestParameters.builder()
                .customParameters(customParameters)
                .build();
        return openAiChatRequestParameters.overrideWith(defaultParameters);
    }

    @Override
    public TokenCountEstimator getTokenEstimator() {
        if (aiModel.getPlatform().equals(ZhiMeshConstant.ModelPlatform.OPENAI)) {
            return new OpenAiTokenCountEstimator(aiModel.getName());
        }
        return new OpenAiTokenCountEstimator(ModelType.GPT_3_5_TURBO.getName());
    }

    @Override
    protected LLMException parseError(Object error) {
        if (error instanceof Exception e) {
            LLMException llmException = new LLMException();
            llmException.setMessage(e.getMessage());
            return llmException;
        }
        return null;
    }

}
