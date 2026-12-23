package com.tomato.orders;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class OrderDtos {

    private OrderDtos() {
    }

    public record LatLng(
            @DecimalMin("-90.0") @DecimalMax("90.0") double lat,
            @DecimalMin("-180.0") @DecimalMax("180.0") double lng
    ) {
    }

    public record OrderItem(
            @NotBlank String name,
            @Min(1) int quantity,
            @NotNull @DecimalMin("0.01") @JsonProperty("unit_price") BigDecimal unitPrice
    ) {
    }

    public record CreateOrderRequest(
            @NotNull @JsonProperty("restaurant_id") UUID restaurantId,
            @NotEmpty @Valid List<OrderItem> items,
            @Valid LatLng dropoff
    ) {
    }

    public record UpdateOrderStatusRequest(
            @NotNull OrderStatus status
    ) {
    }

    public record OrderResponse(
            UUID id,
            OrderStatus status,
            BigDecimal total,
            @JsonProperty("payment_status") PaymentStatus paymentStatus,
            @JsonProperty("customer_id") UUID customerId,
            @JsonProperty("restaurant_id") UUID restaurantId,
            @JsonProperty("assigned_rider_id") UUID assignedRiderId,
            List<OrderItem> items,
            LatLng pickup,
            LatLng dropoff,
            @JsonProperty("paid_at") Instant paidAt,
            @JsonProperty("assigned_at") Instant assignedAt,
            @JsonProperty("ready_at") Instant readyAt,
            @JsonProperty("picked_up_at") Instant pickedUpAt,
            @JsonProperty("delivered_at") Instant deliveredAt,
            @JsonProperty("cancelled_at") Instant cancelledAt,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt
    ) {
    }
}
