package com.pppp.zhimesh.common.knowledge.remote;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Shared internal HTTP contract headers and constant-time service-token checks
 * between core and the standalone {@code zhimesh-knowledge} service (S5-01).
 */
public final class InternalKnowledgeHeaders {

    public static final String CONTRACT_VERSION = "v1";

    public static final String SERVICE_TOKEN = "X-Internal-Service-Token";
    public static final String CONTRACT_VERSION_HEADER = "X-Internal-Contract-Version";
    public static final String CALLER_USER_ID = "X-Caller-User-Id";
    public static final String CALLER_USER_UUID = "X-Caller-User-Uuid";
    public static final String CALLER_ADMIN = "X-Caller-Admin";
    public static final String REMAINING_BUDGET_MS = "X-Remaining-Budget-Ms";
    public static final String OPERATION_ID = "X-Operation-Id";
    public static final String TRACE_ID = "X-Trace-Id";

    public static final String VERIFIED_PRINCIPAL_ATTR = InternalKnowledgeHeaders.class.getName() + ".verifiedPrincipal";
    public static final String DEADLINE_NANOS_ATTR = InternalKnowledgeHeaders.class.getName() + ".deadlineNanos";

    private InternalKnowledgeHeaders() {
    }

    /** Constant-time comparison rejecting blank expected or presented tokens. */
    public static boolean tokenMatches(String expected, String presented) {
        if (expected == null || expected.isBlank() || presented == null || presented.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }
}
