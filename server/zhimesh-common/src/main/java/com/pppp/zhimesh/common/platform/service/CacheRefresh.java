package com.pppp.zhimesh.common.platform.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.SubscriptionListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.nio.charset.StandardCharsets;

@Slf4j
@Component
@RequiredArgsConstructor
public class CacheRefresh implements MessageListener, SubscriptionListener {

    static final String CHANNEL = "zhimesh:cache:invalidate";
    private final SysConfigService configs;
    private final AiModelService models;
    private final StringRedisTemplate redis;

    @Value("${zhimesh.cache.broadcast-enabled:true}")
    private boolean enabled;

    @Bean
    @ConditionalOnProperty(name = "zhimesh.cache.broadcast-enabled", matchIfMissing = true)
    RedisMessageListenerContainer cacheSubscriptions(RedisConnectionFactory connections) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connections);
        container.addMessageListener(this, new ChannelTopic(CHANNEL));
        return container;
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void afterCommit(CacheChange change) {
        try {
            reload(change.kind());
        } finally {
            if (enabled) {
                try {
                    redis.convertAndSend(CHANNEL, change.kind().name() + ":" + change.id());
                } catch (RuntimeException unavailable) {
                    log.warn("Cache notification failed for {}, retry via scheduled refresh",
                            change.kind(), unavailable);
                }
            }
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String payload = new String(message.getBody(), StandardCharsets.UTF_8);
        if (!payload.matches("(CONFIG|MODEL|PLATFORM):[0-9]{1,19}")) {
            log.warn("Ignoring unknown cache notification");
            return;
        }
        reload(CacheChange.Kind.valueOf(payload.substring(0, payload.indexOf(':'))));
    }

    @Override
    public void onChannelSubscribed(byte[] channel, long count) {
        reconcile();
    }

    @Scheduled(fixedDelayString = "${zhimesh.cache.reconcile-ms:60000}",
            initialDelayString = "${zhimesh.cache.reconcile-ms:60000}")
    public void reconcile() {
        if (enabled) {
            try {
                configs.loadAndCache();
            } finally {
                models.init();
            }
        }
    }

    private void reload(CacheChange.Kind kind) {
        if (kind == CacheChange.Kind.CONFIG) {
            configs.loadAndCache();
        } else {
            models.init();
        }
    }
}
