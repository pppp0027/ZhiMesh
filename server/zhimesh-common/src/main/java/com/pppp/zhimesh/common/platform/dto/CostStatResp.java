package com.pppp.zhimesh.common.platform.dto;
import com.pppp.zhimesh.common.chat.dto.DrawTimesStatistic;

import com.pppp.zhimesh.common.platform.vo.TokenCostStatistic;
import lombok.Data;

@Data
public class CostStatResp {
    private TokenCostStatistic freeTokenCost;
    private TokenCostStatistic paidTokenCost;
    private RequestTimesStatistic paidRequestTimes;
    private RequestTimesStatistic freeRequestTimes;
    private DrawTimesStatistic paidDrawTimes;
    private DrawTimesStatistic freeDrawTimes;
}
