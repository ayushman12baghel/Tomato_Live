package com.tomato.eval;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.auth.JwtAuthFilter;
import com.tomato.auth.JwtService;
import com.tomato.common.GlobalExceptionHandler;
import com.tomato.common.RequestIdFilter;
import com.tomato.config.AppProperties;
import com.tomato.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = EvalController.class)
@Import({
        SecurityConfig.class,
        JwtAuthFilter.class,
        JwtService.class,
        RequestIdFilter.class,
        GlobalExceptionHandler.class,
        EvalControllerDisabledTest.PropsConfig.class
})
@TestPropertySource(properties = {
        "app.jwt.secret=test-secret-key-must-be-at-least-32-bytes-long!",
        "app.jwt.expiration-hours=24",
        "app.eval.enabled=false",
        "app.payments.tolerance-seconds=300",
        "app.geo.default-lat=12.9716",
        "app.geo.default-lng=77.5946",
        "app.rider.heartbeat-ttl-seconds=60",
        "app.dispatch.enabled=false",
        "app.dispatch.offer-timeout-seconds=30",
        "app.dispatch.retry-delay-seconds=3",
        "app.dispatch.offer-cooldown-seconds=120",
        "app.dispatch.reconciler-interval-ms=30000",
        "app.tracking.redis-listener-enabled=false",
        "app.tracking.keepalive-seconds=15",
        "app.llm.base-url=http://localhost:11434/v1",
        "app.llm.api-key=ollama",
        "app.llm.model=qwen2.5:3b",
        "app.llm.timeout-seconds=20",
        "app.llm.max-tool-rounds=3"
})
class EvalControllerDisabledTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EvalService evalService;

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class PropsConfig {
    }

    @Test
    void evalActorsReturns404WhenFlagDisabled() throws Exception {
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"riders": 1, "restaurants": 1, "customers": 1, "near": {"lat": 12.97, "lng": 77.59}, "rider_capacity": 2}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(header().exists(RequestIdFilter.HEADER_NAME))
                .andExpect(jsonPath("$.error.code").value("EVAL_HOOKS_DISABLED"))
                .andExpect(jsonPath("$.error.request_id").exists());
    }
}
