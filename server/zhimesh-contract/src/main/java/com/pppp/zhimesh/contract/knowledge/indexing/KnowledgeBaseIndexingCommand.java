package com.pppp.zhimesh.contract.knowledge.indexing;

import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;

import java.util.List;

/**
 * Command to rebuild/index every item belonging to a knowledge base.
 */
public record KnowledgeBaseIndexingCommand(
        KnowledgePrincipal principal,
        String kbUuid,
        List<String> indexTypes,
        boolean userWorkspaceOnly,
        String traceId) {

    public KnowledgeBaseIndexingCommand {
        indexTypes = indexTypes == null ? List.of() : List.copyOf(indexTypes);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private KnowledgePrincipal principal;
        private String kbUuid;
        private List<String> indexTypes = List.of();
        private boolean userWorkspaceOnly;
        private String traceId;

        public Builder principal(KnowledgePrincipal principal) {
            this.principal = principal;
            return this;
        }

        public Builder kbUuid(String kbUuid) {
            this.kbUuid = kbUuid;
            return this;
        }

        public Builder indexTypes(List<String> indexTypes) {
            this.indexTypes = indexTypes == null ? List.of() : List.copyOf(indexTypes);
            return this;
        }

        public Builder userWorkspaceOnly(boolean userWorkspaceOnly) {
            this.userWorkspaceOnly = userWorkspaceOnly;
            return this;
        }

        public Builder traceId(String traceId) {
            this.traceId = traceId;
            return this;
        }

        public KnowledgeBaseIndexingCommand build() {
            return new KnowledgeBaseIndexingCommand(principal, kbUuid, indexTypes, userWorkspaceOnly, traceId);
        }
    }
}
