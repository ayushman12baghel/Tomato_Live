package com.tomato.support;

import com.tomato.orders.OrderEventRepository.OrderEventRow;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderStatus;
import com.tomato.orders.PaymentStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Deterministic ops delay classifier derived strictly from real order timestamps and order_events.
 */
@Component
public class DelayClassifier {

    static final long PAYMENT_DELAY_MINUTES = 2;
    static final long KITCHEN_DELAY_MINUTES = 15;
    static final long NO_RIDER_DELAY_MINUTES = 2;
    static final long PICKUP_DELAY_MINUTES = 10;
    static final long TRANSIT_DELAY_MINUTES = 25;

    public DelayAssessment classify(OrderRecord order, List<OrderEventRow> events, Instant now) {
        if (order.status() == OrderStatus.CANCELLED) {
            return new DelayAssessment("CANCELLED", "Order was cancelled.");
        }

        long expiredOffers = events.stream()
                .filter(e -> "OFFER_EXPIRED".equals(e.eventType()))
                .count();

        if (order.paymentStatus() != PaymentStatus.PAID) {
            long ageMin = minutesBetween(order.createdAt(), now);
            if (ageMin >= PAYMENT_DELAY_MINUTES) {
                return new DelayAssessment("PAYMENT_PENDING",
                        "Payment has not succeeded yet (" + ageMin + " min since order placed).");
            }
            return new DelayAssessment("PAYMENT_PENDING", "Waiting for payment confirmation.");
        }

        if (order.status() == OrderStatus.READY && order.assignedRiderId() == null) {
            long waitMin = order.readyAt() != null ? minutesBetween(order.readyAt(), now) : 0;
            if (expiredOffers >= 2) {
                return new DelayAssessment("OFFER_TIMEOUT",
                        expiredOffers + " rider offers timed out without acceptance (" + waitMin + " min waiting).");
            }
            if (waitMin >= NO_RIDER_DELAY_MINUTES) {
                return new DelayAssessment("NO_RIDER_AVAILABLE",
                        "Order is READY and waiting for a free rider (" + waitMin + " min).");
            }
        }

        Instant acceptedAt = findEventTime(events, "STATUS_ACCEPTED");
        if (order.status() == OrderStatus.ACCEPTED && acceptedAt != null) {
            long prepMin = minutesBetween(acceptedAt, now);
            if (prepMin >= KITCHEN_DELAY_MINUTES) {
                return new DelayAssessment("KITCHEN_DELAY",
                        "Kitchen has been preparing the order for " + prepMin + " min.");
            }
        }
        if (acceptedAt != null && order.readyAt() != null) {
            long prepMin = minutesBetween(acceptedAt, order.readyAt());
            if (prepMin >= KITCHEN_DELAY_MINUTES) {
                return new DelayAssessment("KITCHEN_DELAY",
                        "Kitchen preparation took " + prepMin + " min.");
            }
        }

        if (order.status() == OrderStatus.READY && order.assignedRiderId() != null && order.assignedAt() != null) {
            long pickupWaitMin = minutesBetween(order.assignedAt(), now);
            if (pickupWaitMin >= PICKUP_DELAY_MINUTES) {
                return new DelayAssessment("PICKUP_DELAY",
                        "Rider was assigned " + pickupWaitMin + " min ago and has not picked up yet.");
            }
        }
        if (order.assignedAt() != null && order.pickedUpAt() != null) {
            long pickupWaitMin = minutesBetween(order.assignedAt(), order.pickedUpAt());
            if (pickupWaitMin >= PICKUP_DELAY_MINUTES) {
                return new DelayAssessment("PICKUP_DELAY",
                        "Pickup took " + pickupWaitMin + " min after rider assignment.");
            }
        }

        if (order.status() == OrderStatus.PICKED_UP && order.pickedUpAt() != null) {
            long transitMin = minutesBetween(order.pickedUpAt(), now);
            if (transitMin >= TRANSIT_DELAY_MINUTES) {
                return new DelayAssessment("TRANSIT_DELAY",
                        "Order has been in transit for " + transitMin + " min.");
            }
        }
        if (order.pickedUpAt() != null && order.deliveredAt() != null) {
            long transitMin = minutesBetween(order.pickedUpAt(), order.deliveredAt());
            if (transitMin >= TRANSIT_DELAY_MINUTES) {
                return new DelayAssessment("TRANSIT_DELAY",
                        "Delivery transit took " + transitMin + " min.");
            }
        }

        if (expiredOffers >= 1 && order.assignedRiderId() != null) {
            return new DelayAssessment("RIDER_REASSIGNED",
                    "Earlier rider offer expired (" + expiredOffers + "x); order is now assigned to another rider.");
        }

        return new DelayAssessment("NONE", "Order is progressing normally.");
    }

    private Instant findEventTime(List<OrderEventRow> events, String eventType) {
        return events.stream()
                .filter(e -> eventType.equals(e.eventType()))
                .map(OrderEventRow::createdAt)
                .findFirst()
                .orElse(null);
    }

    private long minutesBetween(Instant start, Instant end) {
        if (start == null || end == null || end.isBefore(start)) {
            return 0;
        }
        return Duration.between(start, end).toMinutes();
    }

    public record DelayAssessment(String reason, String explanation) {
    }
}
