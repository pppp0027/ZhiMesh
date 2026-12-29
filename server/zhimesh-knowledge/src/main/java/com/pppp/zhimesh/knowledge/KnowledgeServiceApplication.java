package com.pppp.zhimesh.knowledge;

import com.pppp.zhimesh.knowledge.indexing.persistent.PersistentIndexTaskConsumer;
import com.pppp.zhimesh.knowledge.indexing.service.IndexingRecoveryJob;
import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Standalone internal {@code knowledge} service process (S5 + R3 physical independence).
 *
 * <p>Depends strictly on {@code zhimesh-knowledge-core} (plus {@code zhimesh-platform-core},
 * {@code zhimesh-contract}, {@code zhimesh-kernel}) with zero dependency on {@code zhimesh-common}.
 * Core filters, web MVC advice, Swagger, workflow/OpenRouter jobs are physically absent from
 * this process's classpath; only worker-owned indexing consumers/recovery jobs are excluded.</p>
 */
@SpringBootApplication
@MapperScan(basePackages = {"com.pppp.zhimesh.platform", "com.pppp.zhimesh.knowledge"}, annotationClass = Mapper.class)
@ComponentScan(
        basePackages = {"com.pppp.zhimesh.knowledge", "com.pppp.zhimesh.platform"},
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = {
                        PersistentIndexTaskConsumer.class,
                        IndexingRecoveryJob.class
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
