package com.pppp.zhimesh.platform.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Result of {@code POST /admin/model-platform/{id}/test}.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GatewayConnectionTestResp {
    private boolean success;
    private int httpStatus;
    private long latencyMs;
    private int modelCount;
    private String message;
}
