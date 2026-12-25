package com.pppp.zhimesh.knowledge;

import com.pppp.zhimesh.common.knowledge.remote.InternalKnowledgeHeaders;
import com.pppp.zhimesh.common.knowledge.remote.KnowledgeServiceProperties;
import com.pppp.zhimesh.common.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Authenticates service-to-service calls on {@code /internal/**} (S5-01).
 *
 * <p>Fails closed if the configured internal service token is blank, rejects
 * invalid/missing tokens via constant-time comparison, rejects unsupported
 * contract versions, rejects malformed or anonymous-admin identity headers, and
 * propagates traceId plus remaining request time budget.</p>
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class InternalServiceAuthFilter extends OncePerRequestFilter {

    private final KnowledgeServiceProperties properties;

    public InternalServiceAuthFilter(KnowledgeServiceProperties properties) {
        this.properties = properties;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path == null || !path.startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String expectedToken = properties.getInternalToken();
        String presentedToken = request.getHeader(InternalKnowledgeHeaders.SERVICE_TOKEN);
        if (!InternalKnowledgeHeaders.tokenMatches(expectedToken, presentedToken)) {
            log.warn("Rejected unauthenticated internal request path={}", request.getRequestURI());
            writeJsonError(response, HttpServletResponse.SC_UNAUTHORIZED, "UNAUTHORIZED",
                    "Invalid or missing internal service token");
            return;
        }

        String version = request.getHeader(InternalKnowledgeHeaders.CONTRACT_VERSION_HEADER);
        if (!InternalKnowledgeHeaders.CONTRACT_VERSION.equals(version)) {
            writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "UNSUPPORTED_CONTRACT_VERSION",
                    "Expected internal contract version " + InternalKnowledgeHeaders.CONTRACT_VERSION);
            return;
        }

        KnowledgePrincipal principal;
        try {
            principal = parsePrincipal(request);
        } catch (IllegalArgumentException invalid) {
            writeJsonError(response, HttpServletResponse.SC_UNAUTHORIZED, "INVALID_CALLER_IDENTITY",
                    invalid.getMessage());
            return;
        }

        String budgetHeader = request.getHeader(InternalKnowledgeHeaders.REMAINING_BUDGET_MS);
        if (StringUtils.isNotBlank(budgetHeader)) {
            try {
                long budgetMs = Long.parseLong(budgetHeader.trim());
                if (budgetMs <= 0) {
                    writeJsonError(response, HttpServletResponse.SC_REQUEST_TIMEOUT, "KNOWLEDGE_TIMEOUT",
                            "Remaining request budget is exhausted");
                    return;
                }
                request.setAttribute(InternalKnowledgeHeaders.DEADLINE_NANOS_ATTR,
                        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMs));
            } catch (NumberFormatException ignored) {
                writeJsonError(response, HttpServletResponse.SC_BAD_REQUEST, "INVALID_BUDGET",
                        "Invalid remaining budget header");
                return;
            }
        }

        request.setAttribute(InternalKnowledgeHeaders.VERIFIED_PRINCIPAL_ATTR, principal);
        String traceId = StringUtils.trimToNull(request.getHeader(InternalKnowledgeHeaders.TRACE_ID));
        if (traceId != null) {
            response.setHeader(InternalKnowledgeHeaders.TRACE_ID, traceId);
            try (TraceContext ignored = TraceContext.open(traceId)) {
                filterChain.doFilter(request, response);
            }
        } else {
            filterChain.doFilter(request, response);
        }
    }

    private static KnowledgePrincipal parsePrincipal(HttpServletRequest request) {
        String rawUserId = StringUtils.trimToNull(request.getHeader(InternalKnowledgeHeaders.CALLER_USER_ID));
        String userUuid = StringUtils.trimToNull(request.getHeader(InternalKnowledgeHeaders.CALLER_USER_UUID));
        boolean admin = "true".equalsIgnoreCase(
                StringUtils.trimToEmpty(request.getHeader(InternalKnowledgeHeaders.CALLER_ADMIN)));
        if (rawUserId == null) {
            if (admin) {
                throw new IllegalArgumentException("Anonymous caller cannot assert admin privileges");
            }
            return KnowledgePrincipal.anonymous();
        }
        long userId;
        try {
            userId = Long.parseLong(rawUserId);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Malformed caller user id");
        }
        if (userId <= 0) {
            throw new IllegalArgumentException("Caller user id must be positive");
        }
        return new KnowledgePrincipal(userId, userUuid, admin);
    }

    private static void writeJsonError(HttpServletResponse response, int status,
                                       String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"status\":\"FAILED\",\"failureCode\":\""
                + code + "\",\"failureMessage\":\"" + message + "\"}");
    }
}
