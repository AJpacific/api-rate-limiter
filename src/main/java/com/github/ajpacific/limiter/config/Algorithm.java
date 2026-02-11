package com.github.ajpacific.limiter.config;

/**
 * Rate limiting algorithms available for use with the {@link RateLimited}
 * annotation.
 */
public enum Algorithm {

    /**
     * Sliding Window Log: Tracks individual request timestamps in a Redis Sorted
     * Set.
     * Provides precise rate limiting with no boundary-burst issues.
     * Higher memory usage as each request is stored individually.
     */
    SLIDING_WINDOW,

    /**
     * Token Bucket: A bucket fills with tokens at a fixed rate.
     * Each request consumes one token. Allows controlled bursts up to the bucket
     * capacity.
     * Lower memory usage (only stores token count and last refill time).
     */
    TOKEN_BUCKET
}
