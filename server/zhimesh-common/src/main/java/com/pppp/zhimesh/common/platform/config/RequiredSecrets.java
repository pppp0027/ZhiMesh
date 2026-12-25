package com.pppp.zhimesh.common.platform.config;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;

@Configuration(proxyBeanMethods = false)
public class RequiredSecrets {

    @Bean
    static BeanFactoryPostProcessor validateSecrets(Environment environment) {
        return factory -> {
            String key = require(environment, "zhimesh.encrypt.aes-key", "ZHIMESH_ENCRYPT_AES_KEY");
            if (key.getBytes(StandardCharsets.UTF_8).length != 16) {
                throw new IllegalStateException("ZHIMESH_ENCRYPT_AES_KEY must be 16 UTF-8 bytes");
            }
            require(environment, "spring.datasource.password", "ZHIMESH_DB_PASSWORD");
            require(environment, "spring.data.redis.password", "ZHIMESH_REDIS_PASSWORD");
            if (environment.getProperty("zhimesh.knowledge.internal-token-required", Boolean.class, false)
                    || "remote".equalsIgnoreCase(environment.getProperty("zhimesh.knowledge.mode"))
                    || "remote".equalsIgnoreCase(environment.getProperty("zhimesh.knowledge.indexing-mode"))
                    || "remote".equalsIgnoreCase(environment.getProperty("zhimesh.knowledge.write-mode"))) {
                require(environment, "zhimesh.knowledge.internal-token", "ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN");
            }
            if ("neo4j".equalsIgnoreCase(environment.getProperty("zhimesh.graph-database"))
                    || "neo4j".equalsIgnoreCase(environment.getProperty("zhimesh.vector-database"))) {
                require(environment, "zhimesh.datasource.neo4j.password", "ZHIMESH_NEO4J_PASSWORD");
            }
            if (StringUtils.hasText(environment.getProperty("spring.mail.username"))
                    || StringUtils.hasText(environment.getProperty("spring.mail.host"))) {
                require(environment, "spring.mail.password", "ZHIMESH_MAIL_PASSWORD");
            }
        };
    }

    private static String require(Environment environment, String property, String variable) {
        String value = environment.getProperty(property);
        if (!StringUtils.hasText(value)) {
            throw new IllegalStateException("Missing required configuration " + variable);
        }
        return value;
    }
}
