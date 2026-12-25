package com.pppp.zhimesh.common.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pppp.zhimesh.common.chat.entity.CharacterMessageRefEmbedding;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface CharacterMessageRefEmbeddingMapper extends BaseMapper<CharacterMessageRefEmbedding> {
    List<CharacterMessageRefEmbedding> listByMsgUuid(@Param("uuid") String uuid);
}
