package com.tomato.support;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.tomato.orders.OrderEventRepository.OrderEventRow;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderStatus;
import com.tomato.orders.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DelayClassifierTest {

    private final DelayClassifier classifier = new DelayClassifier();
    private final Instant now = Instant.parse("2026-12-23T10:00:00Z");

    private OrderRecord order(
            OrderStatus status,
            PaymentStatus paymentStatus,
            UUID riderId,
            Instant createdAt,
            Instant assignedAt,
            Instant readyAt,
            Instant pickedUpAt,
            Instant deliveredAt
    ) {
        return new OrderRecord(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), riderId,
                status, paymentStatus, new BigDecimal("300.00"), "[]",
                12.97, 77.59, 12.98, 77.60,
                paymentStatus == PaymentStatus.PAID ? createdAt.plusSeconds(5) : null,
                assignedAt, readyAt, pickedUpAt, deliveredAt, null, createdAt, now
        );
    }

    @Test
    void classifiesCancelledAndPaymentPending() {
        OrderRecord cancelled = order(OrderStatus.CANCELLED, PaymentStatus.PAID, null,
                now.minusSeconds(60), null, null, null, null);
        assertEquals("CANCELLED", classifier.classify(cancelled, List.of(), now).reason());

        OrderRecord unpaid = order(OrderStatus.PLACED, PaymentStatus.PENDING, null,
                now.minusSeconds(300), null, null, null, null);
        assertEquals("PAYMENT_PENDING", classifier.classify(unpaid, List.of(), now).reason());
    }

    @Test
    void classifiesKitchenDelayAndNoRiderAndOfferTimeout() {
        Instant acceptedAt = now.minusSeconds(20 * 60);
        OrderRecord cooking = order(OrderStatus.ACCEPTED, PaymentStatus.PAID, null,
                now.minusSeconds(21 * 60), null, null, null, null);
        OrderEventRow acceptEvt = new OrderEventRow(1, cooking.id(), "STATUS_ACCEPTED", null, "RESTAURANT", "{}", acceptedAt);
        assertEquals("KITCHEN_DELAY", classifier.classify(cooking, List.of(acceptEvt), now).reason());

        OrderRecord waiting = order(OrderStatus.READY, PaymentStatus.PAID, null,
                now.minusSeconds(600), null, now.minusSeconds(240), null, null);
        assertEquals("NO_RIDER_AVAILABLE", classifier.classify(waiting, List.of(), now).reason());

        List<OrderEventRow> timeouts = List.of(
                new OrderEventRow(1, waiting.id(), "OFFER_EXPIRED", null, "SYSTEM", "{}", now.minusSeconds(120)),
                new OrderEventRow(2, waiting.id(), "OFFER_EXPIRED", null, "SYSTEM", "{}", now.minusSeconds(60))
        );
        assertEquals("OFFER_TIMEOUT", classifier.classify(waiting, timeouts, now).reason());
    }

    @Test
    void classifiesReassignedPickupTransitAndNormal() {
        UUID riderId = UUID.randomUUID();
        OrderRecord reassigned = order(OrderStatus.READY, PaymentStatus.PAID, riderId,
                now.minusSeconds(300), now.minusSeconds(30), now.minusSeconds(180), null, null);
        OrderEventRow timeout = new OrderEventRow(1, reassigned.id(), "OFFER_EXPIRED", null, "SYSTEM", "{}", now.minusSeconds(90));
        assertEquals("RIDER_REASSIGNED", classifier.classify(reassigned, List.of(timeout), now).reason());

        OrderRecord slowPickup = order(OrderStatus.READY, PaymentStatus.PAID, riderId,
                now.minusSeconds(900), now.minusSeconds(12 * 60), now.minusSeconds(13 * 60), null, null);
        assertEquals("PICKUP_DELAY", classifier.classify(slowPickup, List.of(), now).reason());

        OrderRecord slowTransit = order(OrderStatus.PICKED_UP, PaymentStatus.PAID, riderId,
                now.minusSeconds(2400), now.minusSeconds(1900), now.minusSeconds(2000), now.minusSeconds(28 * 60), null);
        assertEquals("TRANSIT_DELAY", classifier.classify(slowTransit, List.of(), now).reason());

        OrderRecord healthy = order(OrderStatus.PICKED_UP, PaymentStatus.PAID, riderId,
                now.minusSeconds(300), now.minusSeconds(180), now.minusSeconds(200), now.minusSeconds(60), null);
        assertEquals("NONE", classifier.classify(healthy, List.of(), now).reason());
    }
}
