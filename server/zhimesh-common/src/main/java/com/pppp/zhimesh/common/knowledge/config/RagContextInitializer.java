package com.pppp.zhimesh.common.knowledge.config;

import com.pppp.zhimesh.common.knowledge.rag.EmbeddingRag;
import com.pppp.zhimesh.common.knowledge.rag.EmbeddingRagContext;
import com.pppp.zhimesh.common.knowledge.rag.GraphRag;
import com.pppp.zhimesh.common.knowledge.rag.GraphRagContext;
import com.pppp.zhimesh.common.knowledge.rag.GraphStore;
import com.pppp.zhimesh.kernel.constant.ZhiMeshConstant;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

/**
 * Registers vector and graph RAG contexts on startup after platform {@code Initializer}
 * has loaded system config, AI models, and AES key.
 */
@Component
@DependsOn("initializer")
public class RagContextInitializer {

    @Lazy
    @Resource
    private GraphStore kbGraphStore;

    @Lazy
    @Resource
    private EmbeddingStore<TextSegment> kbEmbeddingStore;

    @Lazy
    @Resource
    private EmbeddingStore<TextSegment> semanticEmbeddingStore;

    @Lazy
    @Resource
    private EmbeddingStore<TextSegment> episodicEmbeddingStore;

    @Lazy
    @Resource
    private EmbeddingModel embeddingModel;

    @PostConstruct
    public void initRagContexts() {
        // 使用召回内容来源(RetrieveContentFrom)做为RAG名称以区分不同RAG实例
        EmbeddingRagContext.add(new EmbeddingRag(
                ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE, embeddingModel, kbEmbeddingStore));
        EmbeddingRagContext.add(new EmbeddingRag(
                ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY, embeddingModel, semanticEmbeddingStore));
        // 情景记忆走独立向量库（与语义记忆物理隔离），单独注册一个 RAG 实例供 retrieve 使用。
        EmbeddingRagContext.add(new EmbeddingRag(
                ZhiMeshConstant.RetrieveContentFrom.CHARACTER_MEMORY_EPISODIC, embeddingModel, episodicEmbeddingStore));

        GraphRagContext.add(new GraphRag(
                ZhiMeshConstant.RetrieveContentFrom.KNOWLEDGE_BASE, kbGraphStore));
    }
}
