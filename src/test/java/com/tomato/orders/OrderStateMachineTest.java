package com.tomato.orders;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tomato.auth.AuthPrincipal;
import com.tomato.auth.Role;
import com.tomato.common.ApiException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class OrderStateMachineTest {

    private final OrderStateMachine sm = new OrderStateMachine();

    private final UUID customerId = UUID.randomUUID();
    private final UUID otherCustomerId = UUID.randomUUID();
    private final UUID restaurantId = UUID.randomUUID();
    private final UUID otherRestaurantId = UUID.randomUUID();
    private final UUID riderId = UUID.randomUUID();
    private final UUID otherRiderId = UUID.randomUUID();

    private final AuthPrincipal customer = new AuthPrincipal(customerId, Role.CUSTOMER);
    private final AuthPrincipal otherCustomer = new AuthPrincipal(otherCustomerId, Role.CUSTOMER);
    private final AuthPrincipal restaurant = new AuthPrincipal(restaurantId, Role.RESTAURANT);
    private final AuthPrincipal otherRestaurant = new AuthPrincipal(otherRestaurantId, Role.RESTAURANT);
    private final AuthPrincipal rider = new AuthPrincipal(riderId, Role.RIDER);
    private final AuthPrincipal otherRider = new AuthPrincipal(otherRiderId, Role.RIDER);
    private final AuthPrincipal admin = new AuthPrincipal(UUID.randomUUID(), Role.ADMIN);

    private OrderRecord order(OrderStatus status, PaymentStatus paymentStatus, UUID assignedRider) {
        Instant now = Instant.now();
        return new OrderRecord(
                UUID.randomUUID(), customerId, restaurantId, assignedRider,
                status, paymentStatus, new BigDecimal("250.00"), "[]",
                12.97, 77.59, 12.98, 77.60,
                paymentStatus == PaymentStatus.PAID ? now : null,
                assignedRider != null ? now : null,
                null, null, null, null, now, now
        );
    }

    @Test
    void allowsHappyPathWithCorrectRoles() {
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.PAID, null), OrderStatus.ACCEPTED, restaurant));
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.ACCEPTED, PaymentStatus.PAID, null), OrderStatus.READY, restaurant));
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.READY, PaymentStatus.PAID, riderId), OrderStatus.PICKED_UP, rider));
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.PICKED_UP, PaymentStatus.PAID, riderId), OrderStatus.DELIVERED, rider));
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.PAID, null), OrderStatus.ACCEPTED, admin));
    }

    @Test
    void rejectsAcceptBeforePayment() {
        ApiException pending = assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.PENDING, null), OrderStatus.ACCEPTED, restaurant));
        assertEquals(HttpStatus.CONFLICT, pending.getStatus());
        assertEquals("PAYMENT_REQUIRED", pending.getCode());

        ApiException failed = assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.FAILED, null), OrderStatus.ACCEPTED, restaurant));
        assertEquals("PAYMENT_REQUIRED", failed.getCode());
    }

    @Test
    void rejectsIllegalSkipsAndTerminalTransitions() {
        assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.PAID, null), OrderStatus.READY, restaurant));
        assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.ACCEPTED, PaymentStatus.PAID, null), OrderStatus.ACCEPTED, restaurant));
        assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.ACCEPTED, PaymentStatus.PAID, riderId), OrderStatus.DELIVERED, rider));
        assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.DELIVERED, PaymentStatus.PAID, riderId), OrderStatus.CANCELLED, admin));
        assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.CANCELLED, PaymentStatus.PAID, null), OrderStatus.ACCEPTED, admin));
    }

    @Test
    void enforcesRoleAndRiderOwnership() {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.PAID, null), OrderStatus.ACCEPTED, customer)).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.PAID, null), OrderStatus.ACCEPTED, otherRestaurant)).getStatus());
        assertEquals("RIDER_NOT_ASSIGNED", assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.READY, PaymentStatus.PAID, null), OrderStatus.PICKED_UP, rider)).getCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.READY, PaymentStatus.PAID, riderId), OrderStatus.PICKED_UP, otherRider)).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.PICKED_UP, PaymentStatus.PAID, riderId), OrderStatus.DELIVERED, customer)).getStatus());
    }

    @Test
    void enforcesCancellationRules() {
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.PENDING, null), OrderStatus.CANCELLED, customer));
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.ACCEPTED, PaymentStatus.PAID, null), OrderStatus.CANCELLED, restaurant));
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.READY, PaymentStatus.PAID, riderId), OrderStatus.CANCELLED, customer));
        assertDoesNotThrow(() -> sm.validateTransition(order(OrderStatus.READY, PaymentStatus.PAID, riderId), OrderStatus.CANCELLED, admin));

        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.PLACED, PaymentStatus.PENDING, null), OrderStatus.CANCELLED, otherCustomer)).getStatus());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.READY, PaymentStatus.PAID, riderId), OrderStatus.CANCELLED, rider)).getStatus());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ApiException.class,
                () -> sm.validateTransition(order(OrderStatus.PICKED_UP, PaymentStatus.PAID, riderId), OrderStatus.CANCELLED, customer)).getStatus());
    }

    @Test
    void enforcesReadAccess() {
        OrderRecord rec = order(OrderStatus.READY, PaymentStatus.PAID, riderId);
        assertDoesNotThrow(() -> sm.requireReadAccess(rec, customer));
        assertDoesNotThrow(() -> sm.requireReadAccess(rec, restaurant));
        assertDoesNotThrow(() -> sm.requireReadAccess(rec, rider));
        assertDoesNotThrow(() -> sm.requireReadAccess(rec, admin));
        assertThrows(ApiException.class, () -> sm.requireReadAccess(rec, otherCustomer));
        assertThrows(ApiException.class, () -> sm.requireReadAccess(rec, otherRestaurant));
        assertThrows(ApiException.class, () -> sm.requireReadAccess(rec, otherRider));
    }
}
