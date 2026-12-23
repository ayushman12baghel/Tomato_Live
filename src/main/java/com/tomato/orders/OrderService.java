package com.tomato.orders;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.auth.AuthPrincipal;
import com.tomato.auth.Role;
import com.tomato.common.ApiException;
import com.tomato.orders.OrderDtos.CreateOrderRequest;
import com.tomato.orders.OrderDtos.LatLng;
import com.tomato.orders.OrderDtos.OrderItem;
import com.tomato.orders.OrderDtos.OrderResponse;
import com.tomato.orders.OrderRepository.IdempotencyRecord;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class OrderService {

    private static final TypeReference<List<OrderItem>> ITEMS_LIST_TYPE = new TypeReference<>() {
    };

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final OrderStateMachine stateMachine;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate txTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public OrderService(
            OrderRepository orderRepository,
            OrderEventRepository orderEventRepository,
            OrderStateMachine stateMachine,
            ObjectMapper objectMapper,
            TransactionTemplate txTemplate,
            ApplicationEventPublisher eventPublisher
    ) {
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.stateMachine = stateMachine;
        this.objectMapper = objectMapper;
        this.txTemplate = txTemplate;
        this.eventPublisher = eventPublisher;
    }

    public CreateOrderResult createOrder(AuthPrincipal actor, String rawIdempotencyKey, CreateOrderRequest request) {
        if (actor.role() != Role.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only customers can place orders");
        }
        String key = normalizeIdempotencyKey(rawIdempotencyKey);
        List<OrderItem> normalizedItems = normalizeItems(request.items());
        BigDecimal total = computeTotal(normalizedItems);
        String itemsJson = writeJson(normalizedItems);
        String requestHash = hashCreateRequest(request.restaurantId(), normalizedItems, request.dropoff());

        // Fast check for replay before attempting insert.
        var existing = orderRepository.findIdempotencyKey(actor.userId(), key);
        if (existing.isPresent()) {
            return resolveExisting(existing.get(), requestHash);
        }

        // Run insert in its own transaction so a concurrent DuplicateKeyException aborts only that
        // transaction and we can cleanly read the winning row in a fresh query afterwards.
        try {
            OrderResponse created = txTemplate.execute(status -> {
                LatLng pickup = orderRepository.findRestaurantCoords(request.restaurantId())
                        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND",
                                "Restaurant not found: " + request.restaurantId()));
                LatLng dropoff = request.dropoff() != null
                        ? request.dropoff()
                        : orderRepository.findCustomerDefaultCoords(actor.userId())
                                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND",
                                        "Customer profile not found"));

                UUID orderId = UUID.randomUUID();
                orderRepository.insertOrder(orderId, actor.userId(), request.restaurantId(), total, itemsJson, pickup, dropoff);
                orderRepository.insertIdempotencyKey(actor.userId(), key, requestHash, orderId);
                orderEventRepository.append(orderId, "ORDER_PLACED", actor.userId(), actor.role().name(),
                        Map.of("total", total.toPlainString(), "idempotency_key", key));

                OrderRecord record = orderRepository.findById(orderId)
                        .orElseThrow(() -> new IllegalStateException("Inserted order missing: " + orderId));
                eventPublisher.publishEvent(new OrderStatusChangedEvent(record, null));
                return toResponse(record);
            });
            return new CreateOrderResult(created, true);
        } catch (DuplicateKeyException ex) {
            IdempotencyRecord winner = orderRepository.findIdempotencyKey(actor.userId(), key)
                    .orElseThrow(() -> ex);
            return resolveExisting(winner, requestHash);
        }
    }

    public OrderResponse getOrder(AuthPrincipal actor, UUID orderId) {
        OrderRecord order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
        stateMachine.requireReadAccess(order, actor);
        return toResponse(order);
    }

    public OrderResponse updateStatus(AuthPrincipal actor, UUID orderId, OrderStatus target) {
        return txTemplate.execute(status -> {
            // Consistent lock order across the codebase: offers -> orders -> riders.
            if (target == OrderStatus.CANCELLED) {
                OrderRecord preview = orderRepository.findById(orderId)
                        .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
                stateMachine.validateTransition(preview, target, actor);
                orderRepository.cancelPendingOffersForOrder(orderId);
            }

            OrderRecord current = orderRepository.findByIdForUpdate(orderId)
                    .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
            stateMachine.validateTransition(current, target, actor);

            int updated = orderRepository.updateStatus(orderId, current.status(), target);
            if (updated == 0) {
                throw new ApiException(HttpStatus.CONFLICT, "INVALID_TRANSITION",
                        "Order state changed concurrently; retry with the latest status");
            }

            boolean closesRiderOrder = (target == OrderStatus.DELIVERED || target == OrderStatus.CANCELLED)
                    && current.assignedRiderId() != null;
            if (closesRiderOrder) {
                orderRepository.decrementRiderActiveOrders(current.assignedRiderId());
            }

            orderEventRepository.append(orderId, "STATUS_" + target.name(), actor.userId(), actor.role().name(),
                    Map.of("from", current.status().name(), "to", target.name()));

            OrderRecord after = orderRepository.findById(orderId)
                    .orElseThrow(() -> new IllegalStateException("Updated order missing: " + orderId));
            eventPublisher.publishEvent(new OrderStatusChangedEvent(after, current.status()));
            if (closesRiderOrder) {
                eventPublisher.publishEvent(new OrderClosedForRiderEvent(current.assignedRiderId(), orderId));
            }
            return toResponse(after);
        });
    }

    public OrderResponse toResponse(OrderRecord record) {
        return new OrderResponse(
                record.id(),
                record.status(),
                record.total(),
                record.paymentStatus(),
                record.customerId(),
                record.restaurantId(),
                record.assignedRiderId(),
                readItems(record.itemsJson()),
                new LatLng(record.pickupLat(), record.pickupLng()),
                new LatLng(record.dropoffLat(), record.dropoffLng()),
                record.paidAt(),
                record.assignedAt(),
                record.readyAt(),
                record.pickedUpAt(),
                record.deliveredAt(),
                record.cancelledAt(),
                record.createdAt(),
                record.updatedAt()
        );
    }

    private CreateOrderResult resolveExisting(IdempotencyRecord existing, String requestHash) {
        if (!existing.requestHash().equals(requestHash)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    "IDEMPOTENCY_KEY_CONFLICT",
                    "Idempotency-Key was already used with a different request payload"
            );
        }
        OrderRecord order = orderRepository.findById(existing.orderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND", "Order not found"));
        return new CreateOrderResult(toResponse(order), false);
    }

    private String normalizeIdempotencyKey(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MISSING_HEADER",
                    "Required header missing: Idempotency-Key");
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() > 128) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "Idempotency-Key must be at most 128 characters");
        }
        return trimmed;
    }

    private List<OrderItem> normalizeItems(List<OrderItem> items) {
        return items.stream()
                .map(i -> new OrderItem(
                        i.name().trim(),
                        i.quantity(),
                        i.unitPrice().setScale(2, RoundingMode.HALF_UP)
                ))
                .toList();
    }

    private BigDecimal computeTotal(List<OrderItem> items) {
        BigDecimal total = BigDecimal.ZERO;
        for (OrderItem item : items) {
            total = total.add(item.unitPrice().multiply(BigDecimal.valueOf(item.quantity())));
        }
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    private String hashCreateRequest(UUID restaurantId, List<OrderItem> items, LatLng dropoff) {
        StringBuilder canonical = new StringBuilder();
        canonical.append(restaurantId).append('|');
        for (OrderItem item : items) {
            canonical.append(item.name()).append(':')
                    .append(item.quantity()).append(':')
                    .append(item.unitPrice().toPlainString()).append(';');
        }
        canonical.append('|');
        if (dropoff != null) {
            canonical.append(BigDecimal.valueOf(dropoff.lat()).stripTrailingZeros().toPlainString())
                    .append(',')
                    .append(BigDecimal.valueOf(dropoff.lng()).stripTrailingZeros().toPlainString());
        }
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize order items", ex);
        }
    }

    private List<OrderItem> readItems(String json) {
        try {
            return objectMapper.readValue(json, ITEMS_LIST_TYPE);
        } catch (JsonProcessingException ex) {
            return List.of();
        }
    }

    public record CreateOrderResult(OrderResponse order, boolean created) {
    }
}
