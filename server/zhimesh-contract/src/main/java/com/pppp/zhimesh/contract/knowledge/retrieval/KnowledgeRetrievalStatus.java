package com.pppp.zhimesh.contract.knowledge.retrieval;

/**
 * Explicit outcome classification across the knowledge retrieval boundary,
 * distinguishing authorization rejection, zero hits, and execution failure.
 */
public enum KnowledgeRetrievalStatus {
    /** Authorized scope produced at least one selected fragment. */
    HIT,
    /** Authorized scope produced zero fragments (or search was skipped without error). */
    NO_HIT,
    /** Candidate knowledge bases were supplied, but the caller has read access to none. */
    UNAUTHORIZED,
    /** Retrieval failed due to a backend/route/execution error. */
    FAILED
}
