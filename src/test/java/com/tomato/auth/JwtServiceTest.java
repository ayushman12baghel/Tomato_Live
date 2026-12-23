package com.tomato.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.tomato.config.AppProperties;
import io.jsonwebtoken.JwtException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

    private static final String TEST_SECRET = "test-secret-key-must-be-at-least-32-bytes-long!";

    private JwtService service(String secret) {
        AppProperties props = new AppProperties(
                new AppProperties.Jwt(secret, 24),
                new AppProperties.Eval(true),
                new AppProperties.Payments("whsec_test", 300),
                new AppProperties.Geo(12.9716, 77.5946),
                new AppProperties.Rider(60),
                new AppProperties.Dispatch(false, 30, 3, 120, 30000),
                new AppProperties.Tracking(false, 15),
                new AppProperties.Llm("http://localhost:11434/v1", "ollama", "qwen2.5:3b", 20, 3)
        );
        return new JwtService(props);
    }

    @Test
    void roundTripsAllRoles() {
        JwtService jwt = service(TEST_SECRET);
        for (Role role : Role.values()) {
            UUID id = UUID.randomUUID();
            String token = jwt.generateToken(id, role);
            AuthPrincipal parsed = jwt.parseToken(token);
            assertEquals(id, parsed.userId());
            assertEquals(role, parsed.role());
        }
    }

    @Test
    void rejectsTamperedToken() {
        JwtService jwt = service(TEST_SECRET);
        String token = jwt.generateToken(UUID.randomUUID(), Role.RIDER);
        String tampered = token.substring(0, token.length() - 2) + "xx";
        assertThrows(JwtException.class, () -> jwt.parseToken(tampered));
    }

    @Test
    void rejectsShortSecret() {
        assertThrows(IllegalArgumentException.class, () -> service("too-short"));
    }
}
