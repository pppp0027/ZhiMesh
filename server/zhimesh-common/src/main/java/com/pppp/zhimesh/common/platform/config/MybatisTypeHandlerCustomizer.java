package com.pppp.zhimesh.common.platform.config;

import org.apache.ibatis.type.TypeHandlerRegistry;

/**
 * Extension point allowing domain modules (such as {@code chat}) to register
 * domain-specific MyBatis {@link org.apache.ibatis.type.TypeHandler}s without
 * introducing reverse dependencies from shared platform configuration.
 */
@FunctionalInterface
public interface MybatisTypeHandlerCustomizer {

    void customize(TypeHandlerRegistry registry);
}
