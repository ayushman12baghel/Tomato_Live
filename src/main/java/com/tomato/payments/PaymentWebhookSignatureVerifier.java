package com.tomato.payments;

import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class PaymentWebhookSignatureVerifier {

    private static final String HMAC_SHA256 = "HmacSHA256";
    private final AppProperties properties;

    public PaymentWebhookSignatureVerifier(AppProperties properties) {
        this.properties = properties;
    }

    public void verify(String signatureHeader, byte[] rawBody) {
        verify(signatureHeader, rawBody, Instant.now().getEpochSecond());
    }

    void verify(String signatureHeader, byte[] rawBody, long nowEpochSec) {
        String secret = properties.payments().webhookSecret();
        if (secret == null || secret.isBlank()) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "WEBHOOK_SECRET_NOT_CONFIGURED",
                    "Payment webhook secret is not configured");
        }
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "MISSING_SIGNATURE",
                    "Missing X-Signature header");
        }

        ParsedSignature parsed = parseHeader(signatureHeader);
        long tolerance = Math.max(1, properties.payments().toleranceSeconds());
        if (Math.abs(nowEpochSec - parsed.timestamp()) > tolerance) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SIGNATURE_EXPIRED",
                    "Webhook signature timestamp is outside the allowed replay window");
        }

        byte[] expected = computeHmac(secret, parsed.timestamp(), rawBody);
        if (!MessageDigest.isEqual(expected, parsed.signatureBytes())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE",
                    "Webhook signature verification failed");
        }
    }

    public static byte[] computeHmac(String secret, long timestamp, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance(HMAC_SHA256);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), HMAC_SHA256));
            mac.update((timestamp + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(rawBody);
            return mac.doFinal();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 computation failed", ex);
        }
    }

    private ParsedSignature parseHeader(String header) {
        Long timestamp = null;
        String v1Hex = null;
        for (String part : header.split(",")) {
            String trimmed = part.trim();
            int eq = trimmed.indexOf('=');
            if (eq <= 0 || eq == trimmed.length() - 1) {
                continue;
            }
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            if ("t".equals(key)) {
                try {
                    timestamp = Long.parseLong(value);
                } catch (NumberFormatException ex) {
                    throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE",
                            "Malformed timestamp in X-Signature header");
                }
            } else if ("v1".equals(key)) {
                v1Hex = value;
            }
        }
        if (timestamp == null || v1Hex == null || v1Hex.length() != 64) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE",
                    "X-Signature must contain t=<unix_seconds>,v1=<64_hex_chars>");
        }
        try {
            return new ParsedSignature(timestamp, HexFormat.of().parseHex(v1Hex));
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_SIGNATURE",
                    "Malformed hex signature in X-Signature header");
        }
    }

    private record ParsedSignature(long timestamp, byte[] signatureBytes) {
    }
}
