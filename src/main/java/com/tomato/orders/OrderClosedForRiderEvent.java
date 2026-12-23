package com.tomato.orders;

import java.util.UUID;

public record OrderClosedForRiderEvent(UUID riderId, UUID orderId) {
}
