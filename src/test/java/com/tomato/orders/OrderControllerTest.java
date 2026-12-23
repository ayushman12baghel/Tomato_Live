package com.tomato.orders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import com.tomato.orders.OrderDtos.LatLng;
import com.tomato.orders.OrderDtos.OrderItem;
import com.tomato.orders.OrderDtos.OrderResponse;
import com.tomato.orders.OrderService.CreateOrderResult;
import java.math.BigDecimal;
import java.time.Instant;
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

@WebMvcTest(controllers = OrderController.class)
@Import({
        SecurityConfig.class,
        JwtAuthFilter.class,
        JwtService.class,
        RequestIdFilter.class,
        GlobalExceptionHandler.class,
        OrderControllerTest.PropsConfig.class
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
class OrderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private OrderService orderService;

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class PropsConfig {
    }

    private OrderResponse sampleOrder(UUID orderId, UUID customerId, UUID restaurantId, OrderStatus status) {
        Instant now = Instant.now();
        return new OrderResponse(
                orderId, status, new BigDecimal("499.00"), PaymentStatus.PENDING,
                customerId, restaurantId, null,
                List.of(new OrderItem("Paneer Roll", 2, new BigDecimal("249.50"))),
                new LatLng(12.97, 77.59), new LatLng(12.98, 77.60),
                null, null, null, null, null, null, now, now
        );
    }

    @Test
    void requiresAuthOnOrdersEndpoints() throws Exception {
        mockMvc.perform(post("/api/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("UNAUTHORIZED"));
    }

    @Test
    void createsAndReplaysOrderWithExactContractFields() throws Exception {
        UUID customerId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String token = jwtService.generateToken(customerId, Role.CUSTOMER);
        String body = """
                {
                  "restaurant_id": "%s",
                  "items": [{"name": "Paneer Roll", "quantity": 2, "unit_price": 249.50}]
                }
                """.formatted(restId);

        OrderResponse resp = sampleOrder(orderId, customerId, restId, OrderStatus.PLACED);
        when(orderService.createOrder(any(), eq("idem-1"), any()))
                .thenReturn(new CreateOrderResult(resp, true))
                .thenReturn(new CreateOrderResult(resp, false));

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "idem-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(499.0));

        mockMvc.perform(post("/api/orders")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "idem-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId.toString()));
    }

    @Test
    void getsOrderAndUpdatesStatus() throws Exception {
        UUID customerId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String customerToken = jwtService.generateToken(customerId, Role.CUSTOMER);
        String restToken = jwtService.generateToken(restId, Role.RESTAURANT);

        when(orderService.getOrder(any(), eq(orderId)))
                .thenReturn(sampleOrder(orderId, customerId, restId, OrderStatus.PLACED));
        when(orderService.updateStatus(any(), eq(orderId), eq(OrderStatus.ACCEPTED)))
                .thenReturn(sampleOrder(orderId, customerId, restId, OrderStatus.ACCEPTED));

        mockMvc.perform(get("/api/orders/" + orderId)
                        .header("Authorization", "Bearer " + customerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(499.0));

        mockMvc.perform(post("/api/orders/" + orderId + "/status")
                        .header("Authorization", "Bearer " + restToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACCEPTED\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }
}
