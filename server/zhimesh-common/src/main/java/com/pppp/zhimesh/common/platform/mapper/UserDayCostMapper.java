package com.pppp.zhimesh.common.platform.mapper;

import com.pppp.zhimesh.common.platform.entity.UserDayCost;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface UserDayCostMapper extends BaseMapper<UserDayCost> {
    Long sumCostByDay(@Param("day") Integer day);

    Long sumCostByDayPeriod(@Param("beginDate") Integer beginDate, @Param("endDate") Integer endDate);
}
