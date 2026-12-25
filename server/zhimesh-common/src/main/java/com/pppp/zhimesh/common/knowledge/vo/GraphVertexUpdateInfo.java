package com.pppp.zhimesh.common.knowledge.vo;
import com.pppp.zhimesh.contract.knowledge.dto.GraphVertex;

import dev.langchain4j.store.embedding.filter.Filter;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@NoArgsConstructor
@AllArgsConstructor
@Builder
@Data
public class GraphVertexUpdateInfo {
    private GraphVertex newData;

    //Filter
    private String name;
    private Filter metadataFilter;
}
