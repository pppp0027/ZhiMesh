package com.pppp.zhimesh.platform.gateway;

import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.platform.entity.AiModel;
import com.pppp.zhimesh.platform.entity.ModelPlatform;
import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import com.pppp.zhimesh.platform.util.GatewayApiKeyCipher;
import com.pppp.zhimesh.platform.vo.ChatModelBuilderProperties;
import dev.langchain4j.http.client.HttpRequest;
import dev.langchain4j.http.client.SuccessfulHttpResponse;
import dev.langchain4j.http.client.jdk.JdkHttpClient;
import dev.langchain4j.http.client.jdk.JdkHttpClientBuilder;
import dev.langchain4j.http.client.sse.ServerSentEventListener;
import dev.langchain4j.http.client.sse.ServerSentEventParser;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.image.ImageModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.model.openai.OpenAiImageModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * Unified OpenAI-compatible gateway client factory shared across {@code core},
 * {@code knowledge}, and {@code indexing-worker}.
 *
 * <p>Consolidates AES API-key decryption, strict proxy enforcement, per-call
 * child trace propagation ({@code X-Trace-Id: llm_<callId>}), retry policy
 * ({@code maxRetries = 0} for ArgusGate), custom headers, and endpoint URL
 * normalization across chat (sync/streaming), embedding, rerank, image_gen,
 * and catalog sync endpoints.</p>
 */
@Slf4j
public final class GatewayClientFactory {

    private GatewayClientFactory() {
    }

    public static String requireDecryptedApiKey(ModelPlatform platform) {
        String decrypted = decryptApiKey(platform);
        if (StringUtils.isBlank(decrypted)) {
            throw new BaseException(ErrorEnum.B_LLM_SECRET_KEY_NOT_SET);
        }
        return decrypted;
    }

    public static String decryptApiKey(ModelPlatform platform) {
        if (platform == null || StringUtils.isBlank(platform.getApiKey())) {
            return "";
        }
        return GatewayApiKeyCipher.decrypt(platform.getApiKey());
    }

    public static void requireConfiguredProxy(ModelPlatform platform, InetSocketAddress proxyAddress) {
        if (platform != null && Boolean.TRUE.equals(platform.getIsProxyEnable()) && proxyAddress == null) {
            throw new IllegalStateException("Platform " + platform.getName()
                    + " requires an HTTP proxy, but zhimesh.proxy host/port is not configured");
        }
    }

    public static Map<String, String> resolveCustomHeaders(ModelPlatform platform,
                                                           Map<String, String> extraHeaders) {
        Map<String, String> merged = new LinkedHashMap<>();
        if (platform != null) {
            ModelPlatformConfig config = platform.getEffectiveConfig();
            if (config.getCustomHeaders() != null) {
                config.getCustomHeaders().forEach((k, v) -> {
                    if (StringUtils.isNotBlank(k) && v != null) {
                        merged.put(k.strip(), v);
                    }
                });
            }
        }
        if (extraHeaders != null) {
            extraHeaders.forEach((k, v) -> {
                if (StringUtils.isNotBlank(k) && v != null) {
                    merged.put(k.strip(), v);
                }
            });
        }
        return merged;
    }

    /**
     * Joins {@code baseUrl} and {@code path} cleanly without ever producing {@code /v1/v1/...}.
     */
    public static String resolveEndpointUrl(String baseUrl, String path, boolean ensureV1Prefix) {
        String cleanBase = StringUtils.removeEnd(StringUtils.trimToEmpty(baseUrl), "/");
        String cleanPath = StringUtils.trimToEmpty(path);
        if (!cleanPath.startsWith("/")) {
            cleanPath = "/" + cleanPath;
        }
        boolean baseEndsWithV1 = cleanBase.endsWith("/v1");
        boolean pathStartsWithV1 = cleanPath.equals("/v1") || cleanPath.startsWith("/v1/");
        if (baseEndsWithV1 && pathStartsWithV1) {
            cleanPath = cleanPath.substring("/v1".length());
            if (cleanPath.isEmpty()) {
                cleanPath = "/";
            }
        } else if (ensureV1Prefix && !baseEndsWithV1 && !pathStartsWithV1) {
            cleanPath = "/v1" + cleanPath;
        }
        return cleanBase + cleanPath;
    }

    public static ChatModel buildSyncChatModel(AiModel aiModel,
                                               ModelPlatform platform,
                                               ChatModelBuilderProperties properties,
                                               InetSocketAddress proxyAddress,
                                               Map<String, String> extraHeaders) {
        String apiKey = requireDecryptedApiKey(platform);
        requireConfiguredProxy(platform, proxyAddress);
        ChatModelBuilderProperties effective = properties == null ? new ChatModelBuilderProperties() : properties;
        ModelPlatformConfig config = platform.getEffectiveConfig();
        int maxRetries = config.isArgusGateFor(platform)
                ? config.effectiveMaxRetries(platform)
                : effective.getMaxRetriesWithDefault(config.effectiveMaxRetries(platform));
        Duration timeout = effective.getTimeoutWithDefault(Duration.ofSeconds(config.effectiveTimeoutSeconds()));

        OpenAiChatModel.OpenAiChatModelBuilder builder = OpenAiChatModel.builder()
                .baseUrl(platform.getBaseUrl())
                .modelName(aiModel.getName())
                .temperature(effective.getTemperatureWithDefault(0.7))
                .maxRetries(maxRetries)
                .timeout(timeout)
                .apiKey(apiKey);
        if (StringUtils.isNotBlank(effective.getReasoningEffort())) {
            builder.reasoningEffort(effective.getReasoningEffort());
        }
        if (Boolean.TRUE.equals(effective.getReturnThinking())) {
            builder.returnThinking(true);
            builder.sendThinking(true);
        }
        configureTransport(platform, effective, proxyAddress, builder::httpClientBuilder);
        builder.customHeaders(TraceContext.headers(resolveCustomHeaders(platform, extraHeaders)));
        return builder.build();
    }

    public static StreamingChatModel buildStreamingChatModel(AiModel aiModel,
                                                             ModelPlatform platform,
                                                             ChatModelBuilderProperties properties,
                                                             InetSocketAddress proxyAddress,
                                                             Map<String, String> extraHeaders) {
        String apiKey = requireDecryptedApiKey(platform);
        requireConfiguredProxy(platform, proxyAddress);
        ChatModelBuilderProperties effective = properties == null ? new ChatModelBuilderProperties() : properties;
        ModelPlatformConfig config = platform.getEffectiveConfig();
        Duration timeout = effective.getTimeoutWithDefault(Duration.ofSeconds(config.effectiveTimeoutSeconds()));

        OpenAiStreamingChatModel.OpenAiStreamingChatModelBuilder builder = OpenAiStreamingChatModel.builder()
                .baseUrl(platform.getBaseUrl())
                .modelName(aiModel.getName())
                .temperature(effective.getTemperatureWithDefault(0.7))
                .apiKey(apiKey)
                .timeout(timeout);
        if (StringUtils.isNotBlank(effective.getReasoningEffort())) {
            builder.reasoningEffort(effective.getReasoningEffort());
        }
        if (Boolean.TRUE.equals(effective.getReturnThinking())) {
            builder.returnThinking(true);
            builder.sendThinking(true);
        }
        configureTransport(platform, effective, proxyAddress, builder::httpClientBuilder);
        builder.customHeaders(TraceContext.headers(resolveCustomHeaders(platform, extraHeaders)));
        return builder.build();
    }

    public static EmbeddingModel buildEmbeddingModel(AiModel aiModel,
                                                     ModelPlatform platform,
                                                     InetSocketAddress proxyAddress,
                                                     Map<String, String> extraHeaders) {
        String apiKey = requireDecryptedApiKey(platform);
        requireConfiguredProxy(platform, proxyAddress);
        ModelPlatformConfig config = platform.getEffectiveConfig();

        OpenAiEmbeddingModel.OpenAiEmbeddingModelBuilder builder = OpenAiEmbeddingModel.builder()
                .baseUrl(platform.getBaseUrl())
                .modelName(aiModel.getName())
                .apiKey(apiKey)
                .maxRetries(config.effectiveMaxRetries(platform))
                .timeout(Duration.ofSeconds(config.effectiveTimeoutSeconds()))
                .customHeaders(TraceContext.headers(resolveCustomHeaders(platform, extraHeaders)));
        Integer dimension = aiModel.getEmbeddingDimension();
        if (dimension != null && dimension > 0) {
            builder.dimensions(dimension);
        }
        if (proxyAddress != null && Boolean.TRUE.equals(platform.getIsProxyEnable())) {
            HttpClient.Builder httpClientBuilder = HttpClient.newBuilder().proxy(ProxySelector.of(proxyAddress));
            builder.httpClientBuilder(JdkHttpClient.builder().httpClientBuilder(httpClientBuilder));
        }
        return builder.build();
    }

    public static ImageModel buildImageModel(AiModel aiModel,
                                             ModelPlatform platform,
                                             String userUuid,
                                             String size,
                                             String quality,
                                             InetSocketAddress proxyAddress,
                                             Map<String, String> extraHeaders) {
        String apiKey = requireDecryptedApiKey(platform);
        requireConfiguredProxy(platform, proxyAddress);
        ModelPlatformConfig config = platform.getEffectiveConfig();

        OpenAiImageModel.OpenAiImageModelBuilder builder = OpenAiImageModel.builder()
                .baseUrl(platform.getBaseUrl())
                .modelName(aiModel.getName())
                .apiKey(apiKey)
                .user(userUuid)
                .size(Objects.toString(StringUtils.trimToNull(size), "1024x1024"))
                .quality(Objects.toString(StringUtils.trimToNull(quality), "medium"))
                .timeout(Duration.ofSeconds(config.effectiveTimeoutSeconds()))
                .maxRetries(config.effectiveMaxRetries(platform))
                .customHeaders(TraceContext.headers(resolveCustomHeaders(platform, extraHeaders)))
                .logRequests(true)
                .logResponses(true);
        if (proxyAddress != null && Boolean.TRUE.equals(platform.getIsProxyEnable())) {
            HttpClient.Builder httpClientBuilder = HttpClient.newBuilder().proxy(ProxySelector.of(proxyAddress));
            builder.httpClientBuilder(JdkHttpClient.builder().httpClientBuilder(httpClientBuilder));
        }
        return builder.build();
    }

    public static HttpClient buildJdkHttpClient(ModelPlatform platform,
                                                InetSocketAddress proxyAddress,
                                                Duration connectTimeout) {
        requireConfiguredProxy(platform, proxyAddress);
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(connectTimeout == null ? Duration.ofSeconds(5) : connectTimeout);
        if (proxyAddress != null && platform != null && Boolean.TRUE.equals(platform.getIsProxyEnable())) {
            builder.proxy(ProxySelector.of(proxyAddress));
        }
        return builder.build();
    }

    private static void configureTransport(ModelPlatform platform,
                                           ChatModelBuilderProperties properties,
                                           InetSocketAddress proxyAddress,
                                           Consumer<JdkHttpClientBuilder> configure) {
        boolean proxy = proxyAddress != null && Boolean.TRUE.equals(platform.getIsProxyEnable());
        ModelPlatformConfig config = platform.getEffectiveConfig();
        String tracePrefix = config.effectiveTraceChildPrefix(platform);
        boolean childTrace = StringUtils.isNotBlank(tracePrefix);
        if (!proxy && !childTrace) {
            return;
        }
        JdkHttpClientBuilder transport = childTrace
                ? new GatewayTracedHttpClientBuilder(properties, tracePrefix)
                : JdkHttpClient.builder();
        if (proxy) {
            transport.httpClientBuilder(HttpClient.newBuilder().proxy(ProxySelector.of(proxyAddress)));
        }
        configure.accept(transport);
    }

    /**
     * Allocates exactly one child trace ({@code <prefix><callId>}) at the HTTP boundary,
     * including when a LangChain4j client instance is reused across multiple calls.
     */
    private static final class GatewayTracedHttpClientBuilder extends JdkHttpClientBuilder {
        private final String businessTrace = TraceContext.current();
        private final ChatModelBuilderProperties properties;
        private final String tracePrefix;

        private GatewayTracedHttpClientBuilder(ChatModelBuilderProperties properties, String tracePrefix) {
            this.properties = properties;
            this.tracePrefix = tracePrefix;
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
            String gatewayTrace = tracePrefix + callId;
            var headers = new TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER);
            headers.putAll(request.headers());
            headers.put(TraceContext.HEADER, List.of(gatewayTrace));
            log.info("Gateway businessTrace={} callId={} gatewayTrace={} recordUuid={}",
                    businessTrace, callId, gatewayTrace, properties.getCallId());
            return HttpRequest.builder().method(request.method()).url(request.url())
                    .headers(headers).body(request.body()).build();
        }
    }
}
