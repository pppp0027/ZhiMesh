package com.pppp.zhimesh.common.chat.dto;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pppp.zhimesh.common.chat.workflow.WfNodeInputConfig;
import lombok.Data;

@Data
public class TmpNode {
    private Long id;
    private String oldUuid;
    private String newUuid;
    private Long componentId;
    private WfNodeInputConfig inputConfig;
    private ObjectNode nodeConfig;
}
