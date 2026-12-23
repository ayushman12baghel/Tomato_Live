package com.tomato.orders;

import com.tomato.orders.OrderDtos.LatLng;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {

    private final JdbcClient jdbcClient;

    public OrderRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<OrderRecord> findById(UUID id) {
        return jdbcClient.sql("""
                SELECT id, customer_id, restaurant_id, assigned_rider_id, status, payment_status,
                       total, items::text AS items_json, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng,
                       paid_at, assigned_at, ready_at, picked_up_at, delivered_at, cancelled_at,
                       created_at, updated_at
                FROM orders
                WHERE id = :id
                """)
                .param("id", id)
                .query(OrderRepository::mapRow)
                .optional();
    }

    public Optional<OrderRecord> findByIdForUpdate(UUID id) {
        return jdbcClient.sql("""
                SELECT id, customer_id, restaurant_id, assigned_rider_id, status, payment_status,
                       total, items::text AS items_json, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng,
                       paid_at, assigned_at, ready_at, picked_up_at, delivered_at, cancelled_at,
                       created_at, updated_at
                FROM orders
                WHERE id = :id
                FOR UPDATE
                """)
                .param("id", id)
                .query(OrderRepository::mapRow)
                .optional();
    }

    public Optional<LatLng> findRestaurantCoords(UUID restaurantId) {
        return jdbcClient.sql("SELECT lat, lng FROM restaurants WHERE id = :id")
                .param("id", restaurantId)
                .query((rs, rowNum) -> new LatLng(rs.getDouble("lat"), rs.getDouble("lng")))
                .optional();
    }

    public Optional<LatLng> findCustomerDefaultCoords(UUID customerId) {
        return jdbcClient.sql("SELECT default_lat, default_lng FROM customers WHERE id = :id")
                .param("id", customerId)
                .query((rs, rowNum) -> new LatLng(rs.getDouble("default_lat"), rs.getDouble("default_lng")))
                .optional();
    }

    public void insertOrder(
            UUID id,
            UUID customerId,
            UUID restaurantId,
            BigDecimal total,
            String itemsJson,
            LatLng pickup,
            LatLng dropoff
    ) {
        jdbcClient.sql("""
                INSERT INTO orders (
                    id, customer_id, restaurant_id, status, payment_status,
                    total, items, pickup_lat, pickup_lng, dropoff_lat, dropoff_lng
                ) VALUES (
                    :id, :customerId, :restaurantId, 'PLACED', 'PENDING',
                    :total, CAST(:items AS jsonb), :pickupLat, :pickupLng, :dropoffLat, :dropoffLng
                )
                """)
                .param("id", id)
                .param("customerId", customerId)
                .param("restaurantId", restaurantId)
                .param("total", total)
                .param("items", itemsJson)
                .param("pickupLat", pickup.lat())
                .param("pickupLng", pickup.lng())
                .param("dropoffLat", dropoff.lat())
                .param("dropoffLng", dropoff.lng())
                .update();
    }

    public Optional<IdempotencyRecord> findIdempotencyKey(UUID userId, String key) {
        return jdbcClient.sql("""
                SELECT request_hash, order_id
                FROM idempotency_keys
                WHERE user_id = :userId AND idempotency_key = :key
                """)
                .param("userId", userId)
                .param("key", key)
                .query((rs, rowNum) -> new IdempotencyRecord(
                        rs.getString("request_hash"),
                        rs.getObject("order_id", UUID.class)))
                .optional();
    }

    public void insertIdempotencyKey(UUID userId, String key, String requestHash, UUID orderId) {
        jdbcClient.sql("""
                INSERT INTO idempotency_keys (user_id, idempotency_key, request_hash, order_id)
                VALUES (:userId, :key, :requestHash, :orderId)
                """)
                .param("userId", userId)
                .param("key", key)
                .param("requestHash", requestHash)
                .param("orderId", orderId)
                .update();
    }

    public int updateStatus(UUID orderId, OrderStatus fromStatus, OrderStatus toStatus) {
        String timestampSet = switch (toStatus) {
            case READY -> ", ready_at = NOW()";
            case PICKED_UP -> ", picked_up_at = NOW()";
            case DELIVERED -> ", delivered_at = NOW()";
            case CANCELLED -> ", cancelled_at = NOW()";
            default -> "";
        };
        return jdbcClient.sql("UPDATE orders SET status = :toStatus, updated_at = NOW()"
                        + timestampSet
                        + " WHERE id = :orderId AND status = :fromStatus")
                .param("toStatus", toStatus.name())
                .param("orderId", orderId)
                .param("fromStatus", fromStatus.name())
                .update();
    }

    public int cancelPendingOffersForOrder(UUID orderId) {
        return jdbcClient.sql("""
                UPDATE offers
                SET status = 'CANCELLED', responded_at = NOW()
                WHERE order_id = :orderId AND status = 'PENDING'
                """)
                .param("orderId", orderId)
                .update();
    }

    public int decrementRiderActiveOrders(UUID riderId) {
        return jdbcClient.sql("""
                UPDATE riders
                SET active_orders_count = active_orders_count - 1
                WHERE id = :riderId AND active_orders_count > 0
                """)
                .param("riderId", riderId)
                .update();
    }

    public int markPaymentSucceeded(UUID orderId) {
        return jdbcClient.sql("""
                UPDATE orders
                SET payment_status = 'PAID', paid_at = NOW(), updated_at = NOW()
                WHERE id = :orderId AND payment_status <> 'PAID'
                """)
                .param("orderId", orderId)
                .update();
    }

    public int markPaymentFailedIfPending(UUID orderId) {
        return jdbcClient.sql("""
                UPDATE orders
                SET payment_status = 'FAILED', updated_at = NOW()
                WHERE id = :orderId AND payment_status = 'PENDING'
                """)
                .param("orderId", orderId)
                .update();
    }

    public Optional<UUID> findLatestOrderIdForCustomer(UUID customerId) {
        return jdbcClient.sql("""
                SELECT id FROM orders WHERE customer_id = :userId ORDER BY created_at DESC LIMIT 1
                """)
                .param("userId", customerId)
                .query(UUID.class)
                .optional();
    }

    public Optional<UUID> findLatestOrderIdForRestaurant(UUID restaurantId) {
        return jdbcClient.sql("""
                SELECT id FROM orders WHERE restaurant_id = :userId ORDER BY created_at DESC LIMIT 1
                """)
                .param("userId", restaurantId)
                .query(UUID.class)
                .optional();
    }

    public Optional<UUID> findLatestOrderIdForRider(UUID riderId) {
        return jdbcClient.sql("""
                SELECT id FROM orders WHERE assigned_rider_id = :userId ORDER BY updated_at DESC LIMIT 1
                """)
                .param("userId", riderId)
                .query(UUID.class)
                .optional();
    }

    public Optional<UUID> findLatestOrderIdAny() {
        return jdbcClient.sql("SELECT id FROM orders ORDER BY created_at DESC LIMIT 1")
                .query(UUID.class)
                .optional();
    }

    public record IdempotencyRecord(String requestHash, UUID orderId) {
    }

    private static OrderRecord mapRow(ResultSet rs, int rowNum) throws SQLException {
        return new OrderRecord(
                rs.getObject("id", UUID.class),
                rs.getObject("customer_id", UUID.class),
                rs.getObject("restaurant_id", UUID.class),
                rs.getObject("assigned_rider_id", UUID.class),
                OrderStatus.valueOf(rs.getString("status")),
                PaymentStatus.valueOf(rs.getString("payment_status")),
                rs.getBigDecimal("total"),
                rs.getString("items_json"),
                rs.getDouble("pickup_lat"),
                rs.getDouble("pickup_lng"),
                rs.getDouble("dropoff_lat"),
                rs.getDouble("dropoff_lng"),
                toInstant(rs.getTimestamp("paid_at")),
                toInstant(rs.getTimestamp("assigned_at")),
                toInstant(rs.getTimestamp("ready_at")),
                toInstant(rs.getTimestamp("picked_up_at")),
                toInstant(rs.getTimestamp("delivered_at")),
                toInstant(rs.getTimestamp("cancelled_at")),
                toInstant(rs.getTimestamp("created_at")),
                toInstant(rs.getTimestamp("updated_at"))
        );
    }

    private static Instant toInstant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
