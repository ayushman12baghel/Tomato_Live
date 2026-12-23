package com.tomato.riders;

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
import com.tomato.common.ApiException;
import com.tomato.common.GlobalExceptionHandler;
import com.tomato.common.RequestIdFilter;
import com.tomato.config.AppProperties;
import com.tomato.config.SecurityConfig;
import com.tomato.dispatch.OfferService;
import com.tomato.riders.RiderDtos.AcceptOfferResponse;
import com.tomato.riders.RiderDtos.LocationPingResponse;
import com.tomato.riders.RiderDtos.OfferSummary;
import com.tomato.riders.RiderDtos.RiderOffersResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(controllers = RiderController.class)
@Import({
        SecurityConfig.class,
        JwtAuthFilter.class,
        JwtService.class,
        RequestIdFilter.class,
        GlobalExceptionHandler.class,
        RiderControllerTest.PropsConfig.class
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
class RiderControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtService jwtService;

    @MockitoBean
    private RiderLocationService locationService;

    @MockitoBean
    private OfferService offerService;

    @TestConfiguration
    @EnableConfigurationProperties(AppProperties.class)
    static class PropsConfig {
    }

    @Test
    void validatesLocationBoundsAndRequiresAuth() throws Exception {
        UUID riderId = UUID.randomUUID();
        String token = jwtService.generateToken(riderId, Role.RIDER);

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.97,\"lng\":77.59}"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":95.0,\"lng\":77.59}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));

        when(locationService.ingestLocation(any(), eq(riderId), eq(12.97), eq(77.59)))
                .thenReturn(new LocationPingResponse(true, riderId, 1));

        mockMvc.perform(post("/api/riders/" + riderId + "/location")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"lat\":12.97,\"lng\":77.59}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.active_orders_notified").value(1));
    }

    @Test
    void listsOffersInExactContractShape() throws Exception {
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String token = jwtService.generateToken(riderId, Role.RIDER);

        when(offerService.getOffersForRider(any(), eq(riderId)))
                .thenReturn(new RiderOffersResponse(List.of(new OfferSummary(offerId, orderId))));

        mockMvc.perform(get("/api/riders/" + riderId + "/offers")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.offers[0].offer_id").value(offerId.toString()))
                .andExpect(jsonPath("$.offers[0].order_id").value(orderId.toString()));
    }

    @Test
    void acceptsOfferAndSurfacesExpiredConflict() throws Exception {
        UUID riderId = UUID.randomUUID();
        UUID offerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        String token = jwtService.generateToken(riderId, Role.RIDER);

        when(offerService.acceptOffer(any(), eq(riderId), eq(offerId)))
                .thenReturn(new AcceptOfferResponse(offerId, orderId, riderId, "ACCEPTED", "READY"))
                .thenThrow(new ApiException(HttpStatus.CONFLICT, "OFFER_EXPIRED", "Offer has expired"));

        mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.order_status").value("READY"));

        mockMvc.perform(post("/api/riders/" + riderId + "/offers/" + offerId + "/accept")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("OFFER_EXPIRED"));
    }
}
