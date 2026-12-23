package com.tomato.dispatch;

import com.tomato.common.ApiException;
import com.tomato.orders.OrderEventRepository;
import com.tomato.riders.RiderDtos.OfferSummary;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class DispatchRepository {

    private final JdbcClient jdbcClient;
    private final OrderEventRepository orderEventRepository;

    public DispatchRepository(JdbcClient jdbcClient, OrderEventRepository orderEventRepository) {
        this.jdbcClient = jdbcClient;
        this.orderEventRepository = orderEventRepository;
    }

    public Optional<DispatchOrderSnapshot> findOrderForDispatch(UUID orderId) {
        return jdbcClient.sql("""
                SELECT id, status, assigned_rider_id, pickup_lat, pickup_lng
                FROM orders
                WHERE id = :orderId
                """)
                .param("orderId", orderId)
                .query((rs, rowNum) -> new DispatchOrderSnapshot(
                        rs.getObject("id", UUID.class),
                        rs.getString("status"),
                        rs.getObject("assigned_rider_id", UUID.class),
                        rs.getDouble("pickup_lat"),
                        rs.getDouble("pickup_lng")
                ))
                .optional();
    }

    public boolean hasActivePendingOffer(UUID orderId) {
        Boolean exists = jdbcClient.sql("""
                SELECT EXISTS (
                    SELECT 1 FROM offers
                    WHERE order_id = :orderId AND status = 'PENDING' AND expires_at > NOW()
                )
                """)
                .param("orderId", orderId)
                .query(Boolean.class)
                .single();
        return Boolean.TRUE.equals(exists);
    }

    /**
     * Filters online candidate riders by effective capacity (active + unexpired pending < capacity)
     * and per-order offer cooldown, preserving nearest-distance order while prioritizing riders
     * with zero pending offers to prevent offer-spamming a single rider during bursts.
     */
    public List<UUID> selectEligibleRiders(UUID orderId, List<UUID> orderedOnlineIds, long cooldownSeconds) {
        if (orderedOnlineIds.isEmpty()) {
            return List.of();
        }
        Map<UUID, Integer> distanceRank = new HashMap<>(orderedOnlineIds.size());
        for (int i = 0; i < orderedOnlineIds.size(); i++) {
            distanceRank.put(orderedOnlineIds.get(i), i);
        }

        List<CandidateRow> eligible = jdbcClient.sql("""
                SELECT r.id,
                       r.capacity,
                       r.active_orders_count,
                       COUNT(o.id) AS pending_count
                FROM riders r
                LEFT JOIN offers o
                       ON o.rider_id = r.id
                      AND o.status = 'PENDING'
                      AND o.expires_at > NOW()
                WHERE r.id IN (:candidateIds)
                  AND NOT EXISTS (
                      SELECT 1 FROM offers prev
                      WHERE prev.order_id = :orderId
                        AND prev.rider_id = r.id
                        AND prev.status IN ('PENDING', 'EXPIRED')
                        AND prev.created_at > NOW() - make_interval(secs => :cooldownSeconds)
                  )
                GROUP BY r.id, r.capacity, r.active_orders_count
                HAVING (r.active_orders_count + COUNT(o.id)) < r.capacity
                """)
                .param("candidateIds", orderedOnlineIds)
                .param("orderId", orderId)
                .param("cooldownSeconds", (double) cooldownSeconds)
                .query((rs, rowNum) -> new CandidateRow(
                        rs.getObject("id", UUID.class),
                        rs.getLong("pending_count")
                ))
                .list();

        return eligible.stream()
                .sorted(Comparator
                        .comparingInt((CandidateRow c) -> c.pendingCount() == 0 ? 0 : 1)
                        .thenComparingInt(c -> distanceRank.getOrDefault(c.riderId(), Integer.MAX_VALUE)))
                .map(CandidateRow::riderId)
                .toList();
    }

    /**
     * Atomically reserves and creates a PENDING offer for riderId if order is still READY/unassigned
     * and rider still has capacity after counting unexpired pending offers.
     */
    @Transactional
    public Optional<CreatedOffer> tryCreateOffer(UUID orderId, UUID riderId, int timeoutSeconds) {
        // Lock rider row first to prevent two concurrent offer creations over-offering one rider.
        Optional<RiderCapacityRow> riderOpt = jdbcClient.sql("""
                SELECT capacity, active_orders_count
                FROM riders
                WHERE id = :riderId
                FOR UPDATE
                """)
                .param("riderId", riderId)
                .query((rs, rowNum) -> new RiderCapacityRow(
                        rs.getInt("capacity"),
                        rs.getInt("active_orders_count")
                ))
                .optional();
        if (riderOpt.isEmpty()) {
            return Optional.empty();
        }

        RiderCapacityRow rider = riderOpt.get();
        int pendingCount = jdbcClient.sql("""
                SELECT COUNT(*) FROM offers
                WHERE rider_id = :riderId AND status = 'PENDING' AND expires_at > NOW()
                """)
                .param("riderId", riderId)
                .query(Integer.class)
                .single();
        if (rider.activeOrdersCount() + pendingCount >= rider.capacity()) {
            return Optional.empty();
        }

        Optional<String> orderStatus = jdbcClient.sql("""
                SELECT status FROM orders
                WHERE id = :orderId AND assigned_rider_id IS NULL
                """)
                .param("orderId", orderId)
                .query(String.class)
                .optional();
        if (orderStatus.isEmpty() || !"READY".equals(orderStatus.get())) {
            return Optional.empty();
        }

        UUID offerId = UUID.randomUUID();
        try {
            Timestamp expiresTs = jdbcClient.sql("""
                    INSERT INTO offers (id, order_id, rider_id, status, expires_at)
                    VALUES (:offerId, :orderId, :riderId, 'PENDING', NOW() + make_interval(secs => :timeoutSeconds))
                    RETURNING expires_at
                    """)
                    .param("offerId", offerId)
                    .param("orderId", orderId)
                    .param("riderId", riderId)
                    .param("timeoutSeconds", (double) timeoutSeconds)
                    .query(Timestamp.class)
                    .single();

            orderEventRepository.append(orderId, "OFFER_CREATED", riderId, "SYSTEM",
                    Map.of("offer_id", offerId.toString(), "rider_id", riderId.toString(),
                            "timeout_seconds", timeoutSeconds));
            return Optional.of(new CreatedOffer(offerId, expiresTs.toInstant()));
        } catch (DuplicateKeyException ex) {
            // uq_offers_active_order already has a PENDING or ACCEPTED offer for this order.
            return Optional.empty();
        }
    }

    public List<OfferSummary> findActiveOffersForRider(UUID riderId) {
        return jdbcClient.sql("""
                SELECT id, order_id
                FROM offers
                WHERE rider_id = :riderId
                  AND status = 'PENDING'
                  AND expires_at > NOW()
                ORDER BY created_at ASC
                """)
                .param("riderId", riderId)
                .query((rs, rowNum) -> new OfferSummary(
                        rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class)
                ))
                .list();
    }

    /**
     * Atomically accepts an offer using three conditional UPDATEs in consistent lock order:
     * offers -> orders -> riders. Any 0-row update rolls back the entire transaction.
     */
    @Transactional
    public UUID acceptOfferAtomic(UUID offerId, UUID riderId) {
        // 1. Lock and claim the offer ONLY if pending, owned by riderId, and unexpired.
        Optional<UUID> orderIdOpt = jdbcClient.sql("""
                UPDATE offers
                SET status = 'ACCEPTED', responded_at = NOW()
                WHERE id = :offerId
                  AND rider_id = :riderId
                  AND status = 'PENDING'
                  AND expires_at > NOW()
                RETURNING order_id
                """)
                .param("offerId", offerId)
                .param("riderId", riderId)
                .query(UUID.class)
                .optional();

        if (orderIdOpt.isEmpty()) {
            throw diagnoseFailedOfferClaim(offerId, riderId);
        }
        UUID orderId = orderIdOpt.get();

        // 2. Assign the order ONLY if still READY and unassigned.
        int orderUpdated = jdbcClient.sql("""
                UPDATE orders
                SET assigned_rider_id = :riderId, assigned_at = NOW(), updated_at = NOW()
                WHERE id = :orderId
                  AND assigned_rider_id IS NULL
                  AND status = 'READY'
                """)
                .param("riderId", riderId)
                .param("orderId", orderId)
                .update();
        if (orderUpdated == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_UNAVAILABLE",
                    "Order is no longer available for assignment");
        }

        // 3. Increment rider load ONLY if below capacity.
        int riderUpdated = jdbcClient.sql("""
                UPDATE riders
                SET active_orders_count = active_orders_count + 1
                WHERE id = :riderId
                  AND active_orders_count < capacity
                """)
                .param("riderId", riderId)
                .update();
        if (riderUpdated == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "RIDER_AT_CAPACITY",
                    "Rider has reached maximum concurrent order capacity");
        }

        orderEventRepository.append(orderId, "RIDER_ASSIGNED", riderId, "RIDER",
                Map.of("offer_id", offerId.toString(), "rider_id", riderId.toString()));
        return orderId;
    }

    /**
     * Atomically expires a pending offer only if still PENDING and past expires_at.
     * Returns order_id only if this call actually expired the row (safe against accept race).
     */
    @Transactional
    public Optional<UUID> expireOfferIfDue(UUID offerId) {
        Optional<UUID> orderIdOpt = jdbcClient.sql("""
                UPDATE offers
                SET status = 'EXPIRED', responded_at = NOW()
                WHERE id = :offerId
                  AND status = 'PENDING'
                  AND expires_at <= NOW()
                RETURNING order_id
                """)
                .param("offerId", offerId)
                .query(UUID.class)
                .optional();

        orderIdOpt.ifPresent(orderId ->
                orderEventRepository.append(orderId, "OFFER_EXPIRED", null, "SYSTEM",
                        Map.of("offer_id", offerId.toString())));
        return orderIdOpt;
    }

    public List<UUID> findDueExpiredOfferIds(int limit) {
        return jdbcClient.sql("""
                SELECT id FROM offers
                WHERE status = 'PENDING' AND expires_at <= NOW()
                ORDER BY expires_at ASC
                LIMIT :limit
                """)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    public List<PendingOfferSchedule> findUpcomingPendingOffers(int limit) {
        return jdbcClient.sql("""
                SELECT id, expires_at FROM offers
                WHERE status = 'PENDING' AND expires_at > NOW()
                ORDER BY expires_at ASC
                LIMIT :limit
                """)
                .param("limit", limit)
                .query((rs, rowNum) -> new PendingOfferSchedule(
                        rs.getObject("id", UUID.class),
                        rs.getTimestamp("expires_at").toInstant()
                ))
                .list();
    }

    public List<UUID> findOrphanedReadyOrderIds(int limit) {
        return jdbcClient.sql("""
                SELECT o.id
                FROM orders o
                WHERE o.status = 'READY'
                  AND o.assigned_rider_id IS NULL
                  AND NOT EXISTS (
                      SELECT 1 FROM offers f
                      WHERE f.order_id = o.id
                        AND f.status = 'PENDING'
                        AND f.expires_at > NOW()
                  )
                ORDER BY o.ready_at ASC NULLS FIRST
                LIMIT :limit
                """)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    public List<ActiveRiderOrder> findActiveAssignedOrders() {
        return jdbcClient.sql("""
                SELECT assigned_rider_id, id
                FROM orders
                WHERE assigned_rider_id IS NOT NULL
                  AND status IN ('READY', 'PICKED_UP')
                """)
                .query((rs, rowNum) -> new ActiveRiderOrder(
                        rs.getObject("assigned_rider_id", UUID.class),
                        rs.getObject("id", UUID.class)
                ))
                .list();
    }

    private ApiException diagnoseFailedOfferClaim(UUID offerId, UUID riderId) {
        Optional<OfferStateRow> rowOpt = jdbcClient.sql("""
                SELECT rider_id, status, (expires_at <= NOW()) AS expired
                FROM offers
                WHERE id = :offerId
                """)
                .param("offerId", offerId)
                .query((rs, rowNum) -> new OfferStateRow(
                        rs.getObject("rider_id", UUID.class),
                        rs.getString("status"),
                        rs.getBoolean("expired")
                ))
                .optional();

        if (rowOpt.isEmpty()) {
            return new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND", "Offer not found");
        }
        OfferStateRow row = rowOpt.get();
        if (!row.riderId().equals(riderId)) {
            return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Offer belongs to another rider");
        }
        if ("EXPIRED".equals(row.status()) || row.expired()) {
            return new ApiException(HttpStatus.CONFLICT, "OFFER_EXPIRED", "Offer has expired");
        }
        return new ApiException(HttpStatus.CONFLICT, "OFFER_NOT_PENDING",
                "Offer is already in state " + row.status());
    }

    public record DispatchOrderSnapshot(UUID id, String status, UUID assignedRiderId, double pickupLat, double pickupLng) {
    }

    public record CreatedOffer(UUID offerId, Instant expiresAt) {
    }

    public record PendingOfferSchedule(UUID offerId, Instant expiresAt) {
    }

    public record ActiveRiderOrder(UUID riderId, UUID orderId) {
    }

    private record CandidateRow(UUID riderId, long pendingCount) {
    }

    private record RiderCapacityRow(int capacity, int activeOrdersCount) {
    }

    private record OfferStateRow(UUID riderId, String status, boolean expired) {
    }
}
