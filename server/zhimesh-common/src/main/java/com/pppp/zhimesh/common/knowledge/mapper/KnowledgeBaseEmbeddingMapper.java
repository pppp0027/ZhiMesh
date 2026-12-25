package com.pppp.zhimesh.common.knowledge.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.common.knowledge.entity.KnowledgeBaseEmbedding;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeBaseEmbeddingMapper extends BaseMapper<KnowledgeBaseEmbedding> {

    Page<KnowledgeBaseEmbedding> selectByItemUuid(Page<KnowledgeBaseEmbedding> page, @Param("kbItemUuid") String uuid, @Param("tableSuffix") String tableSuffix);

    boolean deleteByItemUuid(@Param("kbItemUuid") String uuid, @Param("tableSuffix") String tableSuffix);

    boolean deleteByItemUuidAndChunkSet(@Param("kbItemUuid") String uuid, @Param("chunkSetUuid") String chunkSetUuid, @Param("tableSuffix") String tableSuffix);

    boolean deleteByItemUuidExceptChunkSet(@Param("kbItemUuid") String uuid, @Param("keepChunkSetUuid") String keepChunkSetUuid, @Param("tableSuffix") String tableSuffix);

    Integer countByItemUuidAndChunkSet(@Param("kbItemUuid") String uuid, @Param("chunkSetUuid") String chunkSetUuid, @Param("tableSuffix") String tableSuffix);

    boolean deleteByItemUuidAndBuildUuid(@Param("kbItemUuid") String uuid, @Param("buildUuid") String buildUuid, @Param("tableSuffix") String tableSuffix);

    boolean deleteByItemUuidExceptBuildUuid(@Param("kbItemUuid") String uuid, @Param("keepBuildUuid") String keepBuildUuid, @Param("tableSuffix") String tableSuffix);

    Integer countByItemUuidAndBuildUuid(@Param("kbItemUuid") String uuid, @Param("buildUuid") String buildUuid, @Param("tableSuffix") String tableSuffix);

    boolean deleteByKbUuid(@Param("kbUuid") String uuid, @Param("tableSuffix") String tableSuffix);

    Integer countByKbUuid(@Param("kbUuid") String kbUuid, @Param("tableSuffix") String tableSuffix);
}
