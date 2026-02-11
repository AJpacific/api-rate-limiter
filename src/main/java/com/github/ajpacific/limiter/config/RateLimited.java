package com.github.ajpacific.limiter.config;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface RateLimited {

    /**
     * Maximum number of requests (sliding window) or bucket capacity (token
     * bucket).
     */
    int limit() default 5;

    /**
     * Window duration in seconds (sliding window) or refill period basis (token
     * bucket).
     */
    int window() default 60;

    /** The rate limiting algorithm to use. */
    Algorithm algorithm() default Algorithm.SLIDING_WINDOW;
}
