package com.pppp.zhimesh.common.chat.workflow.data;

import lombok.Data;

import java.util.List;

@Data
public class WfUserReq {
    private List<NodeIOData> inputs;
}
