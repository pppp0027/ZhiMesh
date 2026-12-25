package com.pppp.zhimesh.common.knowledge.vo;
import com.pppp.zhimesh.contract.knowledge.dto.GraphEdge;

import lombok.Data;

@Data
public class GraphEdgeEditInfo {
    private GraphEdge edge;

    private GraphSearchCondition sourceFilter;
    private GraphSearchCondition targetFilter;
}
