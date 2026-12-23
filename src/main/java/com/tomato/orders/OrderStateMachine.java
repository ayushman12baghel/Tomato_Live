package com.tomato.orders;

import com.tomato.auth.AuthPrincipal;
import com.tomato.auth.Role;
import com.tomato.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class OrderStateMachine {

    public void validateTransition(OrderRecord order, OrderStatus target, AuthPrincipal actor) {
        OrderStatus current = order.status();
        if (current.isTerminal()) {
            throw invalidTransition(current, target, "Order is already in terminal state " + current);
        }
        if (current == target) {
            throw invalidTransition(current, target, "Order is already in state " + current);
        }

        if (target == OrderStatus.CANCELLED) {
            validateCancel(order, actor);
            return;
        }

        switch (target) {
            case ACCEPTED -> {
                requireStatus(current, target, OrderStatus.PLACED);
                requireRestaurantOwnerOrAdmin(order, actor);
                if (order.paymentStatus() != PaymentStatus.PAID) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            "PAYMENT_REQUIRED",
                            "Order cannot be accepted until payment succeeds"
                    );
                }
            }
            case READY -> {
                requireStatus(current, target, OrderStatus.ACCEPTED);
                requireRestaurantOwnerOrAdmin(order, actor);
            }
            case PICKED_UP -> {
                requireStatus(current, target, OrderStatus.READY);
                requireAssignedRiderOrAdmin(order, actor);
            }
            case DELIVERED -> {
                requireStatus(current, target, OrderStatus.PICKED_UP);
                requireAssignedRiderOrAdmin(order, actor);
            }
            default -> throw invalidTransition(current, target, "Transition not allowed");
        }
    }

    public void requireReadAccess(OrderRecord order, AuthPrincipal actor) {
        if (actor.role() == Role.ADMIN) {
            return;
        }
        boolean allowed = switch (actor.role()) {
            case CUSTOMER -> actor.userId().equals(order.customerId());
            case RESTAURANT -> actor.userId().equals(order.restaurantId());
            case RIDER -> actor.userId().equals(order.assignedRiderId());
            case ADMIN -> true;
        };
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have access to this order");
        }
    }

    private void validateCancel(OrderRecord order, AuthPrincipal actor) {
        OrderStatus current = order.status();
        if (current != OrderStatus.PLACED && current != OrderStatus.ACCEPTED && current != OrderStatus.READY) {
            throw invalidTransition(current, OrderStatus.CANCELLED, "Orders cannot be cancelled after pickup");
        }
        if (actor.role() == Role.ADMIN) {
            return;
        }
        boolean allowed = (actor.role() == Role.CUSTOMER && actor.userId().equals(order.customerId()))
                || (actor.role() == Role.RESTAURANT && actor.userId().equals(order.restaurantId()));
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You are not allowed to cancel this order");
        }
    }

    private void requireStatus(OrderStatus current, OrderStatus target, OrderStatus expected) {
        if (current != expected) {
            throw invalidTransition(current, target,
                    "Expected current status " + expected + " to transition to " + target);
        }
    }

    private void requireRestaurantOwnerOrAdmin(OrderRecord order, AuthPrincipal actor) {
        if (actor.role() == Role.ADMIN) {
            return;
        }
        if (actor.role() != Role.RESTAURANT || !actor.userId().equals(order.restaurantId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only the order's restaurant or admin may perform this transition");
        }
    }

    private void requireAssignedRiderOrAdmin(OrderRecord order, AuthPrincipal actor) {
        if (order.assignedRiderId() == null) {
            throw new ApiException(HttpStatus.CONFLICT, "RIDER_NOT_ASSIGNED", "Order has no assigned rider yet");
        }
        if (actor.role() == Role.ADMIN) {
            return;
        }
        if (actor.role() != Role.RIDER || !actor.userId().equals(order.assignedRiderId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only the assigned rider or admin may perform this transition");
        }
    }

    private ApiException invalidTransition(OrderStatus from, OrderStatus to, String reason) {
        return new ApiException(
                HttpStatus.CONFLICT,
                "INVALID_TRANSITION",
                "Cannot transition order from " + from + " to " + to + ": " + reason
        );
    }
}
