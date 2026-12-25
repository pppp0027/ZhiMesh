package com.pppp.zhimesh;

import com.pppp.zhimesh.common.platform.helper.LLMContext;
import com.pppp.zhimesh.common.platform.service.SysConfigService;
import com.pppp.zhimesh.common.platform.util.LocalCache;
import com.pppp.zhimesh.common.platform.vo.ChatModelBuilderProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.test.context.TestContextManager;

import java.time.Duration;
import java.util.Properties;

public class CachePeer extends ApplicationIntegrationTest {

    public static void main(String[] args) throws Exception {
        peerProperties = new Properties();
        peerProperties.load(System.in);
        var manager = new TestContextManager(CachePeer.class);
        try (var context = (ConfigurableApplicationContext) manager.getTestContext().getApplicationContext()) {
            var redis = context.getBean(StringRedisTemplate.class);
            var subscriptions = context.getBean("cacheSubscriptions", RedisMessageListenerContainer.class);
            redis.opsForList().rightPush(CacheIntegrationTest.ANSWERS_KEY, "ready");
            while (true) {
                String command = redis.opsForList().leftPop(CacheIntegrationTest.COMMANDS_KEY,
                        Duration.ofSeconds(60));
                if (command == null || command.equals("stop")) {
                    return;
                }
                switch (command) {
                    case "pause" -> subscriptions.stop();
                    case "resume" -> subscriptions.start();
                    case "call" -> LLMContext.getServiceByPlatformAndModel("peer", "peer-test", false)
                            .buildChatLLM(ChatModelBuilderProperties.builder().build()).chat("probe");
                }
                var clients = LLMContext.getAllServices().stream()
                        .filter(service -> service.getAiModel().getPlatform().equals("peer")).toList();
                long models = LocalCache.MODEL_ID_TO_OBJ.values().stream()
                        .filter(model -> model.getPlatform().equals("peer")).count();
                String address = clients.isEmpty() ? "-" : clients.get(0).getPlatform().getBaseUrl();
                redis.opsForList().rightPush(CacheIntegrationTest.ANSWERS_KEY,
                        SysConfigService.getByKey("character_max_num")
                                + "/" + models + "/" + clients.size() + "/" + address);
            }
        }
    }
}
