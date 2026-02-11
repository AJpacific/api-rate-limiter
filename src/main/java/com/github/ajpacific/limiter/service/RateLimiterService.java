package com.github.ajpacific.limiter.service;

import com.github.ajpacific.limiter.config.Algorithm;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Service
public class RateLimiterService {

    private final StringRedisTemplate redisTemplate;
    private final DefaultRedisScript<List> slidingWindowScript;
    private final DefaultRedisScript<List> tokenBucketScript;

    public RateLimiterService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;

        this.slidingWindowScript = new DefaultRedisScript<>();
        this.slidingWindowScript.setLocation(new ClassPathResource("/scripts/rate_limiter.lua"));
        this.slidingWindowScript.setResultType(List.class);

        this.tokenBucketScript = new DefaultRedisScript<>();
        this.tokenBucketScript.setLocation(new ClassPathResource("/scripts/token_bucket.lua"));
        this.tokenBucketScript.setResultType(List.class);
    }

    /**
     * Checks whether a request is allowed using the specified algorithm.
     *
     * @param clientId        unique identifier for the client (e.g., API key)
     * @param limit           max requests (sliding window) or bucket capacity
     *                        (token bucket)
     * @param windowInSeconds window duration in seconds
     * @param algorithm       the rate limiting algorithm to use
     * @return a {@link RateLimitResult} containing the decision and metadata
     */
    public RateLimitResult checkRateLimit(String clientId, int limit, int windowInSeconds, Algorithm algorithm) {
        return switch (algorithm) {
            case SLIDING_WINDOW -> checkSlidingWindow(clientId, limit, windowInSeconds);
            case TOKEN_BUCKET -> checkTokenBucket(clientId, limit, windowInSeconds);
        };
    }

    /**
     * Overload for backward compatibility — defaults to SLIDING_WINDOW.
     */
    public RateLimitResult checkRateLimit(String clientId, int limit, int windowInSeconds) {
        return checkRateLimit(clientId, limit, windowInSeconds, Algorithm.SLIDING_WINDOW);
    }

    private RateLimitResult checkSlidingWindow(String clientId, int limit, int windowInSeconds) {
        var key = "rate_limit:sw:" + clientId;
        var now = System.currentTimeMillis();
        var windowMs = windowInSeconds * 1000L;
        var requestId = UUID.randomUUID().toString();

        @SuppressWarnings("unchecked")
        List<Long> result = redisTemplate.execute(
                slidingWindowScript,
                Collections.singletonList(key),
                String.valueOf(limit),
                String.valueOf(windowMs),
                String.valueOf(now),
                requestId);

        return parseResult(result, limit, windowInSeconds);
    }

    private RateLimitResult checkTokenBucket(String clientId, int limit, int windowInSeconds) {
        var key = "rate_limit:tb:" + clientId;
        var now = System.currentTimeMillis();
        // Refill rate: tokens per second = capacity / window
        var refillRate = (double) limit / windowInSeconds;

        @SuppressWarnings("unchecked")
        List<Long> result = redisTemplate.execute(
                tokenBucketScript,
                Collections.singletonList(key),
                String.valueOf(limit),
                String.valueOf(refillRate),
                String.valueOf(now));

        return parseResult(result, limit, windowInSeconds);
    }

    private RateLimitResult parseResult(List<Long> result, int limit, int windowInSeconds) {
        if (result == null || result.size() < 3) {
            // Fail-open: if we can't determine the result, allow the request
            return new RateLimitResult(true, limit, limit - 1,
                    (System.currentTimeMillis() / 1000) + windowInSeconds);
        }

        boolean allowed = result.get(0) == 1L;
        int remaining = result.get(1).intValue();
        long resetEpochSeconds = result.get(2) / 1000;

        return new RateLimitResult(allowed, limit, remaining, resetEpochSeconds);
    }

    /**
     * Result of a rate limit check, containing decision and metadata for response
     * headers.
     */
    public record RateLimitResult(
            boolean allowed,
            int limit,
            int remaining,
            long resetEpochSeconds) {
    }
}
