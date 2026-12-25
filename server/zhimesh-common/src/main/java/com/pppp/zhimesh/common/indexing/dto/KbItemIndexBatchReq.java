package com.pppp.zhimesh.common.indexing.dto;

import lombok.Data;

@Data
public class KbItemIndexBatchReq {
    private String[] uuids;
    private String[] indexTypes;
}
