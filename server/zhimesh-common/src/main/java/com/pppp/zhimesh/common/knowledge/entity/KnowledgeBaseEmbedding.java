package com.pppp.zhimesh.common.knowledge.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.pppp.zhimesh.common.platform.typehandler.JsonNodeTypeHandler;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.pgvector.PGvector;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@TableName(value = "adi_knowledge_base_embedding", autoResultMap = true)
@Schema(title = "知识库-嵌入实体 | Knowledge Base Embedding Entity", description = "知识库嵌入表 | Knowledge Base Embedding Table")
public class KnowledgeBaseEmbedding {

    @Schema(title = "embedding_id")
    @TableId(value = "embedding_id", type = IdType.AUTO)
    private String embeddingId;

    @Schema(title = "embedding")
    @TableField("embedding")
    private PGvector embedding;

    @Schema(title = "对应的文档 | Corresponding Document")
    @TableField("text")
    private String text;

    @TableField(value = "metadata", typeHandler = JsonNodeTypeHandler.class)
    private JsonNode metadata;
}
