package com.tomato.orders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderRecord(
        UUID id,
        UUID customerId,
        UUID restaurantId,
        UUID assignedRiderId,
        OrderStatus status,
        PaymentStatus paymentStatus,
        BigDecimal total,
        String itemsJson,
        double pickupLat,
        double pickupLng,
        double dropoffLat,
        double dropoffLng,
        Instant paidAt,
        Instant assignedAt,
        Instant readyAt,
        Instant pickedUpAt,
        Instant deliveredAt,
        Instant cancelledAt,
        Instant createdAt,
        Instant updatedAt
) {
}
