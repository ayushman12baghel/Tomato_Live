package com.tomato.tracking;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.RedisKeys;
import com.tomato.config.AppProperties;
import com.tomato.orders.OrderDtos.LatLng;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderRepository;
import com.tomato.orders.OrderStatus;
import com.tomato.tracking.TrackingDtos.TrackingEventPayload;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Fans out events from ONE shared Redis Pub/Sub listener to in-memory SSE subscribers.
 * Caches active order snapshots so 5-second rider pings compute live Haversine ETAs
 * without querying Postgres.
 */
@Component
public class TrackingHub implements MessageListener, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TrackingHub.class);

    private final OrderRepository orderRepository;
    private final EtaService etaService;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;

    private final ConcurrentHashMap<UUID, Set<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, OrderRecord> orderCache = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private ScheduledExecutorService keepaliveScheduler;

    public TrackingHub(
            OrderRepository orderRepository,
            EtaService etaService,
            ObjectMapper objectMapper,
            AppProperties properties
    ) {
        this.orderRepository = orderRepository;
        this.etaService = etaService;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        long periodSec = Math.max(5L, properties.tracking().keepaliveSeconds());
        keepaliveScheduler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofVirtual().name("sse-keepalive").factory());
        keepaliveScheduler.scheduleWithFixedDelay(this::sendKeepalives, periodSec, periodSec, TimeUnit.SECONDS);
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (keepaliveScheduler != null) {
            keepaliveScheduler.shutdownNow();
        }
        subscribers.values().forEach(set -> set.forEach(SseEmitter::complete));
        subscribers.clear();
        orderCache.clear();
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    public SseEmitter subscribe(UUID orderId) {
        SseEmitter emitter = new SseEmitter(0L);
        subscribers.computeIfAbsent(orderId, k -> ConcurrentHashMap.newKeySet()).add(emitter);
        Runnable cleanup = () -> removeEmitter(orderId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());
        return emitter;
    }

    public void cacheSnapshot(OrderRecord order) {
        orderCache.put(order.id(), order);
    }

    public void sendEvent(SseEmitter emitter, UUID orderId, TrackingEventPayload payload) {
        try {
            emitter.send(SseEmitter.event()
                    .name("tracking")
                    .data(payload));
            if (isTerminalStatus(payload.status())) {
                emitter.complete();
                removeEmitter(orderId, emitter);
            }
        } catch (IOException | IllegalStateException ex) {
            removeEmitter(orderId, emitter);
        }
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        if (!channel.startsWith(RedisKeys.TRACK_CHANNEL_PREFIX)) {
            return;
        }
        UUID orderId;
        try {
            orderId = UUID.fromString(channel.substring(RedisKeys.TRACK_CHANNEL_PREFIX.length()));
        } catch (IllegalArgumentException ex) {
            return;
        }

        Set<SseEmitter> set = subscribers.get(orderId);
        if (set == null || set.isEmpty()) {
            return;
        }

        try {
            JsonNode root = objectMapper.readTree(message.getBody());
            String type = textOrNull(root, "type");
            String status = textOrNull(root, "status");
            UUID riderId = uuidOrNull(root, "rider_id");
            LatLng location = parseLocation(root.get("location"));
            String timestamp = textOrNull(root, "timestamp");

            boolean stateChanged = "status_change".equals(type) || "rider_assigned".equals(type);
            OrderRecord order = stateChanged
                    ? orderRepository.findById(orderId).orElse(null)
                    : orderCache.computeIfAbsent(orderId, id -> orderRepository.findById(id).orElse(null));
            if (order != null) {
                orderCache.put(orderId, order);
                if (status == null) {
                    status = order.status().name();
                }
                if (riderId == null) {
                    riderId = order.assignedRiderId();
                }
            }

            Integer etaSeconds = order != null ? etaService.computeEtaSeconds(order, location) : null;
            TrackingEventPayload payload = new TrackingEventPayload(
                    type == null ? "update" : type,
                    orderId,
                    status,
                    riderId,
                    location,
                    etaSeconds,
                    timestamp == null ? Instant.now().toString() : timestamp
            );
            broadcast(orderId, set, payload);
        } catch (IOException | RuntimeException ex) {
            log.warn("Failed to fan out tracking message for order {}: {}", orderId, ex.getMessage());
        }
    }

    int subscriberCount(UUID orderId) {
        Set<SseEmitter> set = subscribers.get(orderId);
        return set == null ? 0 : set.size();
    }

    private void broadcast(UUID orderId, Set<SseEmitter> set, TrackingEventPayload payload) {
        boolean terminal = isTerminalStatus(payload.status());
        for (SseEmitter emitter : set) {
            try {
                emitter.send(SseEmitter.event()
                        .name("tracking")
                        .data(payload));
                if (terminal) {
                    emitter.complete();
                    removeEmitter(orderId, emitter);
                }
            } catch (IOException | IllegalStateException ex) {
                removeEmitter(orderId, emitter);
            }
        }
    }

    private void sendKeepalives() {
        if (subscribers.isEmpty()) {
            return;
        }
        subscribers.forEach((orderId, set) -> {
            for (SseEmitter emitter : set) {
                try {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                } catch (IOException | IllegalStateException ex) {
                    removeEmitter(orderId, emitter);
                }
            }
        });
    }

    private void removeEmitter(UUID orderId, SseEmitter emitter) {
        subscribers.computeIfPresent(orderId, (id, set) -> {
            set.remove(emitter);
            if (set.isEmpty()) {
                orderCache.remove(id);
                return null;
            }
            return set;
        });
    }

    private boolean isTerminalStatus(String status) {
        return OrderStatus.DELIVERED.name().equals(status) || OrderStatus.CANCELLED.name().equals(status);
    }

    private LatLng parseLocation(JsonNode node) {
        if (node == null || node.isNull() || !node.hasNonNull("lat") || !node.hasNonNull("lng")) {
            return null;
        }
        return new LatLng(node.get("lat").asDouble(), node.get("lng").asDouble());
    }

    private String textOrNull(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return (child == null || child.isNull()) ? null : child.asText();
    }

    private UUID uuidOrNull(JsonNode node, String field) {
        String raw = textOrNull(node, field);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
