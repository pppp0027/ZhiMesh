package com.pppp.zhimesh.common.indexing.port;
import com.pppp.zhimesh.common.knowledge.remote.KnowledgeServiceProperties;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingProgressResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_SERVER_EXCEPTION;

/**
 * S5-02 internal HTTP adapter for {@link IndexingTaskPort}.
 * Propagates verified identity, contract version, traceId, and {@code X-Operation-Id}
 * (idempotency key) so retries after timeouts return the original durable task.
 */
@Slf4j
@Component
public class HttpIndexingTaskPort implements IndexingTaskPort {

    public static final String SUBMIT_KB_PATH = "/internal/v1/knowledge/indexing/kb";
    public static final String SUBMIT_ITEMS_PATH = "/internal/v1/knowledge/indexing/items";
    public static final String PROGRESS_KB_PATH_PREFIX = "/internal/v1/knowledge/indexing/progress/kb/";
    public static final String PROGRESS_USER_PATH = "/internal/v1/knowledge/indexing/progress/user";
    public static final String OWNER_ACTIVE_PATH_PREFIX = "/internal/v1/knowledge/indexing/owner/";

    private final KnowledgeServiceProperties properties;
    private final ObjectMapper objectMapper;
    private volatile HttpClient httpClient;

    public HttpIndexingTaskPort(KnowledgeServiceProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    @Override
    public IndexingSubmissionResult submitKnowledgeBase(KnowledgeBaseIndexingCommand command) {
        return post(SUBMIT_KB_PATH, command.principal(), command, command.traceId(), "", IndexingSubmissionResult.class);
    }

    @Override
    public IndexingSubmissionResult submitItems(KnowledgeItemsIndexingCommand command) {
        return post(SUBMIT_ITEMS_PATH, command.principal(), command, command.traceId(),
                command.idempotencyKey(), IndexingSubmissionResult.class);
    }

    @Override
    public IndexingProgressResult checkKnowledgeBaseProgress(KnowledgePrincipal principal, String kbUuid) {
        String encoded = URLEncoder.encode(StringUtils.defaultString(kbUuid), StandardCharsets.UTF_8);
        return get(PROGRESS_KB_PATH_PREFIX + encoded, principal, TraceContext.current(), IndexingProgressResult.class);
    }

    @Override
    public IndexingProgressResult checkUserProgress(KnowledgePrincipal principal) {
        return get(PROGRESS_USER_PATH, principal, TraceContext.current(), IndexingProgressResult.class);
    }

    @Override
    public boolean isOwnerIndexing(Long ownerId) {
        if (ownerId == null || ownerId <= 0) {
            return false;
        }
        OwnerActiveResponse resp = get(OWNER_ACTIVE_PATH_PREFIX + ownerId + "/active",
                KnowledgePrincipal.anonymous(), TraceContext.current(), OwnerActiveResponse.class);
        return resp != null && resp.active();
    }

    private <T> T post(String path, KnowledgePrincipal principal, Object body,
                       String traceId, String operationId, Class<T> responseType) {
        String baseUrl = requireBaseUrl();
        String token = requireToken();
        long timeoutMs = effectiveTimeoutMs();
        try {
            byte[] payload = objectMapper.writeValueAsBytes(body);
            HttpRequest.Builder req = baseRequest(baseUrl + path, token, principal, traceId, timeoutMs)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload));
            if (StringUtils.isNotBlank(operationId)) {
                req.header(InternalKnowledgeHeaders.OPERATION_ID, operationId.trim());
            }
            HttpResponse<String> response = client().send(req.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return decodeResponse(path, response, responseType);
        } catch (BaseException base) {
            throw base;
        } catch (Exception exception) {
            log.warn("Remote indexing POST failed, path:{}, operationId:{}", path, operationId, exception);
            throw new IllegalStateException("Knowledge indexing call failed: " + path, exception);
        }
    }

    private <T> T get(String path, KnowledgePrincipal principal, String traceId, Class<T> responseType) {
        String baseUrl = requireBaseUrl();
        String token = requireToken();
        long timeoutMs = effectiveTimeoutMs();
        try {
            HttpRequest req = baseRequest(baseUrl + path, token, principal, traceId, timeoutMs)
                    .GET()
                    .build();
            HttpResponse<String> response = client().send(req,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return decodeResponse(path, response, responseType);
        } catch (BaseException base) {
            throw base;
        } catch (Exception exception) {
            log.warn("Remote indexing GET failed, path:{}", path, exception);
            throw new IllegalStateException("Knowledge indexing query failed: " + path, exception);
        }
    }

    private <T> T decodeResponse(String path, HttpResponse<String> response, Class<T> responseType) throws Exception {
        int status = response.statusCode();
        if (status >= 200 && status < 300) {
            return objectMapper.readValue(response.body(), responseType);
        }
        if (status == 401 || status == 403) {
            throw new SecurityException("Knowledge service denied indexing request on " + path + " (HTTP " + status + ")");
        }
        log.warn("Knowledge indexing returned non-2xx, path:{}, status:{}", path, status);
        throw new BaseException(B_SERVER_EXCEPTION);
    }

    private HttpRequest.Builder baseRequest(String url, String token, KnowledgePrincipal principal,
                                            String traceId, long timeoutMs) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeoutMs))
                .header(InternalKnowledgeHeaders.SERVICE_TOKEN, token)
                .header(InternalKnowledgeHeaders.CONTRACT_VERSION_HEADER, InternalKnowledgeHeaders.CONTRACT_VERSION)
                .header(InternalKnowledgeHeaders.REMAINING_BUDGET_MS, String.valueOf(timeoutMs))
                .header(InternalKnowledgeHeaders.TRACE_ID, StringUtils.defaultString(traceId));
        if (principal != null && principal.isAuthenticated()) {
            builder.header(InternalKnowledgeHeaders.CALLER_USER_ID, String.valueOf(principal.userId()));
            if (StringUtils.isNotBlank(principal.userUuid())) {
                builder.header(InternalKnowledgeHeaders.CALLER_USER_UUID, principal.userUuid());
            }
            builder.header(InternalKnowledgeHeaders.CALLER_ADMIN, String.valueOf(principal.admin()));
        } else {
            builder.header(InternalKnowledgeHeaders.CALLER_ADMIN, "false");
        }
        return builder;
    }

    private String requireBaseUrl() {
        String baseUrl = StringUtils.removeEnd(StringUtils.trimToEmpty(properties.getBaseUrl()), "/");
        if (StringUtils.isBlank(baseUrl)) {
            throw new IllegalStateException("zhimesh.knowledge.base-url is not configured");
        }
        return baseUrl;
    }

    private String requireToken() {
        String token = properties.getInternalToken();
        if (StringUtils.isBlank(token)) {
            throw new IllegalStateException("zhimesh.knowledge.internal-token is not configured");
        }
        return token;
    }

    private long effectiveTimeoutMs() {
        return Math.max(50L, Math.min(properties.getReadTimeoutMs(), properties.getCallBudgetMs()));
    }

    private HttpClient client() {
        HttpClient existing = httpClient;
        if (existing != null) {
            return existing;
        }
        synchronized (this) {
            if (httpClient == null) {
                httpClient = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofMillis(Math.max(50L, properties.getConnectTimeoutMs())))
                        .build();
            }
            return httpClient;
        }
    }

    public record OwnerActiveResponse(boolean active) {
    }
}
