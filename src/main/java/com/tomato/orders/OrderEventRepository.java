package com.tomato.orders;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderEventRepository {

    private final JdbcClient jdbcClient;
    private final ObjectMapper objectMapper;

    public OrderEventRepository(JdbcClient jdbcClient, ObjectMapper objectMapper) {
        this.jdbcClient = jdbcClient;
        this.objectMapper = objectMapper;
    }

    public void append(UUID orderId, String eventType, UUID actorId, String actorRole, Map<String, ?> metadata) {
        String metadataJson = toJson(metadata == null ? Map.of() : metadata);
        jdbcClient.sql("""
                INSERT INTO order_events (order_id, event_type, actor_id, actor_role, metadata)
                VALUES (:orderId, :eventType, :actorId, :actorRole, CAST(:metadata AS jsonb))
                """)
                .param("orderId", orderId)
                .param("eventType", eventType)
                .param("actorId", actorId)
                .param("actorRole", actorRole)
                .param("metadata", metadataJson)
                .update();
    }

    private String toJson(Map<String, ?> metadata) {
        try {
            return objectMapper.writeValueAsString(metadata);
        } catch (JsonProcessingException ex) {
            return "{}";
        }
    }
}
