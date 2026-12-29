package com.pppp.zhimesh.knowledge.indexing.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pppp.zhimesh.contract.knowledge.model.KnowledgeBaseChunk;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface KnowledgeBaseChunkMapper extends BaseMapper<KnowledgeBaseChunk> {
    List<KnowledgeBaseChunk> selectRouteProfileSamples(@Param("kbUuid") String kbUuid,
                                                       @Param("limit") int limit);
}
