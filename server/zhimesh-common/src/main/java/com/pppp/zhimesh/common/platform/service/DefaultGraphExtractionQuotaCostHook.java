package com.pppp.zhimesh.common.platform.service;
import com.pppp.zhimesh.platform.service.GraphExtractionQuotaCostHook;

import com.pppp.zhimesh.platform.entity.User;
import com.pppp.zhimesh.common.platform.helper.QuotaHelper;
import com.pppp.zhimesh.kernel.enums.ErrorEnum;
import org.springframework.stereotype.Component;

/**
 * Core-process implementation of {@link GraphExtractionQuotaCostHook} delegating
 * to {@link QuotaHelper} and {@link UserDayCostService}.
 */
@Component
public class DefaultGraphExtractionQuotaCostHook implements GraphExtractionQuotaCostHook {

    private final QuotaHelper quotaHelper;
    private final UserDayCostService userDayCostService;

    public DefaultGraphExtractionQuotaCostHook(QuotaHelper quotaHelper,
                                               UserDayCostService userDayCostService) {
        this.quotaHelper = quotaHelper;
        this.userDayCostService = userDayCostService;
    }

    @Override
    public ErrorEnum checkTextQuota(User user) {
        return quotaHelper.checkTextQuota(user);
    }

    @Override
    public void recordExtractionCost(User user, int tokenCount, boolean freeToken) {
        userDayCostService.appendCostToUser(user, tokenCount, freeToken);
    }
}
