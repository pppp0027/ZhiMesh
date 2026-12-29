package com.pppp.zhimesh.common.chat.config;

import com.pppp.zhimesh.common.chat.dto.SearchEngineResp;
import com.pppp.zhimesh.common.chat.searchengine.SearchEngineRespTypeHandler;
import com.pppp.zhimesh.common.platform.config.MybatisTypeHandlerCustomizer;
import org.apache.ibatis.type.TypeHandlerRegistry;
import org.springframework.stereotype.Component;

/**
 * Registers chat-domain MyBatis type handlers into the shared SqlSessionFactory.
 */
@Component
public class ChatMybatisTypeHandlerCustomizer implements MybatisTypeHandlerCustomizer {

    @Override
    public void customize(TypeHandlerRegistry registry) {
        registry.register(SearchEngineResp.class, SearchEngineRespTypeHandler.class);
    }
}
