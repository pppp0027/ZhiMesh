package com.pppp.zhimesh.common.chat.dto.workflow;

import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.Data;

import java.util.List;
import java.util.Map;

@Data
public class WorkflowRunReq {
    private List<ObjectNode> inputs;
}
