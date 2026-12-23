package com.tomato.support;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.auth.JwtAuthFilter;
import com.tomato.auth.JwtService;
import com.tomato.auth.Role;
import com.tomato.common.GlobalExceptionHandler;
import com.tomato.common.RequestIdFilter;
import com.tomato.config.AppProperties;
import com.tomato.config.SecurityConfig;
import com.tomato.support.SupportDtos.SupportAskResponse;
import com.tomato.support.SupportDtos.ToolCallAudit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

@WebMvcTest(controllers = SupportController.class)
@Import({
        SecurityConfig.class,
        JwtAuthFilter.class,
        JwtService.class,
        RequestIdFilter.class,
        GlobalExceptionHandler.class,
        SupportControllerTest.PropsConfig.class
})
@TestPropertySource(properties = {
        "app.jwt.secret=test-secret-key-must-be-at-least-32-bytes-long!",
        "app.jwt.expiration-hours=24",
        "app.eval.enabled=true",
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
class SupportControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private SupportAgentService supportAgentService;

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class PropsConfig {
    }

    @Test
    void validatesAuthAndBlankQuestion() throws Exception {
        mockMvc.perform(post("/api/support/ask")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"where is my order?\"}"))
                .andExpect(status().isUnauthorized());

        String token = jwtService.generateToken(UUID.randomUUID(), Role.CUSTOMER);
        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"question\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
    }

    @Test
    void returnsGroundedResponseWithToolCallsAndDelayReason() throws Exception {
        UUID orderId = UUID.randomUUID();
        String token = jwtService.generateToken(UUID.randomUUID(), Role.CUSTOMER);

        when(supportAgentService.ask(any(), any())).thenReturn(new SupportAskResponse(
                "Your order is READY and waiting for a free rider.",
                orderId,
                "READY",
                "NO_RIDER_AVAILABLE",
                List.of(new ToolCallAudit("get_order_snapshot", Map.of("order_id", orderId.toString()), true)),
                false
        ));

        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"order_id": "%s", "question": "why is it late?"}
                                """.formatted(orderId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.delay_reason").value("NO_RIDER_AVAILABLE"))
                .andExpect(jsonPath("$.tool_calls[0].tool").value("get_order_snapshot"))
                .andExpect(jsonPath("$.fallback").value(false));
    }
}
