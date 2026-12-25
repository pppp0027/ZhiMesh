package com.pppp.zhimesh.common.knowledge.config.graphstore;

import com.pppp.zhimesh.common.knowledge.rag.GraphStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.lang.reflect.Proxy;

/**
 * Placeholder {@link GraphStore} activated only when {@code zhimesh.graph-database=none}
 * (for example, a FULLTEXT/EMBEDDING-only worker that must not connect to Apache AGE or Neo4j).
 * Any accidental graph store operation fails fast with {@link UnsupportedOperationException}.
 */
@Slf4j
@Configuration
@ConditionalOnProperty(value = "zhimesh.graph-database", havingValue = "none")
public class DisabledGraphStoreConfig {

    @Bean(name = "kbGraphStore")
    @Primary
    public GraphStore disabledGraphStore() {
        log.info("Graph store is explicitly disabled (zhimesh.graph-database=none)");
        return (GraphStore) Proxy.newProxyInstance(
                GraphStore.class.getClassLoader(),
                new Class<?>[]{GraphStore.class},
                (proxy, method, args) -> {
                    if ("toString".equals(method.getName())) {
                        return "DisabledGraphStore";
                    }
                    if ("hashCode".equals(method.getName())) {
                        return System.identityHashCode(proxy);
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == (args != null && args.length == 1 ? args[0] : null);
                    }
                    throw new UnsupportedOperationException(
                            "Graph store is disabled (zhimesh.graph-database=none); cannot invoke " + method.getName());
                });
    }
}
