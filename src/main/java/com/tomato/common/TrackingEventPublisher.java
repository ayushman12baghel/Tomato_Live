package com.tomato.common;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderStatusChangedEvent;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class TrackingEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(TrackingEventPublisher.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public TrackingEventPublisher(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        OrderRecord order = event.order();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "status_change");
        payload.put("order_id", order.id());
        payload.put("status", order.status().name());
        payload.put("previous_status", event.previousStatus() == null ? null : event.previousStatus().name());
        payload.put("rider_id", order.assignedRiderId());
        payload.put("timestamp", Instant.now().toString());
        publish(order.id(), payload);
    }

    public void publishRiderAssigned(UUID orderId, UUID riderId, Double lat, Double lng) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "rider_assigned");
        payload.put("order_id", orderId);
        payload.put("status", "READY");
        payload.put("rider_id", riderId);
        if (lat != null && lng != null) {
            payload.put("location", Map.of("lat", lat, "lng", lng));
        }
        payload.put("timestamp", Instant.now().toString());
        publish(orderId, payload);
    }

    public void publishRiderLocation(UUID orderId, UUID riderId, double lat, double lng) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "rider_location");
        payload.put("order_id", orderId);
        payload.put("rider_id", riderId);
        payload.put("location", Map.of("lat", lat, "lng", lng));
        payload.put("timestamp", Instant.now().toString());
        publish(orderId, payload);
    }

    private void publish(UUID orderId, Map<String, Object> payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            redisTemplate.convertAndSend(RedisKeys.orderTrackChannel(orderId.toString()), json);
        } catch (JsonProcessingException | RuntimeException ex) {
            log.warn("Failed to publish tracking event for order {}: {}", orderId, ex.getMessage());
        }
    }
}
