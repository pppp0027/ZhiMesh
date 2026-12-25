package com.pppp.zhimesh.common.chat.vo;

import com.pppp.zhimesh.common.chat.entity.KnowledgeBaseQa;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeTypedReferences;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import jakarta.annotation.Nullable;
import lombok.Builder;
import lombok.Data;

import java.util.List;

@Data
@Builder
public class UpdateQaParam {
    private User user;
    private KnowledgeBaseQa qaRecord;
    private SseAskParam sseAskParam;
    @Nullable
    private List<ContentRetriever> retrievers;
    @Nullable
    private KnowledgeTypedReferences knowledgeRefs;
    private String response;
    private int duration;
    private boolean isTokenFree;
}
