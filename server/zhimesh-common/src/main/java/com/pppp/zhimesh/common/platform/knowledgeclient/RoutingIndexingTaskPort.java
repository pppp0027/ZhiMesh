package com.pppp.zhimesh.common.platform.knowledgeclient;

import com.pppp.zhimesh.common.platform.config.KnowledgeServiceProperties;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingProgressResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Primary {@link IndexingTaskPort} router (S5-02).
 * Uses optional injection for the local port so core code remains compile-time
 * decoupled from {@code zhimesh-knowledge-core}.
 */
@Primary
@Component
public class RoutingIndexingTaskPort implements IndexingTaskPort {

    private final IndexingTaskPort localPort;
    private final HttpIndexingTaskPort remotePort;
    private final KnowledgeServiceProperties properties;

    @Autowired
    public RoutingIndexingTaskPort(
            @Autowired(required = false) @Qualifier("localIndexingTaskPort") IndexingTaskPort localPort,
            HttpIndexingTaskPort remotePort,
            KnowledgeServiceProperties properties) {
        this.localPort = localPort;
        this.remotePort = remotePort;
        this.properties = properties;
    }

    @Override
    public IndexingSubmissionResult submitKnowledgeBase(KnowledgeBaseIndexingCommand command) {
        return delegate().submitKnowledgeBase(command);
    }

    @Override
    public IndexingSubmissionResult submitItems(KnowledgeItemsIndexingCommand command) {
        return delegate().submitItems(command);
    }

    @Override
    public IndexingProgressResult checkKnowledgeBaseProgress(KnowledgePrincipal principal, String kbUuid) {
        return delegate().checkKnowledgeBaseProgress(principal, kbUuid);
    }

    @Override
    public IndexingProgressResult checkUserProgress(KnowledgePrincipal principal) {
        return delegate().checkUserProgress(principal);
    }

    @Override
    public boolean isOwnerIndexing(Long ownerId) {
        return delegate().isOwnerIndexing(ownerId);
    }

    private IndexingTaskPort delegate() {
        if (properties.isRemoteIndexing()) {
            return remotePort;
        }
        if (localPort == null) {
            throw new IllegalStateException(
                    "Local IndexingTaskPort is not assembled on classpath; set zhimesh.knowledge.indexing-mode=remote");
        }
        return localPort;
    }
}
