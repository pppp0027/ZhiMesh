package com.pppp.zhimesh.contract.knowledge.indexing;

import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;

/**
 * Local Java boundary for submitting knowledge-base indexing work and checking
 * indexing progress.
 *
 * <p>In S2 this port delegates to {@code KnowledgeBaseItemService} while
 * keeping batch completion, creator-keyed concurrency locking, full-KB graph
 * cleanup upgrades, and route-profile refresh semantics inside the knowledge
 * module. S3 replaces the backing scheduler with persistent PostgreSQL tasks
 * behind this same contract.
 */
public interface IndexingTaskPort {

    IndexingSubmissionResult submitKnowledgeBase(KnowledgeBaseIndexingCommand command);

    IndexingSubmissionResult submitItems(KnowledgeItemsIndexingCommand command);

    IndexingProgressResult checkKnowledgeBaseProgress(KnowledgePrincipal principal, String kbUuid);

    IndexingProgressResult checkUserProgress(KnowledgePrincipal principal);

    boolean isOwnerIndexing(Long ownerId);
}
