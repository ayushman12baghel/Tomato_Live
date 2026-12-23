package com.tomato.orders;

public record OrderStatusChangedEvent(OrderRecord order, OrderStatus previousStatus) {
}
