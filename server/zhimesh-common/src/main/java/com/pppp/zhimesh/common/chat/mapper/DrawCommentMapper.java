package com.pppp.zhimesh.common.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.pppp.zhimesh.common.chat.dto.DrawCommentDto;
import com.pppp.zhimesh.common.chat.entity.DrawComment;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DrawCommentMapper extends BaseMapper<DrawComment> {
    Page<DrawCommentDto> listByPage(Page<DrawCommentDto> page, @Param("drawId") Long drawId);
}
