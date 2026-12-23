package com.tomato.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.tomato.auth.AuthPrincipal;
import com.tomato.auth.Role;
import com.tomato.orders.OrderEventRepository;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderRepository;
import com.tomato.orders.OrderStateMachine;
import com.tomato.orders.OrderStatus;
import com.tomato.orders.PaymentStatus;
import com.tomato.riders.RiderGeoStore;
import com.tomato.support.SupportTools.SupportToolContext;
import com.tomato.tracking.EtaService;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SupportToolsTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private OrderEventRepository orderEventRepository;

    @Mock
    private RiderGeoStore riderGeoStore;

    @Test
    void blocksCrossCustomerAccessInsideToolWithoutLeakingStatus() {
        SupportTools tools = new SupportTools(
                orderRepository, orderEventRepository, new OrderStateMachine(),
                riderGeoStore, new EtaService(), new DelayClassifier()
        );
        UUID ownerId = UUID.randomUUID();
        UUID intruderId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        Instant now = Instant.now();

        OrderRecord order = new OrderRecord(
                orderId, ownerId, UUID.randomUUID(), null,
                OrderStatus.READY, PaymentStatus.PAID, new BigDecimal("199.00"), "[]",
                12.97, 77.59, 12.98, 77.60,
                now, null, now, null, null, null, now, now
        );
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));

        SupportToolContext ctx = new SupportToolContext();
        Map<String, Object> result = tools.getOrderSnapshot(new AuthPrincipal(intruderId, Role.CUSTOMER), orderId, ctx);

        assertEquals(false, result.get("found"));
        assertEquals("FORBIDDEN", result.get("error"));
        assertFalse(result.containsKey("status"));
        assertEquals(1, ctx.calls.size());
        assertFalse(ctx.calls.get(0).ok());
    }

    @Test
    void returnsGroundedSnapshotForOwner() {
        SupportTools tools = new SupportTools(
                orderRepository, orderEventRepository, new OrderStateMachine(),
                riderGeoStore, new EtaService(), new DelayClassifier()
        );
        UUID ownerId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        Instant now = Instant.now();

        OrderRecord order = new OrderRecord(
                orderId, ownerId, UUID.randomUUID(), null,
                OrderStatus.ACCEPTED, PaymentStatus.PAID, new BigDecimal("299.00"), "[]",
                12.97, 77.59, 12.98, 77.60,
                now, null, null, null, null, null, now, now
        );
        when(orderRepository.findById(orderId)).thenReturn(Optional.of(order));
        when(orderEventRepository.findByOrderId(orderId)).thenReturn(List.of());

        SupportToolContext ctx = new SupportToolContext();
        Map<String, Object> result = tools.getOrderSnapshot(new AuthPrincipal(ownerId, Role.CUSTOMER), orderId, ctx);

        assertEquals(true, result.get("found"));
        assertEquals("ACCEPTED", result.get("status"));
        assertEquals("NONE", result.get("delay_reason"));
        assertEquals("ACCEPTED", ctx.status);
        assertTrue(ctx.calls.get(0).ok());
    }
}
