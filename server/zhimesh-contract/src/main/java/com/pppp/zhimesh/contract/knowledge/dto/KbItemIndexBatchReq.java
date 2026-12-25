package com.pppp.zhimesh.contract.knowledge.dto;

import lombok.Data;

@Data
public class KbItemIndexBatchReq {
    private String[] uuids;
    private String[] indexTypes;
}
