package com.pppp.zhimesh;

import com.pppp.zhimesh.common.platform.config.RequiredSecrets;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RequiredSecretsTest {

    @Test
    void allowsLocalModesWithoutKnowledgeInternalToken() {
        String secret = UUID.randomUUID().toString();
        new ApplicationContextRunner().withUserConfiguration(RequiredSecrets.class)
                .withPropertyValues(
                        "zhimesh.encrypt.aes-key=" + secret.substring(0, 16),
                        "spring.datasource.password=" + secret,
                        "spring.data.redis.password=" + secret,
                        "zhimesh.knowledge.mode=local",
                        "zhimesh.knowledge.indexing-mode=local",
                        "zhimesh.knowledge.write-mode=local",
                        "zhimesh.knowledge.internal-token=")
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void allowsRemoteModesWithKnowledgeInternalToken() {
        String secret = UUID.randomUUID().toString();
        new ApplicationContextRunner().withUserConfiguration(RequiredSecrets.class)
                .withPropertyValues(
                        "zhimesh.encrypt.aes-key=" + secret.substring(0, 16),
                        "spring.datasource.password=" + secret,
                        "spring.data.redis.password=" + secret,
                        "zhimesh.knowledge.mode=remote",
                        "zhimesh.knowledge.indexing-mode=remote",
                        "zhimesh.knowledge.write-mode=remote",
                        "zhimesh.knowledge.internal-token=" + secret)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void allowsKnowledgeServiceWithRequiredNonBlankInternalToken() {
        String secret = UUID.randomUUID().toString();
        new ApplicationContextRunner().withUserConfiguration(RequiredSecrets.class)
                .withPropertyValues(
                        "zhimesh.encrypt.aes-key=" + secret.substring(0, 16),
                        "spring.datasource.password=" + secret,
                        "spring.data.redis.password=" + secret,
                        "zhimesh.knowledge.mode=local",
                        "zhimesh.knowledge.internal-token-required=true",
                        "zhimesh.knowledge.internal-token=" + secret)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @ParameterizedTest
    @CsvSource({
            "zhimesh.encrypt.aes-key=,ZHIMESH_ENCRYPT_AES_KEY",
            "zhimesh.encrypt.aes-key=short,ZHIMESH_ENCRYPT_AES_KEY",
            "spring.datasource.password=,ZHIMESH_DB_PASSWORD",
            "spring.data.redis.password=,ZHIMESH_REDIS_PASSWORD",
            "zhimesh.knowledge.mode=remote,ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN",
            "zhimesh.knowledge.indexing-mode=remote,ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN",
            "zhimesh.knowledge.write-mode=remote,ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN",
            "zhimesh.knowledge.internal-token-required=true,ZHIMESH_KNOWLEDGE_INTERNAL_TOKEN",
            "zhimesh.graph-database=neo4j,ZHIMESH_NEO4J_PASSWORD",
            "spring.mail.host=localhost,ZHIMESH_MAIL_PASSWORD"
    })
    void refusesIncompleteConfiguration(String override, String variable) {
        String secret = UUID.randomUUID().toString();
        new ApplicationContextRunner().withUserConfiguration(RequiredSecrets.class)
                .withPropertyValues("zhimesh.encrypt.aes-key=" + secret.substring(0, 16),
                        "spring.datasource.password=" + secret, "spring.data.redis.password=" + secret,
                        "zhimesh.knowledge.internal-token=", "spring.mail.password=", "zhimesh.datasource.neo4j.password=", override)
                .run(context -> assertThat(context.getStartupFailure()).hasMessageContaining(variable));
    }
}
