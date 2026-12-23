package com.tomato.payments;

import com.tomato.payments.PaymentWebhookDtos.PaymentWebhookEvent;
import com.tomato.payments.PaymentWebhookDtos.WebhookAck;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments")
public class PaymentWebhookController {

    private final PaymentWebhookService webhookService;

    public PaymentWebhookController(PaymentWebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @PostMapping("/webhook")
    @Operation(
            summary = "Handle signed payment provider webhook (HMAC-SHA256 over raw body)",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    required = true,
                    content = @Content(schema = @Schema(implementation = PaymentWebhookEvent.class))
            )
    )
    public WebhookAck handleWebhook(
            @RequestHeader(value = "X-Signature", required = false) String signatureHeader,
            @RequestBody byte[] rawBody
    ) {
        return webhookService.handleWebhook(signatureHeader, rawBody);
    }
}
