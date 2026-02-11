package com.github.ajpacific.limiter.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Externalized configuration for the rate limiter.
 * All values can be overridden in application.properties or via environment
 * variables.
 */
@Getter
@Setter
@Configuration
@ConfigurationProperties(prefix = "rate-limiter")
public class RateLimiterProperties {

    /**
     * Default max requests per window when @RateLimited annotation is not present.
     */
    private int defaultLimit = 10;

    /**
     * Default window duration in seconds when @RateLimited annotation is not
     * present.
     */
    private int defaultWindow = 60;

    /** Path patterns the rate-limit interceptor applies to (comma-separated). */
    private String[] pathPatterns = { "/api/**" };

    /** Whether to fail open (allow requests) when Redis is unavailable. */
    private boolean failOpen = true;
}
