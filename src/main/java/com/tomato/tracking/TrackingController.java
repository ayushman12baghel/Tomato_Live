package com.tomato.tracking;

import com.tomato.auth.AuthPrincipal;
import com.tomato.common.ApiException;
import com.tomato.config.OpenApiConfig;
import com.tomato.orders.OrderDtos.LatLng;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderRepository;
import com.tomato.orders.OrderStateMachine;
import com.tomato.riders.RiderGeoStore;
import com.tomato.tracking.TrackingDtos.TrackingEventPayload;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Live Tracking")
@SecurityRequirement(name = OpenApiConfig.BEARER_SCHEME)
public class TrackingController {

    private final OrderRepository orderRepository;
    private final OrderStateMachine stateMachine;
    private final RiderGeoStore riderGeoStore;
    private final EtaService etaService;
    private final TrackingHub trackingHub;

    public TrackingController(
            OrderRepository orderRepository,
            OrderStateMachine stateMachine,
            RiderGeoStore riderGeoStore,
            EtaService etaService,
            TrackingHub trackingHub
    ) {
        this.orderRepository = orderRepository;
        this.stateMachine = stateMachine;
        this.riderGeoStore = riderGeoStore;
        this.etaService = etaService;
        this.trackingHub = trackingHub;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Subscribe to live order status, rider coordinates, and ETA via SSE")
    public SseEmitter trackOrder(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID id,
            HttpServletResponse response
    ) {
        // Authorize before opening stream.
        OrderRecord initial = orderRepository.findById(id)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
        stateMachine.requireReadAccess(initial, principal);

        // Disable proxy buffering (Nginx, Render, Cloudflare) so SSE events arrive immediately.
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-cache");
        response.setHeader("X-Accel-Buffering", "no");

        // Subscribe BEFORE re-reading snapshot so no event fired in between is lost.
        SseEmitter emitter = trackingHub.subscribe(id);
        OrderRecord snapshot = orderRepository.findById(id).orElse(initial);
        trackingHub.cacheSnapshot(snapshot);

        LatLng riderLocation = null;
        if (snapshot.assignedRiderId() != null) {
            try {
                riderLocation = riderGeoStore.getRiderLocation(snapshot.assignedRiderId()).orElse(null);
            } catch (RuntimeException ignored) {
                // Still emit status snapshot even if Redis location lookup temporarily fails.
            }
        }

        TrackingEventPayload payload = new TrackingEventPayload(
                "snapshot",
                snapshot.id(),
                snapshot.status().name(),
                snapshot.assignedRiderId(),
                riderLocation,
                etaService.computeEtaSeconds(snapshot, riderLocation),
                Instant.now().toString()
        );
        trackingHub.sendEvent(emitter, id, payload);
        return emitter;
    }
}
