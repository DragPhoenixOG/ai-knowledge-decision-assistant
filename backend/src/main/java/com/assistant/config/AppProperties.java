package com.assistant.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Application settings bound from the {@code app.*} keys in application.yml. */
@ConfigurationProperties(prefix = "app")
public record AppProperties(String baseUrl, Jwt jwt) {

    public record Jwt(String secret, Duration ttl, String issuer) {
    }

    /** Frontend origin without a trailing slash. */
    public String normalizedBaseUrl() {
        return baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }
}
