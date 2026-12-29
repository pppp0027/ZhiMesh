package com.pppp.zhimesh.common.platform.languagemodel;

import com.knuddels.jtokkit.api.ModelType;
import com.pppp.zhimesh.common.platform.entity.AiModel;
import com.pppp.zhimesh.common.platform.entity.ModelPlatform;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import dev.langchain4j.community.model.dashscope.QwenChatModel;
import dev.langchain4j.community.model.dashscope.QwenTokenCountEstimator;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import dev.langchain4j.model.TokenCountEstimator;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiChatModelName;
import dev.langchain4j.model.openai.OpenAiTokenCountEstimator;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Lightweight synchronous {@link ChatModel} and {@link TokenCountEstimator} handle
 * shared across {@code core}, {@code knowledge}, and {@code indexing-worker} without
 * depending on core-only streaming/tool-loop {@code AbstractLLMService}.
 */
@Slf4j
public class SyncChatModelHandle {

    @Getter
    private final AiModel aiModel;

    @Getter
    private final ModelPlatform platform;

    private final InetSocketAddress proxyAddress;
    private final Map<String, String> customHeaders;

    public SyncChatModelHandle(AiModel aiModel,
                               ModelPlatform platform,
                               InetSocketAddress proxyAddress,
                               Map<String, String> customHeaders) {
        this.aiModel = aiModel;
        this.platform = platform;
        this.proxyAddress = proxyAddress;
        this.customHeaders = customHeaders;
    }

    public boolean isEnabled() {
        if (!Boolean.TRUE.equals(aiModel.getIsEnable())) {
            return false;
        }
        if (ZhiMeshConstant.ModelPlatform.OLLAMA.equals(platform.getName())) {
            return StringUtils.isNotBlank(platform.getBaseUrl());
        }
        return StringUtils.isNotBlank(platform.getApiKey());
    }

    public ChatModel buildChatLLM(ChatModelBuilderProperties properties) {
        ChatModelBuilderProperties effective = properties;
        if (effective == null) {
            effective = new ChatModelBuilderProperties();
            effective.setTemperature(0.7);
            log.info("llmBuilderProperties is null, set default temperature:{}", effective.getTemperature());
        }
        if (effective.getTemperature() == null || effective.getTemperature() <= 0 || effective.getTemperature() > 1) {
            effective.setTemperature(0.7);
            log.info("llmBuilderProperties temperature is invalid, set default temperature:{}", effective.getTemperature());
        }
        String platformName = platform.getName();
        if (ZhiMeshConstant.ModelPlatform.DASHSCOPE.equals(platformName)) {
            return buildDashScopeChatModel(effective);
        }
        if (ZhiMeshConstant.ModelPlatform.OLLAMA.equals(platformName)) {
            return OllamaChatModel.builder()
                    .baseUrl(platform.getBaseUrl())
                    .modelName(aiModel.getName())
                    .temperature(effective.getTemperature())
                    .build();
        }
        if (ZhiMeshConstant.ModelPlatform.DEEPSEEK.equals(platformName)) {
            return buildDeepSeekChatModel(effective);
        }
        return buildOpenAiChatModel(effective);
    }

    public TokenCountEstimator resolveTokenCountEstimator() {
        String tokenEstimatorName = TokenEstimatorThreadLocal.getTokenEstimator();
        TokenCountEstimator defaultEstimator = getTokenEstimator();
        if (StringUtils.isBlank(tokenEstimatorName) && defaultEstimator != null) {
            return defaultEstimator;
        }
        return TokenEstimatorFactory.create(tokenEstimatorName);
    }

    public TokenCountEstimator getTokenEstimator() {
        String platformName = platform.getName();
        if (ZhiMeshConstant.ModelPlatform.OLLAMA.equals(platformName)) {
            return null;
        }
        if (ZhiMeshConstant.ModelPlatform.DASHSCOPE.equals(platformName)) {
            if (isEnabled() && (aiModel.getName().contains("qwen-turbo") || aiModel.getName().contains("qwen-plus"))) {
                return new QwenTokenCountEstimator(platform.getApiKey(), aiModel.getName());
            }
            return new OpenAiTokenCountEstimator(OpenAiChatModelName.GPT_3_5_TURBO);
        }
        if (ZhiMeshConstant.ModelPlatform.OPENAI.equals(aiModel.getPlatform())) {
            return new OpenAiTokenCountEstimator(aiModel.getName());
        }
        return new OpenAiTokenCountEstimator(ModelType.GPT_3_5_TURBO.getName());
    }

    private ChatModel buildDashScopeChatModel(ChatModelBuilderProperties properties) {
        if (StringUtils.isBlank(platform.getApiKey())) {
            throw new BaseException(ErrorEnum.B_LLM_SECRET_KEY_NOT_SET);
        }
        String baseUrl = "";
        if (platform.getBaseUrl() != null && !platform.getBaseUrl().contains("/compatible-mode")) {
            baseUrl = platform.getBaseUrl();
        }
        return QwenChatModel.builder()
                .apiKey(platform.getApiKey())
                .temperature(properties.getTemperature().floatValue())
                .modelName(aiModel.getName())
                .baseUrl(baseUrl)
                .build();
    }

    private ChatModel buildDeepSeekChatModel(ChatModelBuilderProperties properties) {
        if (StringUtils.isBlank(platform.getApiKey())) {
            throw new BaseException(ErrorEnum.B_LLM_SECRET_KEY_NOT_SET);
        }
        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
                .baseUrl(platform.getBaseUrl())
                .modelName(aiModel.getName())
                .temperature(properties.getTemperature())
                .maxRetries(properties.getMaxRetriesWithDefault(1))
                .timeout(properties.getTimeoutWithDefault(Duration.ofSeconds(60)))
                .apiKey(platform.getApiKey());
        if (Boolean.TRUE.equals(properties.getReturnThinking())) {
            builder.returnThinking(true);
            builder.sendThinking(true);
        }
        if (StringUtils.isNotBlank(platform.getBaseUrl())) {
            builder.baseUrl(platform.getBaseUrl());
        }
        if (proxyAddress != null && Boolean.TRUE.equals(platform.getIsProxyEnable())) {
            HttpClient.Builder httpClientBuilder = HttpClient.newBuilder().proxy(ProxySelector.of(proxyAddress));
            builder.httpClientBuilder(JdkHttpClient.builder().httpClientBuilder(httpClientBuilder));
        }
        return builder.build();
    }

    private ChatModel buildOpenAiChatModel(ChatModelBuilderProperties properties) {
        if (StringUtils.isBlank(platform.getApiKey())) {
            throw new BaseException(ErrorEnum.B_LLM_SECRET_KEY_NOT_SET);
        }
        requireConfiguredProxy();
        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
                .baseUrl(platform.getBaseUrl())
                .modelName(aiModel.getName())
                .temperature(properties.getTemperature())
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

    private boolean isArgusGate() {
        return "argusgate".equals(platform.getName());
    }

    private void requireConfiguredProxy() {
        if (Boolean.TRUE.equals(platform.getIsProxyEnable()) && proxyAddress == null) {
            throw new IllegalStateException("Platform " + platform.getName()
                    + " requires an HTTP proxy, but zhimesh.proxy host/port is not configured");
        }
    }

    private void configureTransport(ChatModelBuilderProperties properties,
                                    Consumer<JdkHttpClientBuilder> configure) {
        boolean proxy = proxyAddress != null && Boolean.TRUE.equals(platform.getIsProxyEnable());
        if (!proxy && !isArgusGate()) {
            return;
        }
        JdkHttpClientBuilder transport = isArgusGate()
                ? new ArgusGateClientBuilder(properties)
                : JdkHttpClient.builder();
        if (proxy) {
            transport.httpClientBuilder(HttpClient.newBuilder().proxy(ProxySelector.of(proxyAddress)));
        }
        configure.accept(transport);
    }

    private static final class ArgusGateClientBuilder extends JdkHttpClientBuilder {
        private final String businessTrace = TraceContext.current();
        private final ChatModelBuilderProperties properties;

        private ArgusGateClientBuilder(ChatModelBuilderProperties properties) {
            this.properties = properties;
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
            String callId = properties.nextCallId();
            String gatewayTrace = "llm_" + callId;
            var headers = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
            headers.putAll(request.headers());
            headers.put(TraceContext.HEADER, List.of(gatewayTrace));
            log.info("ArgusGate businessTrace={} callId={} gatewayTrace={} recordUuid={}",
                    businessTrace, callId, gatewayTrace, properties.getCallId());
            return HttpRequest.builder().method(request.method()).url(request.url())
                    .headers(headers).body(request.body()).build();
        }
    }
}
