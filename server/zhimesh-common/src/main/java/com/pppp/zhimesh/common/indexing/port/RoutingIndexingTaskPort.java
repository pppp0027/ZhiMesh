package com.pppp.zhimesh.common.indexing.port;
import com.pppp.zhimesh.common.knowledge.remote.KnowledgeServiceProperties;

import com.pppp.zhimesh.contract.knowledge.indexing.IndexingProgressResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingSubmissionResult;
import com.pppp.zhimesh.contract.knowledge.indexing.IndexingTaskPort;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeBaseIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.indexing.KnowledgeItemsIndexingCommand;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * Primary {@link IndexingTaskPort} router (S5-02).
 * Defaults to local execution; flip {@code zhimesh.knowledge.indexing-mode=remote}
 * to hand submission and progress queries to {@code zhimesh-knowledge}.
 */
@Primary
@Component
public class RoutingIndexingTaskPort implements IndexingTaskPort {

    private final LocalIndexingTaskPort localPort;
    private final HttpIndexingTaskPort remotePort;
    private final KnowledgeServiceProperties properties;

    public RoutingIndexingTaskPort(LocalIndexingTaskPort localPort,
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
        return properties.isRemoteIndexing() ? remotePort : localPort;
    }
}
