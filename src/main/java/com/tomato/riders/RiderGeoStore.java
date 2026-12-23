package com.tomato.riders;

import com.tomato.common.RedisKeys;
import com.tomato.config.AppProperties;
import com.tomato.orders.OrderClosedForRiderEvent;
import com.tomato.orders.OrderDtos.LatLng;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.DistanceUnit;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoSearchCommandArgs;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class RiderGeoStore {

    private final StringRedisTemplate redisTemplate;
    private final AppProperties properties;

    public RiderGeoStore(StringRedisTemplate redisTemplate, AppProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    /**
     * Records rider coordinates and heartbeat strictly in Redis (O(log N), zero Postgres writes).
     */
    public Set<String> recordLocationAndGetActiveOrders(UUID riderId, double lat, double lng) {
        String member = riderId.toString();
        double nowEpochSec = Instant.now().toEpochMilli() / 1000.0;
        // Redis GEOADD / Spring Point expects (longitude, latitude) — NEVER (lat, lng).
        redisTemplate.opsForGeo().add(RedisKeys.RIDERS_GEO, new Point(lng, lat), member);
        redisTemplate.opsForZSet().add(RedisKeys.RIDERS_HEARTBEAT, member, nowEpochSec);
        Set<String> activeOrders = redisTemplate.opsForSet().members(RedisKeys.riderActiveOrders(member));
        return activeOrders == null ? Set.of() : activeOrders;
    }

    /**
     * Queries nearest riders within radiusKm and keeps only those with a heartbeat inside TTL (60s).
     * Preserves ascending distance order from Redis GEOSEARCH.
     */
    public List<UUID> findNearestOnlineRiders(double lat, double lng, double radiusKm, int limit) {
        GeoResults<GeoLocation<String>> results = redisTemplate.opsForGeo().search(
                RedisKeys.RIDERS_GEO,
                GeoReference.fromCoordinate(lng, lat),
                new Distance(radiusKm, DistanceUnit.KILOMETERS),
                GeoSearchCommandArgs.newGeoSearchArgs().sortAscending().limit(limit)
        );
        if (results == null || results.getContent().isEmpty()) {
            return List.of();
        }

        List<String> candidateMembers = new ArrayList<>(results.getContent().size());
        for (GeoResult<GeoLocation<String>> result : results.getContent()) {
            String name = result.getContent().getName();
            if (name != null) {
                candidateMembers.add(name);
            }
        }
        if (candidateMembers.isEmpty()) {
            return List.of();
        }

        // Single ZMSCORE call instead of N ZSCORE calls.
        List<Double> scores = redisTemplate.opsForZSet().score(
                RedisKeys.RIDERS_HEARTBEAT,
                candidateMembers.toArray()
        );
        double minValidHeartbeat = (Instant.now().toEpochMilli() / 1000.0)
                - properties.rider().heartbeatTtlSeconds();

        List<UUID> online = new ArrayList<>(candidateMembers.size());
        for (int i = 0; i < candidateMembers.size(); i++) {
            Double score = (scores != null && i < scores.size()) ? scores.get(i) : null;
            if (score != null && score >= minValidHeartbeat) {
                try {
                    online.add(UUID.fromString(candidateMembers.get(i)));
                } catch (IllegalArgumentException ignored) {
                    // Skip malformed member IDs defensively.
                }
            }
        }
        return online;
    }

    public Optional<LatLng> getRiderLocation(UUID riderId) {
        List<Point> points = redisTemplate.opsForGeo().position(RedisKeys.RIDERS_GEO, riderId.toString());
        if (points == null || points.isEmpty() || points.get(0) == null) {
            return Optional.empty();
        }
        Point p = points.get(0);
        // Spring Point stores x=lng, y=lat.
        return Optional.of(new LatLng(p.getY(), p.getX()));
    }

    public void addActiveOrder(UUID riderId, UUID orderId) {
        redisTemplate.opsForSet().add(RedisKeys.riderActiveOrders(riderId.toString()), orderId.toString());
    }

    public void removeActiveOrder(UUID riderId, UUID orderId) {
        redisTemplate.opsForSet().remove(RedisKeys.riderActiveOrders(riderId.toString()), orderId.toString());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderClosedForRider(OrderClosedForRiderEvent event) {
        removeActiveOrder(event.riderId(), event.orderId());
    }
}
