package com.tomato.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tomato.orders.OrderDtos.LatLng;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderStatus;
import com.tomato.orders.PaymentStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EtaServiceTest {

    private final EtaService etaService = new EtaService();

    private OrderRecord order(OrderStatus status) {
        Instant now = Instant.now();
        return new OrderRecord(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                status, PaymentStatus.PAID, new BigDecimal("250.00"), "[]",
                12.9716, 77.5946, 12.9916, 77.5946, // ~2.22 km north
                now, now, now, now, null, null, now, now
        );
    }

    @Test
    void returnsZeroForDeliveredAndNullForCancelled() {
        assertEquals(0, etaService.computeEtaSeconds(order(OrderStatus.DELIVERED), null));
        assertNull(etaService.computeEtaSeconds(order(OrderStatus.CANCELLED), null));
    }

    @Test
    void includesPrepEstimateBeforeReady() {
        Integer eta = etaService.computeEtaSeconds(order(OrderStatus.ACCEPTED), null);
        // 600s prep + ~2224m / 6.944m/s (~321s) ~= 921s
        assertTrue(eta > 850 && eta < 1000, "Unexpected ETA: " + eta);
    }

    @Test
    void readyWithRiderAddsRiderToPickupLegAndBuffer() {
        Integer unassigned = etaService.computeEtaSeconds(order(OrderStatus.READY), null);
        Integer assignedFar = etaService.computeEtaSeconds(order(OrderStatus.READY), new LatLng(12.9516, 77.5946));
        assertTrue(assignedFar > unassigned, "Assigned rider away from restaurant should have larger ETA");
    }

    @Test
    void pickedUpEtaShrinksAsRiderApproachesDropoff() {
        OrderRecord picked = order(OrderStatus.PICKED_UP);
        int far = etaService.computeEtaSeconds(picked, new LatLng(12.9716, 77.5946));
        int midway = etaService.computeEtaSeconds(picked, new LatLng(12.9816, 77.5946));
        int close = etaService.computeEtaSeconds(picked, new LatLng(12.9906, 77.5946));
        assertTrue(far > midway && midway > close && close > 0);
    }
}
