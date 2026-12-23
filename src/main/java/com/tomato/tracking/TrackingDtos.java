package com.tomato.tracking;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.orders.OrderDtos.LatLng;
import java.util.UUID;

public final class TrackingDtos {

    private TrackingDtos() {
    }

    public record TrackingEventPayload(
            String type,
            @JsonProperty("order_id") UUID orderId,
            String status,
            @JsonProperty("rider_id") UUID riderId,
            LatLng location,
            @JsonProperty("eta_seconds") Integer etaSeconds,
            String timestamp
    ) {
    }
}
