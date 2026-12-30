package com.pppp.zhimesh.contract.knowledge;

/**
 * Shared internal v1 HTTP path constants and wire payload records used between
 * core HTTP adapters and {@code zhimesh-knowledge} internal controllers.
 *
 * <p>Pure constants and immutable records only — zero Spring components and
 * zero changes to wire format or contract semantics.</p>
 */
public final class InternalKnowledgePaths {

    private InternalKnowledgePaths() {
    }

    // Retrieval & evaluation
    public static final String RETRIEVE_PATH = "/internal/v1/knowledge/retrieve";
    public static final String EVALUATE_PATH = "/internal/v1/knowledge/evaluate";

    // Write & lifecycle
    public static final String SAVE_KB_PATH = "/internal/v1/knowledge/write/kb";
    public static final String SAVE_ITEM_PATH = "/internal/v1/knowledge/write/item";
    public static final String DELETE_KB_PATH_PREFIX = "/internal/v1/knowledge/write/kb/";
    public static final String DELETE_ITEM_PATH_PREFIX = "/internal/v1/knowledge/write/item/";
    public static final String TRANSFER_KB_PATH = "/internal/v1/knowledge/write/kb/transfer";
    public static final String KEY_PATH = "/internal/v1/knowledge/ext-key/";
    public static final String UPLOAD_CHECK = "/internal/v1/knowledge/write/upload/check";
    public static final String STORE_DOCUMENT = "/internal/v1/knowledge/write/upload/document";
    public static final String TOGGLE_STAR = "/internal/v1/knowledge/write/star";

    // Indexing submission & progress
    public static final String SUBMIT_KB_PATH = "/internal/v1/knowledge/indexing/kb";
    public static final String SUBMIT_ITEMS_PATH = "/internal/v1/knowledge/indexing/items";
    public static final String PROGRESS_KB_PATH_PREFIX = "/internal/v1/knowledge/indexing/progress/kb/";
    public static final String PROGRESS_USER_PATH = "/internal/v1/knowledge/indexing/progress/user";
    public static final String OWNER_ACTIVE_PATH_PREFIX = "/internal/v1/knowledge/indexing/owner/";

    // Detail endpoints
    public static final String GRAPH_LIST_PATH = "/internal/v1/knowledge/graph/list/";
    public static final String EMBEDDING_LIST_PATH = "/internal/v1/knowledge/embedding/list/";
    public static final String EXT_KEY_VERIFY_PATH = "/internal/v1/knowledge/ext-key/verify";

    public record BooleanResult(boolean ok) {
    }

    public record KeyRequest(String kbUuid, String encryptedKey) {
        @Override
        public String toString() {
            return "KeyRequest[kbUuid=" + kbUuid + "]";
        }
    }

    public record StarRequest(String kbUuid) {
    }

    public record UploadCheck(String kbUuid, boolean userWorkspaceOnly) {
    }

    public record OwnerActiveResponse(boolean active) {
    }
}
