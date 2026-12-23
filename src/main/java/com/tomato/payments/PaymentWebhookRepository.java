package com.tomato.payments;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentWebhookRepository {

    private final JdbcClient jdbcClient;

    public PaymentWebhookRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    /**
     * Atomically records a webhook event ID. Returns true if newly inserted, false on replay.
     */
    public boolean insertEventIfAbsent(String eventId, String eventType, UUID orderId) {
        int rows = jdbcClient.sql("""
                INSERT INTO webhook_events (event_id, event_type, order_id)
                VALUES (:eventId, :eventType, :orderId)
                ON CONFLICT (event_id) DO NOTHING
                """)
                .param("eventId", eventId)
                .param("eventType", eventType)
                .param("orderId", orderId)
                .update();
        return rows == 1;
    }
}
