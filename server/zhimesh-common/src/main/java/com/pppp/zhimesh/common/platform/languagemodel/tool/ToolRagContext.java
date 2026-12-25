package com.pppp.zhimesh.common.platform.languagemodel.tool;

import com.pppp.zhimesh.contract.knowledge.dto.KbInfoResp;
import com.pppp.zhimesh.contract.knowledge.retrieval.AuthorizedKnowledgeBase;
import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.common.platform.languagemodel.AbstractLLMService;
import dev.langchain4j.model.embedding.EmbeddingModel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Set;

/**
 * 内置工具可用的 RAG 检索上下文：由聊天入口（ask）按请求构造，随
 * {@link ToolContext} 传入工具执行循环。filteredKb 已经过
 * KnowledgeBaseAccessService 的鉴权过滤，是工具检索的唯一合法范围——
 * 工具只能在该范围内继续缩小（kbHint），绝不能扩大
 * <p>
 * RAG retrieval context available to builtin tools: constructed per request by
 * the chat entry (ask) and passed down through {@link ToolContext}.
 * filteredKb has already been authorization-filtered by
 * KnowledgeBaseAccessService and is the only legal retrieval scope for tools —
 * a tool may only narrow this scope (kbHint), never widen it.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class ToolRagContext {

    /** 鉴权后当前角色绑定的可见知识库 / Visible character-bound knowledge bases after authorization */
    private List<KbInfoResp> filteredKb;

    /** 大模型服务 / LLM service */
    private AbstractLLMService llmService;

    /** 向量化模型 / Embedding model */
    private EmbeddingModel embeddingModel;

    /** 知识库检索端口（S2-03）：优先经纯业务边界执行鉴权与混合检索 */
    private KnowledgeRetrievalPort knowledgeRetrievalPort;

    /** 已鉴权知识库纯业务投影（S2-03） */
    private List<AuthorizedKnowledgeBase> authorizedKnowledgeBases;

    /** 角色预设白名单允许的系统知识库 ID 集合（S2-03） */
    private Set<Long> allowedSystemKbIds;
}
