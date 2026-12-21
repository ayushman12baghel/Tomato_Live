package com.tomato.eval;

import com.tomato.auth.JwtService;
import com.tomato.auth.Role;
import com.tomato.common.GeoUtils;
import com.tomato.common.RedisKeys;
import com.tomato.config.AppProperties;
import com.tomato.eval.EvalDtos.EvalActorsRequest;
import com.tomato.eval.EvalDtos.EvalActorsResponse;
import com.tomato.eval.EvalDtos.EvalCustomer;
import com.tomato.eval.EvalDtos.EvalRestaurant;
import com.tomato.eval.EvalDtos.EvalRider;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class EvalService {

    private final JdbcClient jdbcClient;
    private final StringRedisTemplate redisTemplate;
    private final JwtService jwtService;
    private final AppProperties properties;

    public EvalService(
            JdbcClient jdbcClient,
            StringRedisTemplate redisTemplate,
            JwtService jwtService,
            AppProperties properties
    ) {
        this.jdbcClient = jdbcClient;
        this.redisTemplate = redisTemplate;
        this.jwtService = jwtService;
        this.properties = properties;
    }

    @Transactional
    public EvalActorsResponse createActors(EvalActorsRequest request) {
        int riderCount = request.riders() == null ? 0 : request.riders();
        int restaurantCount = request.restaurants() == null ? 0 : request.restaurants();
        int customerCount = request.customers() == null ? 0 : request.customers();
        int capacity = request.riderCapacity() == null ? 2 : request.riderCapacity();

        double baseLat = request.near() != null ? request.near().lat() : properties.geo().defaultLat();
        double baseLng = request.near() != null ? request.near().lng() : properties.geo().defaultLng();

        List<EvalRider> riders = new ArrayList<>(riderCount);
        Map<String, Point> riderGeoPoints = new HashMap<>(riderCount);
        Set<TypedTuple<String>> heartbeatTuples = new HashSet<>(riderCount);
        double nowEpochSec = Instant.now().toEpochMilli() / 1000.0;

        for (int i = 0; i < riderCount; i++) {
            UUID id = UUID.randomUUID();
            double[] coords = jitter(baseLat, baseLng, 350.0);
            insertUser(id, Role.RIDER, "eval-rider-" + i);
            jdbcClient.sql("""
                    INSERT INTO riders (id, capacity, active_orders_count, last_lat, last_lng)
                    VALUES (:id, :capacity, 0, :lat, :lng)
                    """)
                    .param("id", id)
                    .param("capacity", capacity)
                    .param("lat", coords[0])
                    .param("lng", coords[1])
                    .update();

            // Redis GEOADD / Spring Point takes (longitude, latitude) — NEVER (lat, lng).
            riderGeoPoints.put(id.toString(), new Point(coords[1], coords[0]));
            heartbeatTuples.add(new DefaultTypedTuple<>(id.toString(), nowEpochSec));
            riders.add(new EvalRider(id, jwtService.generateToken(id, Role.RIDER), capacity));
        }

        List<EvalRestaurant> restaurants = new ArrayList<>(restaurantCount);
        for (int i = 0; i < restaurantCount; i++) {
            UUID id = UUID.randomUUID();
            double[] coords = jitter(baseLat, baseLng, 200.0);
            String name = "eval-restaurant-" + i;
            insertUser(id, Role.RESTAURANT, name);
            jdbcClient.sql("""
                    INSERT INTO restaurants (id, name, lat, lng)
                    VALUES (:id, :name, :lat, :lng)
                    """)
                    .param("id", id)
                    .param("name", name)
                    .param("lat", coords[0])
                    .param("lng", coords[1])
                    .update();
            restaurants.add(new EvalRestaurant(id, jwtService.generateToken(id, Role.RESTAURANT)));
        }

        List<EvalCustomer> customers = new ArrayList<>(customerCount);
        for (int i = 0; i < customerCount; i++) {
            UUID id = UUID.randomUUID();
            double[] coords = jitter(baseLat, baseLng, 450.0);
            insertUser(id, Role.CUSTOMER, "eval-customer-" + i);
            jdbcClient.sql("""
                    INSERT INTO customers (id, default_lat, default_lng)
                    VALUES (:id, :lat, :lng)
                    """)
                    .param("id", id)
                    .param("lat", coords[0])
                    .param("lng", coords[1])
                    .update();
            customers.add(new EvalCustomer(id, jwtService.generateToken(id, Role.CUSTOMER)));
        }

        if (!riderGeoPoints.isEmpty()) {
            // Seed Redis only after Postgres commit so rolled-back riders never appear online.
            // Batch GEOADD and ZADD into 1 command each to conserve Redis command quota.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    redisTemplate.opsForGeo().add(RedisKeys.RIDERS_GEO, riderGeoPoints);
                    redisTemplate.opsForZSet().add(RedisKeys.RIDERS_HEARTBEAT, heartbeatTuples);
                }
            });
        }

        return new EvalActorsResponse(riders, restaurants, customers);
    }

    private void insertUser(UUID id, Role role, String name) {
        jdbcClient.sql("INSERT INTO users (id, role, name) VALUES (:id, :role, :name)")
                .param("id", id)
                .param("role", role.name())
                .param("name", name)
                .update();
    }

    private double[] jitter(double baseLat, double baseLng, double maxMeters) {
        ThreadLocalRandom rng = ThreadLocalRandom.current();
        double angle = rng.nextDouble(0, 2 * Math.PI);
        double dist = Math.sqrt(rng.nextDouble()) * maxMeters;
        return GeoUtils.offsetPoint(baseLat, baseLng, Math.sin(angle) * dist, Math.cos(angle) * dist);
    }
}
