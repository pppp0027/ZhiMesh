package com.pppp.zhimesh.common.knowledge.config;

import com.pppp.zhimesh.common.knowledge.remote.KnowledgeServiceProperties;
import com.pppp.zhimesh.common.knowledge.service.KnowledgeBaseService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class Jobs {

    @Resource
    private KnowledgeBaseService knowledgeBaseService;

    @Resource
    private KnowledgeServiceProperties knowledge;

    @Scheduled(fixedDelay = 60 * 1000)
    public void run() {
        if (!knowledge.isRemoteWrite()) {
            knowledgeBaseService.updateStatistic();
        }
    }
}
