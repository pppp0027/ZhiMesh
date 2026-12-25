package com.pppp.zhimesh.common.knowledge.remote;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEmbeddingDto;
import com.pppp.zhimesh.contract.knowledge.dto.KbStarInfoResp;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunk;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunkSet;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.contract.knowledge.dto.KbStatistic;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * S5-01 internal HTTP adapter for {@link KnowledgeRetrievalPort}.
 *
 * <p>Propagates service token, contract version, verified caller identity,
 * traceId, and remaining time budget over {@code /internal/v1/knowledge/**}.
 * Translates timeouts, cancellations, auth denials, and connection errors into
 * recognizable failure codes so callers can degrade gracefully without breaking
 * non-knowledge chat.</p>
 */
@Slf4j
@Component
public class HttpKnowledgeRetrievalPort implements KnowledgeRetrievalPort, KnowledgeCatalog {

    public static final String RETRIEVE_PATH = "/internal/v1/knowledge/retrieve";
    public static final String EVALUATE_PATH = "/internal/v1/knowledge/evaluate";

    private final KnowledgeServiceProperties properties;
    private final ObjectMapper objectMapper;
    private volatile HttpClient httpClient;

    public HttpKnowledgeRetrievalPort(KnowledgeServiceProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    @Override
    public KnowledgeRetrievalResult retrieve(KnowledgeRetrievalRequest request) {
        String effectiveTrace = resolveTraceId(request == null ? null : request.traceId());
        RemoteOutcome outcome = postJson(RETRIEVE_PATH,
                request == null ? KnowledgePrincipal.anonymous() : request.principal(),
                request,
                effectiveTrace);
        if (!outcome.ok()) {
            return switch (outcome.errorCode()) {
                case "UNAUTHORIZED" -> KnowledgeRetrievalResult.unauthorized();
                default -> KnowledgeRetrievalResult.failed(List.of(), outcome.errorCode(), outcome.errorMessage());
            };
        }
        try {
            KnowledgeRetrievalResult parsed = objectMapper.readValue(outcome.body(), KnowledgeRetrievalResult.class);
            return parsed == null
                    ? KnowledgeRetrievalResult.failed(List.of(), "KNOWLEDGE_EMPTY_RESPONSE",
                    "Knowledge service returned empty response")
                    : parsed;
        } catch (Exception exception) {
            log.warn("Failed to deserialize knowledge retrieve response, traceId:{}", effectiveTrace, exception);
            return KnowledgeRetrievalResult.failed(List.of(), "KNOWLEDGE_PROTOCOL_ERROR",
                    "Invalid response payload from knowledge service");
        }
    }

    @Override
    public KnowledgeEvaluationResult evaluate(KnowledgeEvaluationRequest request) {
        String effectiveTrace = resolveTraceId(request == null ? null : request.traceId());
        RemoteOutcome outcome = postJson(EVALUATE_PATH,
                request == null ? KnowledgePrincipal.anonymous() : request.principal(),
                request,
                effectiveTrace);
        if (!outcome.ok()) {
            return switch (outcome.errorCode()) {
                case "UNAUTHORIZED" -> KnowledgeEvaluationResult.unauthorized();
                default -> KnowledgeEvaluationResult.failed(outcome.errorCode(), outcome.errorMessage());
            };
        }
        try {
            KnowledgeEvaluationResult parsed = objectMapper.readValue(outcome.body(), KnowledgeEvaluationResult.class);
            return parsed == null
                    ? KnowledgeEvaluationResult.failed("KNOWLEDGE_EMPTY_RESPONSE",
                    "Knowledge service returned empty response")
                    : parsed;
        } catch (Exception exception) {
            log.warn("Failed to deserialize knowledge evaluate response, traceId:{}", effectiveTrace, exception);
            return KnowledgeEvaluationResult.failed("KNOWLEDGE_PROTOCOL_ERROR",
                    "Invalid response payload from knowledge service");
        }
    }

    private RemoteOutcome postJson(String path, KnowledgePrincipal principal, Object body, String traceId) {
        String baseUrl = StringUtils.removeEnd(StringUtils.trimToEmpty(properties.getBaseUrl()), "/");
        if (StringUtils.isBlank(baseUrl)) {
            return RemoteOutcome.fail("KNOWLEDGE_CONFIG_ERROR", "Knowledge service base-url is not configured");
        }
        String token = properties.getInternalToken();
        if (StringUtils.isBlank(token)) {
            return RemoteOutcome.fail("KNOWLEDGE_CONFIG_ERROR", "Knowledge service internal-token is not configured");
        }
        long budgetMs = Math.max(50L, properties.getCallBudgetMs());
        long readTimeoutMs = Math.max(50L, Math.min(properties.getReadTimeoutMs(), budgetMs));

        byte[] payload;
        try {
            payload = objectMapper.writeValueAsBytes(body);
        } catch (Exception exception) {
            return RemoteOutcome.fail("KNOWLEDGE_SERIALIZATION_ERROR", "Failed to serialize knowledge request");
        }

        HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofMillis(readTimeoutMs))
                .header("Content-Type", "application/json")
                .header(InternalKnowledgeHeaders.SERVICE_TOKEN, token)
                .header(InternalKnowledgeHeaders.CONTRACT_VERSION_HEADER, InternalKnowledgeHeaders.CONTRACT_VERSION)
                .header(InternalKnowledgeHeaders.REMAINING_BUDGET_MS, String.valueOf(readTimeoutMs))
                .header(InternalKnowledgeHeaders.TRACE_ID, traceId)
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload));

        if (principal != null && principal.isAuthenticated()) {
            reqBuilder.header(InternalKnowledgeHeaders.CALLER_USER_ID, String.valueOf(principal.userId()));
            if (StringUtils.isNotBlank(principal.userUuid())) {
                reqBuilder.header(InternalKnowledgeHeaders.CALLER_USER_UUID, principal.userUuid());
            }
            reqBuilder.header(InternalKnowledgeHeaders.CALLER_ADMIN, String.valueOf(principal.admin()));
        } else {
            reqBuilder.header(InternalKnowledgeHeaders.CALLER_ADMIN, "false");
        }

        CompletableFuture<HttpResponse<String>> future = null;
        try {
            future = client().sendAsync(
                    reqBuilder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            HttpResponse<String> response = future.get(readTimeoutMs + 250L, TimeUnit.MILLISECONDS);
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return RemoteOutcome.success(response.body());
            }
            if (status == 422) {
                return RemoteOutcome.fail("BUSINESS_ERROR", response.body());
            }
            if (status == 401 || status == 403) {
                return RemoteOutcome.fail("UNAUTHORIZED", "Knowledge service rejected request identity");
            }
            return RemoteOutcome.fail("KNOWLEDGE_REMOTE_ERROR", "Knowledge service returned HTTP " + status);
        } catch (InterruptedException interrupted) {
            if (future != null) {
                future.cancel(true);
            }
            Thread.currentThread().interrupt();
            return RemoteOutcome.fail("KNOWLEDGE_CANCELLED", "Knowledge service call was cancelled");
        } catch (TimeoutException timeout) {
            if (future != null) {
                future.cancel(true);
            }
            return RemoteOutcome.fail("KNOWLEDGE_TIMEOUT", "Knowledge service retrieval timed out");
        } catch (ExecutionException execution) {
            Throwable cause = execution.getCause();
            if (cause instanceof HttpTimeoutException) {
                return RemoteOutcome.fail("KNOWLEDGE_TIMEOUT", "Knowledge service retrieval timed out");
            }
            log.warn("Knowledge service HTTP call failed, path:{}, traceId:{}, reason:{}",
                    path, traceId, cause == null ? execution.getMessage() : cause.getMessage());
            return RemoteOutcome.fail("KNOWLEDGE_UNAVAILABLE", "Knowledge service is unavailable");
        } catch (Exception exception) {
            log.warn("Knowledge service HTTP call failed, path:{}, traceId:{}, reason:{}",
                    path, traceId, exception.getMessage());
            return RemoteOutcome.fail("KNOWLEDGE_UNAVAILABLE", "Knowledge service is unavailable");
        }
    }

    private HttpClient client() {
        HttpClient existing = httpClient;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (httpClient == null) {
                long connectMs = Math.max(50L, properties.getConnectTimeoutMs());
                httpClient = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofMillis(connectMs))
                        .build();
            }
            return httpClient;
        }
    }

    private static String resolveTraceId(String requestTraceId) {
        if (StringUtils.isNotBlank(requestTraceId)) {
            return requestTraceId;
        }
        return StringUtils.defaultString(TraceContext.current());
    }

    private record RemoteOutcome(boolean ok, String body, String errorCode, String errorMessage) {
        static RemoteOutcome success(String body) {
            return new RemoteOutcome(true, body, null, null);
        }

        static RemoteOutcome fail(String code, String message) {
            return new RemoteOutcome(false, null, code, message);
        }
    }

    @Override
    public KnowledgeCatalog catalog() {
        return this;
    }

    private <T> T read(String path, Object request, TypeReference<T> type) {
        RemoteOutcome outcome = postJson(KnowledgeCatalog.PATH + path,
                KnowledgePrincipal.from(ThreadContext.getExistCurrentUser()), request, resolveTraceId(null));
        if (!outcome.ok()) {
            if ("BUSINESS_ERROR".equals(outcome.errorCode())) {
                throw new BaseException(ErrorEnum.getErrorEnum(outcome.errorMessage()));
            }
            throw new BaseException(ErrorEnum.B_SERVER_EXCEPTION);
        }
        try {
            return objectMapper.readValue(outcome.body(), type);
        } catch (java.io.IOException malformed) {
            throw new IllegalStateException("Invalid knowledge catalog response for " + path, malformed);
        }
    }

    @Override
    public KnowledgeBase detail(Detail detail) {
        return read("detail", detail, new TypeReference<>() {});
    }

    @Override
    public Page<KbInfoResp> search(Search search) {
        return read("search", search, new TypeReference<>() {});
    }

    @Override
    public Page<KbStarInfoResp> stars(Pagination stars) {
        return read("stars", stars, new TypeReference<>() {});
    }

    @Override
    public Page<KbItemDto> items(ItemSearch items) {
        return read("items", items, new TypeReference<>() {});
    }

    @Override
    public KnowledgeBaseItem item(Item item) {
        return read("item", item, new TypeReference<>() {});
    }

    @Override
    public List<KnowledgeBaseChunkSet> chunkSets(Item chunkSets) {
        return read("chunk-sets", chunkSets, new TypeReference<>() {});
    }

    @Override
    public List<KnowledgeBaseChunk> chunks(Chunks chunks) {
        return read("chunks", chunks, new TypeReference<>() {});
    }

    @Override
    public Page<KbItemEmbeddingDto> embeddings(Embeddings embeddings) {
        return read("embeddings", embeddings, new TypeReference<>() {});
    }

    @Override
    public Map<String, Object> graph(Graph graph) {
        return read("graph", graph, new TypeReference<>() {});
    }

    @Override
    public Set<String> readyKnowledgeBases(Collection<String> kbUuids) {
        return read("bm25-ready", kbUuids, new TypeReference<>() {});
    }

    @Override
    public List<KbItemEmbeddingDto> listByEmbeddingIds(List<String> ids) {
        return read("references", ids, new TypeReference<>() {});
    }

    @Override
    public List<KbInfoResp> listByIds(List<Long> ids) {
        return read("bindings", ids, new TypeReference<>() {});
    }

    @Override
    public List<Long> filterEnabledSystemIds(List<Long> ids) {
        return read("system-ids", ids, new TypeReference<>() {});
    }

    @Override
    public long countForTeam(Long teamId) {
        return read("team-count", teamId, new TypeReference<>() {});
    }

    @Override
    public KbStatistic statistics() {
        return read("statistics", Map.of(), new TypeReference<>() {});
    }
}
