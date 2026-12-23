package com.tomato.payments;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class PaymentWebhookSignatureVerifierTest {

    private static final String SECRET = "whsec_unit_test_secret";

    private PaymentWebhookSignatureVerifier verifier(String secret, long toleranceSeconds) {
        AppProperties props = new AppProperties(
                new AppProperties.Jwt("test-secret-key-must-be-at-least-32-bytes-long!", 24),
                new AppProperties.Eval(true),
                new AppProperties.Payments(secret, toleranceSeconds),
                new AppProperties.Geo(12.9716, 77.5946),
                new AppProperties.Rider(60),
                new AppProperties.Dispatch(false, 30, 3, 120, 30000),
                new AppProperties.Tracking(false, 15),
                new AppProperties.Llm("http://localhost:11434/v1", "ollama", "qwen2.5:3b", 20, 3)
        );
        return new PaymentWebhookSignatureVerifier(props);
    }

    private String sign(String secret, long timestamp, byte[] rawBody) {
        byte[] mac = PaymentWebhookSignatureVerifier.computeHmac(secret, timestamp, rawBody);
        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(mac);
    }

    @Test
    void acceptsValidSignatureOverUnformattedRawBytes() {
        long now = 1_700_000_000L;
        byte[] raw = "{  \"type\" : \"payment.succeeded\",\n \"id\":\"evt_1\" }\n".getBytes(StandardCharsets.UTF_8);
        assertDoesNotThrow(() -> verifier(SECRET, 300).verify(sign(SECRET, now, raw), raw, now + 10));
    }

    @Test
    void rejectsTamperedBodyAndWrongSecret() {
        long now = 1_700_000_000L;
        byte[] original = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);
        byte[] tampered = "{\"id\":\"evt_1\", \"type\":\"payment.succeeded\"}".getBytes(StandardCharsets.UTF_8);

        ApiException tamperedEx = assertThrows(ApiException.class,
                () -> verifier(SECRET, 300).verify(sign(SECRET, now, original), tampered, now));
        assertEquals(HttpStatus.UNAUTHORIZED, tamperedEx.getStatus());
        assertEquals("INVALID_SIGNATURE", tamperedEx.getCode());

        ApiException wrongSecretEx = assertThrows(ApiException.class,
                () -> verifier(SECRET, 300).verify(sign("wrong_secret", now, original), original, now));
        assertEquals("INVALID_SIGNATURE", wrongSecretEx.getCode());
    }

    @Test
    void rejectsExpiredAndFutureTimestamps() {
        long now = 1_700_000_000L;
        byte[] body = "{\"id\":\"evt_1\"}".getBytes(StandardCharsets.UTF_8);

        ApiException stale = assertThrows(ApiException.class,
                () -> verifier(SECRET, 300).verify(sign(SECRET, now - 301, body), body, now));
        assertEquals("SIGNATURE_EXPIRED", stale.getCode());

        ApiException future = assertThrows(ApiException.class,
                () -> verifier(SECRET, 300).verify(sign(SECRET, now + 301, body), body, now));
        assertEquals("SIGNATURE_EXPIRED", future.getCode());
    }

    @Test
    void rejectsMissingOrMalformedHeaderAndBlankSecret() {
        long now = 1_700_000_000L;
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);

        assertEquals("MISSING_SIGNATURE", assertThrows(ApiException.class,
                () -> verifier(SECRET, 300).verify(null, body, now)).getCode());
        assertEquals("INVALID_SIGNATURE", assertThrows(ApiException.class,
                () -> verifier(SECRET, 300).verify("t=abc,v1=deadbeef", body, now)).getCode());
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ApiException.class,
                () -> verifier("", 300).verify(sign(SECRET, now, body), body, now)).getStatus());
    }
}
