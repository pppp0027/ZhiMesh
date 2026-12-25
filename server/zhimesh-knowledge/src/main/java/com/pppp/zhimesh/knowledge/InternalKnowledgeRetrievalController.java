package com.pppp.zhimesh.knowledge;

import com.pppp.zhimesh.common.knowledge.remote.HttpKnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.InternalKnowledgeHeaders;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.common.knowledge.retrieval.LocalKnowledgeRetrievalPort;
import com.pppp.zhimesh.kernel.trace.TraceContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * Internal v1 read-only knowledge retrieval controller (S5-01).
 *
 * <p>Always enforces the verified identity established by {@link InternalServiceAuthFilter}
 * and rejects any conflicting principal asserted in the JSON payload.</p>
 */
@Slf4j
@RestController
public class InternalKnowledgeRetrievalController {

    private final LocalKnowledgeRetrievalPort localPort;

    public InternalKnowledgeRetrievalController(LocalKnowledgeRetrievalPort localPort) {
        this.localPort = localPort;
    }

    @PostMapping(HttpKnowledgeRetrievalPort.RETRIEVE_PATH)
    public ResponseEntity<KnowledgeRetrievalResult> retrieve(@RequestBody KnowledgeRetrievalRequest request,
                                                             HttpServletRequest httpRequest) {
        if (isBudgetExhausted(httpRequest)) {
            return ResponseEntity.status(HttpStatus.REQUEST_TIMEOUT)
                    .body(KnowledgeRetrievalResult.failed(
                            java.util.List.of(), "KNOWLEDGE_TIMEOUT", "Request budget exhausted before retrieval"));
        }
        KnowledgePrincipal verified = verifiedPrincipal(httpRequest);
        if (hasPrincipalMismatch(verified, request.principal())) {
            log.warn("Rejected spoofed caller principal on retrieve, headerUser={}, bodyUser={}",
                    verified.userId(), request.principal().userId());
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(KnowledgeRetrievalResult.unauthorized());
        }
        KnowledgeRetrievalRequest bound = KnowledgeRetrievalRequest.builder()
                .principal(verified)
                .candidateKbIds(request.candidateKbIds())
                .allowedSystemKbIds(request.allowedSystemKbIds())
                .candidateKbUuids(request.candidateKbUuids())
                .rawQuery(request.rawQuery())
                .query(request.query())
                .strategy(request.strategy())
                .traceId(StringUtils.defaultIfBlank(request.traceId(), TraceContext.current()))
                .build();
        return ResponseEntity.ok(localPort.retrieve(bound));
    }

    @PostMapping(HttpKnowledgeRetrievalPort.EVALUATE_PATH)
    public ResponseEntity<KnowledgeEvaluationResult> evaluate(@RequestBody KnowledgeEvaluationRequest request,
                                                              HttpServletRequest httpRequest) {
        if (isBudgetExhausted(httpRequest)) {
            return ResponseEntity.status(HttpStatus.REQUEST_TIMEOUT)
                    .body(KnowledgeEvaluationResult.failed("KNOWLEDGE_TIMEOUT", "Request budget exhausted before evaluation"));
        }
        KnowledgePrincipal verified = verifiedPrincipal(httpRequest);
        if (hasPrincipalMismatch(verified, request.principal())) {
            log.warn("Rejected spoofed caller principal on evaluate, headerUser={}, bodyUser={}",
                    verified.userId(), request.principal().userId());
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(KnowledgeEvaluationResult.unauthorized());
        }
        KnowledgeEvaluationRequest bound = KnowledgeEvaluationRequest.builder()
                .principal(verified)
                .kbUuid(request.kbUuid())
                .question(request.question())
                .routes(request.routes())
                .intentRouting(request.intentRouting())
                .useReranker(request.useReranker())
                .maxResults(request.maxResults())
                .maxInputTokens(request.maxInputTokens())
                .includeQueryEmbedding(request.includeQueryEmbedding())
                .traceId(StringUtils.defaultIfBlank(request.traceId(), TraceContext.current()))
                .build();
        return ResponseEntity.ok(localPort.evaluate(bound));
    }

    private static KnowledgePrincipal verifiedPrincipal(HttpServletRequest httpRequest) {
        Object attr = httpRequest.getAttribute(InternalKnowledgeHeaders.VERIFIED_PRINCIPAL_ATTR);
        return attr instanceof KnowledgePrincipal principal ? principal : KnowledgePrincipal.anonymous();
    }

    private static boolean hasPrincipalMismatch(KnowledgePrincipal verified, KnowledgePrincipal claimed) {
        if (claimed == null) {
            return false;
        }
        if (!Objects.equals(verified.userId(), claimed.userId())) {
            return true;
        }
        if (verified.admin() != claimed.admin()) {
            return true;
        }
        return StringUtils.isNotBlank(verified.userUuid())
                && StringUtils.isNotBlank(claimed.userUuid())
                && !verified.userUuid().equals(claimed.userUuid());
    }

    private static boolean isBudgetExhausted(HttpServletRequest httpRequest) {
        Object deadline = httpRequest.getAttribute(InternalKnowledgeHeaders.DEADLINE_NANOS_ATTR);
        return deadline instanceof Long nanos && System.nanoTime() >= nanos;
    }
}
