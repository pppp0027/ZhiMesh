package com.pppp.zhimesh.knowledge.config;

import com.pppp.zhimesh.platform.config.KnowledgeServiceProperties;
import com.pppp.zhimesh.knowledge.kb.KnowledgeBaseStatisticService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class Jobs {

    @Resource
    private KnowledgeBaseStatisticService knowledgeBaseStatisticService;

    @Resource
    private KnowledgeServiceProperties knowledge;

    @Scheduled(fixedDelay = 60 * 1000)
    public void run() {
        if (!knowledge.isRemoteWrite()) {
            knowledgeBaseStatisticService.updateStatistic();
        }
    }
}
