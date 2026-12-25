package com.pppp.zhimesh.common.platform.service;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.pppp.zhimesh.common.platform.entity.User;
import com.pppp.zhimesh.common.platform.entity.UserDayCost;
import com.pppp.zhimesh.common.platform.mapper.UserDayCostMapper;
import com.pppp.zhimesh.kernel.util.LocalDateTimeUtil;
import com.pppp.zhimesh.common.platform.vo.CostStat;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Slf4j
@Service
public class UserDayCostService extends ServiceImpl<UserDayCostMapper, UserDayCost> {

    @Lazy
    @Resource
    private UserDayCostService self;

    /**
     * Append token cost
     *
     * @param user   用户
     * @param tokens The number of tokens
     * @param isFree 消耗的是否免费额度
     */
    public synchronized void appendCostToUser(User user, int tokens, boolean isFree) {
        log.info("User {} increased token consumption: {}", user.getName(), tokens);
        if (tokens <= 0) {
            return;
        }
        UserDayCost userDayCost = getTodayCost(user, isFree);
        UserDayCost saveOrUpdateInst = new UserDayCost();
        if (null == userDayCost) {
            saveOrUpdateInst.setUserId(user.getId());
            saveOrUpdateInst.setDay(LocalDateTimeUtil.getToday());
            saveOrUpdateInst.setTokens(tokens);
            saveOrUpdateInst.setRequestTimes(1);
        } else {
            saveOrUpdateInst.setId(userDayCost.getId());
            saveOrUpdateInst.setTokens(userDayCost.getTokens() + tokens);
            saveOrUpdateInst.setRequestTimes(userDayCost.getRequestTimes() + 1);
        }
        saveOrUpdateInst.setIsFree(isFree);
        self.saveOrUpdate(saveOrUpdateInst);
    }

    public CostStat costStatByUser(long userId, boolean isFree) {
        CostStat result = new CostStat();

        int today = LocalDateTimeUtil.getIntDay(LocalDateTime.now());
        int start = LocalDateTimeUtil.getIntDay(LocalDateTime.now().withDayOfMonth(1));
        int end = LocalDateTimeUtil.getIntDay(LocalDateTime.now().plusMonths(1).withDayOfMonth(1).minusDays(1));

        List<UserDayCost> userDayCostList = this.lambdaQuery()
                .eq(UserDayCost::getUserId, userId)
                .between(UserDayCost::getDay, start, end)
                .eq(UserDayCost::getIsFree, isFree)
                .list();
        for (UserDayCost userDayCost : userDayCostList) {
            result.setTextTokenCostByMonth(result.getTextTokenCostByMonth() + userDayCost.getTokens());
            result.setTextRequestTimesByMonth(result.getTextRequestTimesByMonth() + userDayCost.getRequestTimes());
            result.setDrawTimesByMonth(result.getDrawTimesByMonth() + userDayCost.getDrawTimes());
            if (userDayCost.getDay() == today) {
                result.setTextTokenCostByDay(userDayCost.getTokens());
                result.setTextRequestTimesByDay(userDayCost.getRequestTimes());
                result.setDrawTimesByDay(userDayCost.getDrawTimes());
            }
            result.setFree(userDayCost.getIsFree());
        }
        return result;
    }

    public UserDayCost getTodayCost(User user, boolean isFree) {
        return this.lambdaQuery()
                .eq(UserDayCost::getUserId, user.getId())
                .eq(UserDayCost::getDay, LocalDateTimeUtil.getToday())
                .eq(UserDayCost::getIsFree, isFree)
                .one();
    }

    public Integer sumTodayCost() {
        int today = LocalDateTimeUtil.getToday();
        return baseMapper.sumCostByDay(today).intValue();
    }

    public Integer sumCurrentMonthCost() {
        int start = LocalDateTimeUtil.getIntDay(LocalDateTime.now().withDayOfMonth(1));
        int end = LocalDateTimeUtil.getIntDay(LocalDateTime.now().plusMonths(1).withDayOfMonth(1).minusDays(1));
        return baseMapper.sumCostByDayPeriod(start, end).intValue();
    }
}
