package com.pppp.zhimesh.common.indexing.vo;

import com.pppp.zhimesh.common.platform.entity.User;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.model.chat.ChatModel;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class GraphIngestParam {
    private User user;
    private Document document;
    private int overlap;
    private String strategy;
    private int maxSegmentSize;
    private String customSeparator;
    private String tokenEstimator;
    private ChatModel ChatModel;
    private List<String> identifyColumns;
    private List<String> appendColumns;
    private String chunkSetUuid;
    private Long graphModelId;
    private String graphIndexVersionUuid;
    private boolean isFreeToken;
}
