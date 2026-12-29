package com.pppp.zhimesh.worker;

import com.pppp.zhimesh.knowledge.config.Jobs;
import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Standalone indexing-worker process (S4 + R3 physical independence).
 *
 * <p>Depends strictly on {@code zhimesh-knowledge-core} (plus {@code zhimesh-platform-core},
 * {@code zhimesh-contract}, {@code zhimesh-kernel}) with zero dependency on {@code zhimesh-common}.
 * Core filters, public controllers, web MVC advice, Swagger, and workflow/OpenRouter jobs are
 * physically absent from this process's classpath; only {@link Jobs} is excluded.</p>
 */
@SpringBootApplication(scanBasePackages = "com.pppp.zhimesh.worker")
@MapperScan(basePackages = {"com.pppp.zhimesh.platform", "com.pppp.zhimesh.knowledge"}, annotationClass = Mapper.class)
@ComponentScan(
        basePackages = {"com.pppp.zhimesh.knowledge", "com.pppp.zhimesh.platform"},
        excludeFilters = @ComponentScan.Filter(
                type = FilterType.ASSIGNABLE_TYPE,
                classes = {
                        Jobs.class
                }
        )
)
@EnableScheduling
@EnableCaching
public class IndexingWorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(IndexingWorkerApplication.class, args);
    }
}
