package com.pppp.zhimesh.common.vo;
import com.pppp.zhimesh.contract.knowledge.dto.GraphEdge;

import lombok.Data;

@Data
public class GraphEdgeAddInfo {
    private GraphEdge edge;

    private GraphSearchCondition sourceFilter;
    private GraphSearchCondition targetFilter;
}
