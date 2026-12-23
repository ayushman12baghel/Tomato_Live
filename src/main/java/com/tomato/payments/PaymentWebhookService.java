package com.tomato.payments;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.common.ApiException;
import com.tomato.orders.OrderEventRepository;
import com.tomato.orders.OrderRecord;
import com.tomato.orders.OrderRepository;
import com.tomato.payments.PaymentWebhookDtos.PaymentData;
import com.tomato.payments.PaymentWebhookDtos.PaymentWebhookEvent;
import com.tomato.payments.PaymentWebhookDtos.WebhookAck;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentWebhookService {

    private static final String PAYMENT_SUCCEEDED = "payment.succeeded";
    private static final String PAYMENT_FAILED = "payment.failed";

    private final PaymentWebhookSignatureVerifier signatureVerifier;
    private final PaymentWebhookRepository webhookRepository;
    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final ObjectMapper objectMapper;

    public PaymentWebhookService(
            PaymentWebhookSignatureVerifier signatureVerifier,
            PaymentWebhookRepository webhookRepository,
            OrderRepository orderRepository,
            OrderEventRepository orderEventRepository,
            ObjectMapper objectMapper
    ) {
        this.signatureVerifier = signatureVerifier;
        this.webhookRepository = webhookRepository;
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public WebhookAck handleWebhook(String signatureHeader, byte[] rawBody) {
        // 1. Verify HMAC on exact raw bytes BEFORE parsing JSON.
        signatureVerifier.verify(signatureHeader, rawBody);

        // 2. Parse payload cleanly after authenticity is confirmed.
        PaymentWebhookEvent event = parsePayload(rawBody);
        if (event.id() == null || event.id().isBlank() || event.type() == null || event.type().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "Webhook payload must include non-empty id and type");
        }

        PaymentData data = event.data();
        boolean isNew = webhookRepository.insertEventIfAbsent(
                event.id().trim(),
                event.type().trim(),
                data == null ? null : data.orderId()
        );
        if (!isNew) {
            return new WebhookAck(true, true, false);
        }

        if (PAYMENT_SUCCEEDED.equals(event.type())) {
            processPaymentSucceeded(event.id(), data);
            return new WebhookAck(true, false, false);
        }
        if (PAYMENT_FAILED.equals(event.type())) {
            processPaymentFailed(event.id(), data);
            return new WebhookAck(true, false, false);
        }
        return new WebhookAck(true, false, true);
    }

    private void processPaymentSucceeded(String eventId, PaymentData data) {
        if (data == null || data.orderId() == null || data.amount() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "payment.succeeded requires data.order_id and data.amount");
        }
        OrderRecord order = orderRepository.findByIdForUpdate(data.orderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "Order not found for payment webhook: " + data.orderId()));

        // Use BigDecimal.compareTo so 250.0 and 250.00 match (equals() would fail on scale).
        if (data.amount().compareTo(order.total()) != 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "AMOUNT_MISMATCH",
                    "Webhook amount does not match order total");
        }

        // Only mark PAID; never auto-transition PLACED -> ACCEPTED (restaurant accepts explicitly).
        int updated = orderRepository.markPaymentSucceeded(order.id());
        if (updated == 1) {
            orderEventRepository.append(order.id(), "PAYMENT_SUCCEEDED", null, "PAYMENT_PROVIDER",
                    Map.of("event_id", eventId, "amount", data.amount().toPlainString()));
        }
    }

    private void processPaymentFailed(String eventId, PaymentData data) {
        if (data == null || data.orderId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "payment.failed requires data.order_id");
        }
        int updated = orderRepository.markPaymentFailedIfPending(data.orderId());
        if (updated == 1) {
            orderEventRepository.append(data.orderId(), "PAYMENT_FAILED", null, "PAYMENT_PROVIDER",
                    Map.of("event_id", eventId));
        }
    }

    private PaymentWebhookEvent parsePayload(byte[] rawBody) {
        try {
            return objectMapper.readValue(rawBody, PaymentWebhookEvent.class);
        } catch (IOException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MALFORMED_JSON",
                    "Webhook body is not valid JSON");
        }
    }
}
