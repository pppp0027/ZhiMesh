package com.pppp.zhimesh.platform.dto;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * Diff preview or execution report for {@code POST /admin/model-platform/{id}/sync-models}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GatewayModelSyncResp {
    private boolean dryRun;
    private int remoteCount;
    @Builder.Default
    private List<ModelChangeItem> added = new ArrayList<>();
    @Builder.Default
    private List<ModelChangeItem> updated = new ArrayList<>();
    @Builder.Default
    private List<ModelChangeItem> missingInGateway = new ArrayList<>();
    private int unchangedCount;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class ModelChangeItem {
        private Long modelId;
        private String name;
        private String title;
        private String type;
        private ModelCapabilities capabilities;
        private ObjectNode spec;
        private String detail;
    }
}
