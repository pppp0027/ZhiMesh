package com.pppp.zhimesh.common.platform.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.pppp.zhimesh.contract.knowledge.model.ZhiMeshFile;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface FileMapper extends BaseMapper<ZhiMeshFile> {
}
