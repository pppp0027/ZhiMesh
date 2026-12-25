package com.pppp.zhimesh.common.platform.dto;
import com.pppp.zhimesh.common.chat.vo.CharacterStatistic;
import com.pppp.zhimesh.common.platform.vo.ImageCostStatistic;
import com.pppp.zhimesh.common.platform.vo.TokenCostStatistic;
import com.pppp.zhimesh.common.platform.vo.UserStatistic;
import com.pppp.zhimesh.contract.knowledge.dto.KbStatistic;


import lombok.Data;

@Data
public class StatisticDto {
    private UserStatistic userStatistic;
    private KbStatistic kbStatistic;
    private TokenCostStatistic tokenCostStatistic;
    private CharacterStatistic characterStatistic;
    private ImageCostStatistic imageCostStatistic;
}
