package com.pppp.zhimesh.common.knowledge.remote;
import com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller;

import com.pppp.zhimesh.contract.knowledge.retrieval.CallerAwareKnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import com.pppp.zhimesh.common.knowledge.retrieval.LocalKnowledgeRetrievalPort;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * Primary {@link KnowledgeRetrievalPort} router (S5-01).
 *
 * <p>Defaults to {@link LocalKnowledgeRetrievalPort} so monolith deployments and
 * instant rollback require only flipping {@code zhimesh.knowledge.mode=local}
 * (or per-caller overrides under {@code zhimesh.knowledge.retrieval-callers.*}).</p>
 */
@Primary
@Service
public class RoutingKnowledgeRetrievalPort implements CallerAwareKnowledgeRetrievalPort {

    private final LocalKnowledgeRetrievalPort localPort;
    private final HttpKnowledgeRetrievalPort remotePort;
    private final KnowledgeServiceProperties properties;

    public RoutingKnowledgeRetrievalPort(LocalKnowledgeRetrievalPort localPort,
                                         HttpKnowledgeRetrievalPort remotePort,
                                         KnowledgeServiceProperties properties) {
        this.localPort = localPort;
        this.remotePort = remotePort;
        this.properties = properties;
    }

    @Override
    public KnowledgeRetrievalResult retrieve(KnowledgeRetrievalRequest request) {
        return delegateFor(null).retrieve(request);
    }

    @Override
    public KnowledgeRetrievalResult retrieveFor(KnowledgeRetrievalCaller caller,
                                                KnowledgeRetrievalRequest request) {
        return delegateFor(caller).retrieve(request);
    }

    @Override
    public KnowledgeEvaluationResult evaluate(KnowledgeEvaluationRequest request) {
        return delegateFor(KnowledgeRetrievalCaller.EVALUATION).evaluate(request);
    }

    private KnowledgeRetrievalPort delegateFor(KnowledgeRetrievalCaller caller) {
        return properties.isRemoteFor(caller) ? remotePort : localPort;
    }

    @Override
    public KnowledgeCatalog catalog() {
        return delegateFor(null).catalog();
    }
}
