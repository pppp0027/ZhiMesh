package com.pppp.zhimesh;

import com.pppp.zhimesh.kernel.trace.TraceContext;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TraceIntegrationTest extends ApplicationIntegrationTest {

    @Test
    void generatesSafeIdsAndRestoresTheCaller() throws Exception {
        try (var outer = TraceContext.open("caller")) {
            for (String input : new String[]{"", "invalid id"}) {
                var request = get("/user/config");
                if (!input.isEmpty()) {
                    request.header(TraceContext.HEADER, input);
                }
                String trace = mvc.perform(request).andExpect(status().isUnauthorized())
                        .andReturn().getResponse().getHeader(TraceContext.HEADER);
                assertThat(UUID.fromString(trace)).isNotNull();
                assertThat(TraceContext.current()).isEqualTo("caller");
            }
        }
        assertThat(TraceContext.current()).isNull();
    }

    @Test
    void reusedWorkerDoesNotRetainRequestIdentity() throws Exception {
        var executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setTaskDecorator(TraceContext::capture);
        executor.initialize();
        try {
            try (var scope = TraceContext.open("first")) {
                assertThat(executor.submit(TraceContext::current).get(5, TimeUnit.SECONDS)).isEqualTo("first");
            }
            assertThat(executor.getThreadPoolExecutor().submit(TraceContext::current)
                    .get(5, TimeUnit.SECONDS)).isNull();
        } finally {
            executor.shutdown();
        }
    }
}
