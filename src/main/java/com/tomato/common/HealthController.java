package com.tomato.common;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Health")
public class HealthController {

    private final JdbcClient jdbcClient;
    private final StringRedisTemplate redisTemplate;

    public HealthController(JdbcClient jdbcClient, StringRedisTemplate redisTemplate) {
        this.jdbcClient = jdbcClient;
        this.redisTemplate = redisTemplate;
    }

    @GetMapping("/health")
    @Operation(summary = "Liveness check")
    public Map<String, String> liveness() {
        return Map.of("status", "ok");
    }

    @GetMapping("/health/ready")
    @Operation(summary = "Readiness check for PostgreSQL and Redis")
    public ResponseEntity<Map<String, Object>> readiness() {
        Map<String, Object> body = new LinkedHashMap<>();
        boolean pgOk = checkPostgres();
        boolean redisOk = checkRedis();
        boolean healthy = pgOk && redisOk;
        body.put("status", healthy ? "ok" : "degraded");
        body.put("postgres", pgOk ? "ok" : "down");
        body.put("redis", redisOk ? "ok" : "down");
        return ResponseEntity.status(healthy ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }

    private boolean checkPostgres() {
        try {
            Integer one = jdbcClient.sql("SELECT 1").query(Integer.class).single();
            return Integer.valueOf(1).equals(one);
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean checkRedis() {
        try {
            String pong = redisTemplate.execute((RedisCallback<String>) conn -> conn.ping());
            return "PONG".equalsIgnoreCase(pong);
        } catch (Exception ex) {
            return false;
        }
    }
}
