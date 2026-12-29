package com.pppp.zhimesh.common.platform.knowledgeclient;

import com.pppp.zhimesh.common.platform.config.KnowledgeServiceProperties;
import com.pppp.zhimesh.contract.knowledge.KnowledgeRetrievalCaller;
import com.pppp.zhimesh.contract.knowledge.retrieval.CallerAwareKnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeCatalog;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeEvaluationResult;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalRequest;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalResult;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * Primary {@link KnowledgeRetrievalPort} router (S5-01).
 *
 * <p>Uses optional injection for the in-process local port so core code remains
 * compile-time decoupled from {@code zhimesh-knowledge-core} while still supporting
 * instant {@code local} rollback when {@code zhimesh-bootstrap} assembles the local port.</p>
 */
@Primary
@Service
public class RoutingKnowledgeRetrievalPort implements CallerAwareKnowledgeRetrievalPort {

    private final KnowledgeRetrievalPort localPort;
    private final HttpKnowledgeRetrievalPort remotePort;
    private final KnowledgeServiceProperties properties;

    @Autowired
    public RoutingKnowledgeRetrievalPort(
            @Autowired(required = false) @Qualifier("localKnowledgeRetrievalPort") KnowledgeRetrievalPort localPort,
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
        if (properties.isRemoteFor(caller)) {
            return remotePort;
        }
        if (localPort == null) {
            throw new IllegalStateException(
                    "Local KnowledgeRetrievalPort is not assembled on classpath; set zhimesh.knowledge.mode=remote");
        }
        return localPort;
    }

    @Override
    public KnowledgeCatalog catalog() {
        return delegateFor(null).catalog();
    }
}
