package com.tomato.eval;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tomato.auth.AuthController;
import com.tomato.auth.JwtAuthFilter;
import com.tomato.auth.JwtService;
import com.tomato.auth.Role;
import com.tomato.common.GlobalExceptionHandler;
import com.tomato.common.RequestIdFilter;
import com.tomato.config.AppProperties;
import com.tomato.config.SecurityConfig;
import com.tomato.eval.EvalDtos.EvalActorsResponse;
import com.tomato.eval.EvalDtos.EvalCustomer;
import com.tomato.eval.EvalDtos.EvalRestaurant;
import com.tomato.eval.EvalDtos.EvalRider;
import java.util.List;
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

@WebMvcTest(controllers = {EvalController.class, AuthController.class})
@Import({
        SecurityConfig.class,
        JwtAuthFilter.class,
        JwtService.class,
        RequestIdFilter.class,
        GlobalExceptionHandler.class,
        EvalControllerTest.PropsConfig.class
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
class EvalControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private EvalService evalService;

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class PropsConfig {
    }

    @Test
    void evalActorsValidatesInput() throws Exception {
        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"riders": -1, "restaurants": 1, "customers": 1}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(header().exists(RequestIdFilter.HEADER_NAME))
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.details.riders").exists())
                .andExpect(jsonPath("$.error.request_id").exists());
    }

    @Test
    void evalActorsReturnsExactContractShape() throws Exception {
        UUID riderId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        UUID custId = UUID.randomUUID();

        when(evalService.createActors(any())).thenReturn(new EvalActorsResponse(
                List.of(new EvalRider(riderId, "tok-r", 2)),
                List.of(new EvalRestaurant(restId, "tok-rest")),
                List.of(new EvalCustomer(custId, "tok-c"))
        ));

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"riders": 1, "restaurants": 1, "customers": 1, "near": {"lat": 12.97, "lng": 77.59}, "rider_capacity": 2}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riders[0].id").value(riderId.toString()))
                .andExpect(jsonPath("$.riders[0].token").value("tok-r"))
                .andExpect(jsonPath("$.riders[0].capacity").value(2))
                .andExpect(jsonPath("$.restaurants[0].id").value(restId.toString()))
                .andExpect(jsonPath("$.restaurants[0].token").value("tok-rest"))
                .andExpect(jsonPath("$.customers[0].id").value(custId.toString()))
                .andExpect(jsonPath("$.customers[0].token").value("tok-c"));
    }

    @Test
    void authMeRejectsMissingAndInvalidTokenAndAcceptsValidJwt() throws Exception {
        mockMvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer not-a-real-jwt"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.error.message").value("Invalid JWT token"));

        UUID userId = UUID.randomUUID();
        String token = jwtService.generateToken(userId, Role.CUSTOMER);
        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(userId.toString()))
                .andExpect(jsonPath("$.role").value("customer"));
    }
}
