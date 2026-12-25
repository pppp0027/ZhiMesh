package com.pppp.zhimesh.contract.knowledge.indexing;

import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgePrincipal;

import java.util.List;

/**
 * Command to submit a batch of knowledge-base item UUIDs for indexing.
 */
public record KnowledgeItemsIndexingCommand(
        KnowledgePrincipal principal,
        List<String> itemUuids,
        List<String> indexTypes,
        boolean userWorkspaceOnly,
        String traceId,
        String idempotencyKey) {

    public KnowledgeItemsIndexingCommand(
            KnowledgePrincipal principal,
            List<String> itemUuids,
            List<String> indexTypes,
            boolean userWorkspaceOnly,
            String traceId) {
        this(principal, itemUuids, indexTypes, userWorkspaceOnly, traceId, "");
    }

    public KnowledgeItemsIndexingCommand {
        itemUuids = itemUuids == null ? List.of() : List.copyOf(itemUuids);
        indexTypes = indexTypes == null ? List.of() : List.copyOf(indexTypes);
        idempotencyKey = idempotencyKey == null ? "" : idempotencyKey.trim();
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private KnowledgePrincipal principal;
        private List<String> itemUuids = List.of();
        private List<String> indexTypes = List.of();
        private boolean userWorkspaceOnly;
        private String traceId;
        private String idempotencyKey = "";

        public Builder principal(KnowledgePrincipal principal) {
            this.principal = principal;
            return this;
        }

        public Builder itemUuids(List<String> itemUuids) {
            this.itemUuids = itemUuids == null ? List.of() : List.copyOf(itemUuids);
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

        public Builder idempotencyKey(String idempotencyKey) {
            this.idempotencyKey = idempotencyKey == null ? "" : idempotencyKey.trim();
            return this;
        }

        public KnowledgeItemsIndexingCommand build() {
            return new KnowledgeItemsIndexingCommand(
                    principal, itemUuids, indexTypes, userWorkspaceOnly, traceId, idempotencyKey);
        }
    }
}
