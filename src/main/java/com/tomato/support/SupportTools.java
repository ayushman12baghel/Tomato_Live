package com.tomato.support;

import com.tomato.auth.AuthPrincipal;
import com.tomato.common.ApiException;
import com.tomato.orders.OrderDtos.LatLng;
import com.tomato.orders.OrderEventRepository;
import com.tomato.orders.OrderEventRepository.OrderEventRow;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderRepository;
import com.tomato.orders.OrderStateMachine;
import com.tomato.riders.RiderGeoStore;
import com.tomato.support.DelayClassifier.DelayAssessment;
import com.tomato.support.SupportDtos.ToolCallAudit;
import com.tomato.tracking.EtaService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Tool functions invoked by the support LLM. Every order lookup enforces caller JWT ownership
 * inside the tool itself so prompt injection cannot leak another user's order data.
 */
@Component
public class SupportTools {

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final OrderStateMachine stateMachine;
    private final RiderGeoStore riderGeoStore;
    private final EtaService etaService;
    private final DelayClassifier delayClassifier;

    public SupportTools(
            OrderRepository orderRepository,
            OrderEventRepository orderEventRepository,
            OrderStateMachine stateMachine,
            RiderGeoStore riderGeoStore,
            EtaService etaService,
            DelayClassifier delayClassifier
    ) {
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.stateMachine = stateMachine;
        this.riderGeoStore = riderGeoStore;
        this.etaService = etaService;
        this.delayClassifier = delayClassifier;
    }

    public Map<String, Object> getOrderSnapshot(AuthPrincipal actor, UUID orderId, SupportToolContext ctx) {
        Map<String, Object> args = Map.of("order_id", orderId.toString());
        Optional<OrderRecord> orderOpt = orderRepository.findById(orderId);
        if (orderOpt.isEmpty()) {
            ctx.record(new ToolCallAudit("get_order_snapshot", args, false));
            return Map.of("found", false, "error", "ORDER_NOT_FOUND", "order_id", orderId.toString());
        }
        OrderRecord order = orderOpt.get();
        try {
            stateMachine.requireReadAccess(order, actor);
        } catch (ApiException ex) {
            ctx.record(new ToolCallAudit("get_order_snapshot", args, false));
            return Map.of("found", false, "error", "FORBIDDEN", "order_id", orderId.toString());
        }

        List<OrderEventRow> events = orderEventRepository.findByOrderId(orderId);
        DelayAssessment delay = delayClassifier.classify(order, events, Instant.now());
        LatLng riderLocation = fetchRiderLocation(order);
        Integer etaSeconds = etaService.computeEtaSeconds(order, riderLocation);

        ctx.recordOrderFacts(order.id(), order.status().name(), delay.reason(), delay.explanation(), etaSeconds);
        ctx.record(new ToolCallAudit("get_order_snapshot", args, true));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("found", true);
        result.put("order_id", order.id().toString());
        result.put("status", order.status().name());
        result.put("payment_status", order.paymentStatus().name());
        result.put("total", order.total().toPlainString());
        result.put("assigned_rider_id", order.assignedRiderId() == null ? null : order.assignedRiderId().toString());
        result.put("eta_seconds", etaSeconds);
        result.put("delay_reason", delay.reason());
        result.put("delay_explanation", delay.explanation());
        result.put("created_at", order.createdAt().toString());
        result.put("ready_at", order.readyAt() == null ? null : order.readyAt().toString());
        result.put("assigned_at", order.assignedAt() == null ? null : order.assignedAt().toString());
        result.put("picked_up_at", order.pickedUpAt() == null ? null : order.pickedUpAt().toString());
        result.put("delivered_at", order.deliveredAt() == null ? null : order.deliveredAt().toString());
        return result;
    }

    public Map<String, Object> getOrderEvents(AuthPrincipal actor, UUID orderId, SupportToolContext ctx) {
        Map<String, Object> args = Map.of("order_id", orderId.toString());
        Optional<OrderRecord> orderOpt = orderRepository.findById(orderId);
        if (orderOpt.isEmpty()) {
            ctx.record(new ToolCallAudit("get_order_events", args, false));
            return Map.of("found", false, "error", "ORDER_NOT_FOUND", "order_id", orderId.toString());
        }
        OrderRecord order = orderOpt.get();
        try {
            stateMachine.requireReadAccess(order, actor);
        } catch (ApiException ex) {
            ctx.record(new ToolCallAudit("get_order_events", args, false));
            return Map.of("found", false, "error", "FORBIDDEN", "order_id", orderId.toString());
        }

        List<OrderEventRow> events = orderEventRepository.findByOrderId(orderId);
        DelayAssessment delay = delayClassifier.classify(order, events, Instant.now());
        ctx.recordOrderFacts(order.id(), order.status().name(), delay.reason(), delay.explanation(), ctx.etaSeconds);
        ctx.record(new ToolCallAudit("get_order_events", args, true));

        List<Map<String, Object>> timeline = events.stream()
                .map(e -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("event_type", e.eventType());
                    item.put("actor_role", e.actorRole());
                    item.put("created_at", e.createdAt().toString());
                    item.put("metadata", e.metadataJson());
                    return item;
                })
                .toList();

        return Map.of(
                "found", true,
                "order_id", orderId.toString(),
                "status", order.status().name(),
                "delay_reason", delay.reason(),
                "delay_explanation", delay.explanation(),
                "events", timeline
        );
    }

    public Map<String, Object> getMyLatestOrder(AuthPrincipal actor, SupportToolContext ctx) {
        Optional<UUID> latestId = switch (actor.role()) {
            case CUSTOMER -> orderRepository.findLatestOrderIdForCustomer(actor.userId());
            case RESTAURANT -> orderRepository.findLatestOrderIdForRestaurant(actor.userId());
            case RIDER -> orderRepository.findLatestOrderIdForRider(actor.userId());
            case ADMIN -> orderRepository.findLatestOrderIdAny();
        };
        if (latestId.isEmpty()) {
            ctx.record(new ToolCallAudit("get_my_latest_order", Map.of(), false));
            return Map.of("found", false, "error", "NO_ORDERS_FOR_CALLER");
        }
        ctx.record(new ToolCallAudit("get_my_latest_order", Map.of(), true));
        return getOrderSnapshot(actor, latestId.get(), ctx);
    }

    private LatLng fetchRiderLocation(OrderRecord order) {
        if (order.assignedRiderId() == null) {
            return null;
        }
        try {
            return riderGeoStore.getRiderLocation(order.assignedRiderId()).orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static final class SupportToolContext {
        UUID orderId;
        String status;
        String delayReason;
        String delayExplanation;
        Integer etaSeconds;
        final List<ToolCallAudit> calls = new ArrayList<>();

        void record(ToolCallAudit audit) {
            calls.add(audit);
        }

        void recordOrderFacts(UUID orderId, String status, String delayReason, String delayExplanation, Integer etaSeconds) {
            this.orderId = orderId;
            this.status = status;
            this.delayReason = delayReason;
            this.delayExplanation = delayExplanation;
            this.etaSeconds = etaSeconds;
        }
    }
}
