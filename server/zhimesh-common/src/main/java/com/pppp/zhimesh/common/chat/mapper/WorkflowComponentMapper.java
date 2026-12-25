package com.pppp.zhimesh.common.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pppp.zhimesh.common.chat.entity.WorkflowComponent;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface WorkflowComponentMapper extends BaseMapper<WorkflowComponent> {
    Integer countRefNodes(@Param("uuid") String uuid);
}
