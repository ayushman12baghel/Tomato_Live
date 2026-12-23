package com.tomato.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        Eval eval,
        Payments payments,
        Geo geo,
        Rider rider,
        Dispatch dispatch
) {
    public record Jwt(String secret, long expirationHours) {
    }

    public record Eval(boolean enabled) {
    }

    public record Payments(String webhookSecret, long toleranceSeconds) {
    }

    public record Geo(double defaultLat, double defaultLng) {
    }

    public record Rider(long heartbeatTtlSeconds) {
    }

    public record Dispatch(
            boolean enabled,
            int offerTimeoutSeconds,
            long retryDelaySeconds,
            long offerCooldownSeconds,
            long reconcilerIntervalMs
    ) {
    }
}
