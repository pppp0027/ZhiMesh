package com.pppp.zhimesh.knowledge;

import com.pppp.zhimesh.common.platform.config.ResponseWrapper;
import com.pppp.zhimesh.common.platform.config.GlobalExceptionHandler;
import com.pppp.zhimesh.common.platform.config.SpringdocConfig;
import com.pppp.zhimesh.common.platform.config.WebMvcConfig;
import com.pppp.zhimesh.common.platform.filter.ExtApiAuthFilter;
import com.pppp.zhimesh.common.platform.filter.TokenFilter;
import com.pppp.zhimesh.common.indexing.persistent.PersistentIndexTaskConsumer;
import com.pppp.zhimesh.common.platform.openrouter.OpenRouterModelSyncJob;
import com.pppp.zhimesh.common.indexing.service.IndexingRecoveryJob;
import com.pppp.zhimesh.common.chat.workflow.WorkflowRuntimeRecoveryJob;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Standalone internal {@code knowledge} service process (S5-01).
 *
 * <p>Exposes only authenticated {@code /internal/v1/knowledge/**} endpoints and
 * Actuator health probes. Public controllers, auth filters, API MVC advice,
 * Swagger, indexing consumers/recovery jobs, and unrelated background jobs are
 * explicitly excluded.</p>
 */
@SpringBootApplication
@MapperScan({"com.pppp.zhimesh.platform.mapper", "com.pppp.zhimesh.common.*.mapper"})
@ComponentScan(
        basePackages = {"com.pppp.zhimesh.knowledge", "com.pppp.zhimesh.platform", "com.pppp.zhimesh.common"},
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = {
                        TokenFilter.class,
                        ExtApiAuthFilter.class,
                        WorkflowRuntimeRecoveryJob.class,
                        OpenRouterModelSyncJob.class,
                        PersistentIndexTaskConsumer.class,
                        IndexingRecoveryJob.class,
                        SpringdocConfig.class,
                        WebMvcConfig.class,
                        ResponseWrapper.class,
                        GlobalExceptionHandler.class
                }
        )
)
@EnableScheduling
@EnableCaching
public class KnowledgeServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(KnowledgeServiceApplication.class, args);
    }
}
