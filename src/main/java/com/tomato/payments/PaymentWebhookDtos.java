package com.tomato.payments;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.UUID;

public final class PaymentWebhookDtos {

    private PaymentWebhookDtos() {
    }

    public record PaymentWebhookEvent(
            String id,
            String type,
            PaymentData data
    ) {
    }

    public record PaymentData(
            @JsonProperty("order_id") UUID orderId,
            BigDecimal amount
    ) {
    }

    public record WebhookAck(boolean received, boolean duplicate, boolean ignored) {
    }
}
