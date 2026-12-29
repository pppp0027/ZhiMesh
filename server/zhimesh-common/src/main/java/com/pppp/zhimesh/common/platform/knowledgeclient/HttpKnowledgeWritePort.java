package com.pppp.zhimesh.common.platform.knowledgeclient;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pppp.zhimesh.common.platform.config.KnowledgeServiceProperties;
import com.pppp.zhimesh.common.platform.config.ThreadContext;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths.BooleanResult;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths.KeyRequest;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths.StarRequest;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgePaths.UploadCheck;
import com.pppp.zhimesh.contract.knowledge.dto.KbEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbItemEditReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbTransferReq;
import com.pppp.zhimesh.contract.knowledge.dto.KbUploadResult;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseItem;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import com.pppp.zhimesh.contract.knowledge.write.KnowledgeWritePort;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import com.pppp.zhimesh.kernel.exception.BaseException;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import com.pppp.zhimesh.kernel.util.UuidUtil;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import static com.pppp.zhimesh.kernel.enums.ErrorEnum.B_SERVER_EXCEPTION;

/**
 * S5-02 internal HTTP adapter for JSON knowledge-base and document lifecycle writes.
 *
 * <p>Multipart uploads are coordinated in core via {@link KnowledgeDocumentUploadCoordinator},
 * keeping this adapter completely decoupled from {@code zhimesh-knowledge-core}.</p>
 */
@Slf4j
@Component
public class HttpKnowledgeWritePort implements KnowledgeWritePort {

    public static final String SAVE_KB_PATH = InternalKnowledgePaths.SAVE_KB_PATH;
    public static final String SAVE_ITEM_PATH = InternalKnowledgePaths.SAVE_ITEM_PATH;
    public static final String DELETE_KB_PATH_PREFIX = InternalKnowledgePaths.DELETE_KB_PATH_PREFIX;
    public static final String DELETE_ITEM_PATH_PREFIX = InternalKnowledgePaths.DELETE_ITEM_PATH_PREFIX;
    public static final String TRANSFER_KB_PATH = InternalKnowledgePaths.TRANSFER_KB_PATH;
    public static final String KEY_PATH = InternalKnowledgePaths.KEY_PATH;
    public static final String UPLOAD_CHECK = InternalKnowledgePaths.UPLOAD_CHECK;
    public static final String STORE_DOCUMENT = InternalKnowledgePaths.STORE_DOCUMENT;
    public static final String TOGGLE_STAR = InternalKnowledgePaths.TOGGLE_STAR;

    private final KnowledgeServiceProperties properties;
    private final KnowledgeDocumentUploadCoordinator uploadCoordinator;
    private final ObjectMapper objectMapper;
    private volatile HttpClient httpClient;

    public HttpKnowledgeWritePort(KnowledgeServiceProperties properties, ObjectMapper objectMapper) {
        this(properties, null, objectMapper);
    }

    @Autowired
    public HttpKnowledgeWritePort(KnowledgeServiceProperties properties,
                                  @Autowired(required = false) KnowledgeDocumentUploadCoordinator uploadCoordinator,
                                  ObjectMapper objectMapper) {
        this.properties = properties;
        this.uploadCoordinator = uploadCoordinator;
        this.objectMapper = objectMapper.copy()
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    @Override
    public KnowledgeBase saveOrUpdateKnowledgeBase(KbEditReq req, boolean userWorkspaceOnly) {
        String path = SAVE_KB_PATH + "?userWorkspaceOnly=" + userWorkspaceOnly;
        return send("POST", path, req, KnowledgeBase.class);
    }

    @Override
    public ZhiMeshFile uploadDocument(String kbUuid, Boolean indexAfterUpload, MultipartFile doc,
                                      List<String> indexTypes, boolean userWorkspaceOnly) {
        if (uploadCoordinator == null) {
            throw new IllegalStateException("KnowledgeDocumentUploadCoordinator is not configured");
        }
        return uploadCoordinator.uploadDocument(kbUuid, indexAfterUpload, doc, indexTypes, userWorkspaceOnly);
    }

    @Override
    public List<KbUploadResult> uploadDocuments(String kbUuid, Boolean indexAfterUpload, MultipartFile[] docs,
                                                List<String> indexTypes, boolean userWorkspaceOnly) {
        if (uploadCoordinator == null) {
            throw new IllegalStateException("KnowledgeDocumentUploadCoordinator is not configured");
        }
        return uploadCoordinator.uploadDocuments(kbUuid, indexAfterUpload, docs, indexTypes, userWorkspaceOnly);
    }

    @Override
    public KnowledgeBaseItem saveOrUpdateItem(KbItemEditReq req, boolean userWorkspaceOnly) {
        String path = SAVE_ITEM_PATH + "?userWorkspaceOnly=" + userWorkspaceOnly;
        return send("POST", path, req, KnowledgeBaseItem.class);
    }

    @Override
    public boolean deleteKnowledgeBase(String kbUuid, boolean userWorkspaceOnly) {
        String encoded = URLEncoder.encode(StringUtils.defaultString(kbUuid), StandardCharsets.UTF_8);
        String path = DELETE_KB_PATH_PREFIX + encoded + "?userWorkspaceOnly=" + userWorkspaceOnly;
        BooleanResult resp = send("DELETE", path, null, BooleanResult.class);
        return resp != null && resp.ok();
    }

    @Override
    public boolean deleteItem(String itemUuid, boolean userWorkspaceOnly) {
        String encoded = URLEncoder.encode(StringUtils.defaultString(itemUuid), StandardCharsets.UTF_8);
        String path = DELETE_ITEM_PATH_PREFIX + encoded + "?userWorkspaceOnly=" + userWorkspaceOnly;
        BooleanResult resp = send("DELETE", path, null, BooleanResult.class);
        return resp != null && resp.ok();
    }

    @Override
    public KnowledgeBase transferKnowledgeBase(KbTransferReq req) {
        return send("POST", TRANSFER_KB_PATH, req, KnowledgeBase.class);
    }

    private <T> T send(String method, String path, Object body, Class<T> responseType) {
        String baseUrl = StringUtils.removeEnd(StringUtils.trimToEmpty(properties.getBaseUrl()), "/");
        if (StringUtils.isBlank(baseUrl)) {
            throw new IllegalStateException("zhimesh.knowledge.base-url is not configured");
        }
        String token = properties.getInternalToken();
        if (StringUtils.isBlank(token)) {
            throw new IllegalStateException("zhimesh.knowledge.internal-token is not configured");
        }
        String operationId = UuidUtil.createShort();
        long timeoutMs = Math.max(50L, Math.min(properties.getReadTimeoutMs(), properties.getCallBudgetMs()));
        try {
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(Duration.ofMillis(timeoutMs))
                    .header(InternalKnowledgeHeaders.SERVICE_TOKEN, token)
                    .header(InternalKnowledgeHeaders.CONTRACT_VERSION_HEADER, InternalKnowledgeHeaders.CONTRACT_VERSION)
                    .header(InternalKnowledgeHeaders.OPERATION_ID, operationId)
                    .header(InternalKnowledgeHeaders.REMAINING_BUDGET_MS, String.valueOf(timeoutMs))
                    .header(InternalKnowledgeHeaders.TRACE_ID, StringUtils.defaultString(TraceContext.current()));
            User current = ThreadContext.getCurrentUser();
            if (current != null && current.getId() != null && current.getId() > 0) {
                req.header(InternalKnowledgeHeaders.CALLER_USER_ID, String.valueOf(current.getId()));
                if (StringUtils.isNotBlank(current.getUuid())) {
                    req.header(InternalKnowledgeHeaders.CALLER_USER_UUID, current.getUuid());
                }
                req.header(InternalKnowledgeHeaders.CALLER_ADMIN, String.valueOf(Boolean.TRUE.equals(current.getIsAdmin())));
            } else {
                req.header(InternalKnowledgeHeaders.CALLER_ADMIN, "false");
            }
            if ("DELETE".equals(method)) {
                req.DELETE();
            } else {
                byte[] payload = objectMapper.writeValueAsBytes(body);
                req.header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(payload));
            }
            HttpResponse<String> response = client().send(req.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            if (status >= 200 && status < 300) {
                return objectMapper.readValue(response.body(), responseType);
            }
            if (status == 422) {
                throw new BaseException(ErrorEnum.getErrorEnum(response.body()));
            }
            if (status == 401 || status == 403) {
                throw new SecurityException("Knowledge service denied write on " + path + " (HTTP " + status + ")");
            }
            log.warn("Knowledge write returned non-2xx, method:{}, path:{}, operationId:{}, status:{}",
                    method, path, operationId, status);
            throw new BaseException(B_SERVER_EXCEPTION);
        } catch (BaseException | SecurityException propagated) {
            throw propagated;
        } catch (Exception exception) {
            log.warn("Remote knowledge write failed, method:{}, path:{}, operationId:{}",
                    method, path, operationId, exception);
            throw new IllegalStateException("Knowledge write call failed: " + path, exception);
        }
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

    @Override
    public void rotateKey(String kbUuid, String encryptedKey) {
        send("POST", KEY_PATH + "rotate", new KeyRequest(kbUuid, encryptedKey), BooleanResult.class);
    }

    @Override
    public KeyOwner validateKey(String encryptedKey) {
        return send("POST", KEY_PATH + "validate", new KeyRequest(null, encryptedKey), KeyOwner.class);
    }

    @Override
    public KeyState keyState(String kbUuid, boolean requireManage) {
        String path = KEY_PATH + (requireManage ? "reveal" : "info");
        return send("POST", path, new KeyRequest(kbUuid, null), KeyState.class);
    }

    @Override
    public void checkUpload(String kbUuid, boolean userWorkspaceOnly) {
        send("POST", UPLOAD_CHECK, new UploadCheck(kbUuid, userWorkspaceOnly), BooleanResult.class);
    }

    @Override
    public void storeDocument(ParsedDocument document) {
        send("POST", STORE_DOCUMENT, document, BooleanResult.class);
    }

    @Override
    public boolean toggleStar(String kbUuid) {
        return send("POST", TOGGLE_STAR, new StarRequest(kbUuid), BooleanResult.class).ok();
    }
}
