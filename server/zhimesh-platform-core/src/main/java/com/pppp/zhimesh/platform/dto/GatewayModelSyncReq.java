package com.pppp.zhimesh.platform.dto;

import lombok.Data;

/**
 * Request payload for {@code POST /admin/model-platform/{id}/sync-models}.
 */
@Data
public class GatewayModelSyncReq {
    /** When true (default), computes and returns the catalog diff without writing to PostgreSQL. */
    private Boolean dryRun = true;
}
