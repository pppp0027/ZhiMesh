package com.pppp.zhimesh.common.platform.service;
import com.pppp.zhimesh.common.chat.service.CharacterService;
import com.pppp.zhimesh.common.chat.service.DrawService;
import com.pppp.zhimesh.common.chat.vo.CharacterStatistic;
import com.pppp.zhimesh.common.platform.vo.ImageCostStatistic;
import com.pppp.zhimesh.common.platform.vo.TokenCostStatistic;
import com.pppp.zhimesh.common.platform.vo.UserStatistic;
import com.pppp.zhimesh.contract.knowledge.dto.KbStatistic;

import com.pppp.zhimesh.contract.knowledge.retrieval.KnowledgeRetrievalPort;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.kernel.enums.UserStatusEnum;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.time.LocalDate;

import static com.pppp.zhimesh.kernel.constant.RedisKeyConstant.*;

@Slf4j
@Service
public class StatisticService {

    @Resource
    private UserService userService;

    @Resource
    private UserDayCostService userDayCostService;

    @Resource
    private KnowledgeRetrievalPort retrieval;

    @Resource
    private CharacterService characterService;

    @Resource
    private DrawService drawService;

    @Cacheable(value = STATISTIC + ":" + STATISTIC_USER)
    public UserStatistic calUserStat() {
        UserStatistic result = new UserStatistic();
        LocalDate today = LocalDate.now();
        int todayCreated = userService.lambdaQuery()
                .gt(User::getCreateTime, today)
                .count()
                .intValue();
        result.setTodayCreated(todayCreated);

        int todayActivated = userService.lambdaQuery()
                .gt(User::getCreateTime, today)
                .eq(User::getUserStatus, UserStatusEnum.NORMAL)
                .count()
                .intValue();
        int totalNormal = userService.lambdaQuery()
                .eq(User::getUserStatus, UserStatusEnum.NORMAL)
                .count()
                .intValue();

        result.setTodayCreated(todayCreated);
        result.setTotalNormal(totalNormal);
        result.setTodayActivated(todayActivated);
        return result;
    }

    @Cacheable(value = STATISTIC + ":" + STATISTIC_TOKEN_COST)
    public TokenCostStatistic calTokenCostStat() {
        Integer todayCost = userDayCostService.sumTodayCost();
        Integer currentMonthCost = userDayCostService.sumCurrentMonthCost();
        TokenCostStatistic aiModelStat = new TokenCostStatistic();
        aiModelStat.setTodayTokenCost(todayCost);
        aiModelStat.setMonthTokenCost(currentMonthCost);
        return aiModelStat;
    }

    @Cacheable(value = STATISTIC + ":" + STATISTIC_IMAGE_COST)
    public ImageCostStatistic calImageCostStat() {
        return ImageCostStatistic.builder()
                .todayCost(drawService.sumTodayCost())
                .monthCost(drawService.sumCurrMonthCost())
                .build();
    }

    @Cacheable(value = STATISTIC + ":" + STATISTIC_KNOWLEDGE_BASE)
    public KbStatistic calKbStat() {
        return retrieval.catalog().statistics();
    }

    /**
     * 统计会话信息
     *
     * @return
     */
    @Cacheable(value = STATISTIC + ":" + STATISTIC_CHARACTER)
    public CharacterStatistic calCharacterStatistic() {
        return CharacterStatistic.builder()
                .todayCreated(characterService.countTodayCreated())
                .total(characterService.countAllCreated())
                .build();
    }

}
