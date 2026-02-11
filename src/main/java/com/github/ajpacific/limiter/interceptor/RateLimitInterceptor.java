package com.github.ajpacific.limiter.interceptor;

import com.github.ajpacific.limiter.config.Algorithm;
import com.github.ajpacific.limiter.config.RateLimited;
import com.github.ajpacific.limiter.config.RateLimiterProperties;
import com.github.ajpacific.limiter.service.RateLimiterService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.NonNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.io.IOException;

@Component
@RequiredArgsConstructor
public class RateLimitInterceptor implements HandlerInterceptor {

    private final RateLimiterService rateLimiterService;
    private final RateLimiterProperties properties;

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod handlerMethod)) {
            return true;
        }

        var apiKey = request.getHeader("X-API-KEY");

        if (apiKey == null || apiKey.isBlank()) {
            return sendErrorResponse(response, HttpStatus.UNAUTHORIZED, "Missing API Key");
        }

        // Resolve limit, window, and algorithm: annotation overrides > defaults from
        // config
        var rateLimited = handlerMethod.getMethodAnnotation(RateLimited.class);
        var limit = (rateLimited != null) ? rateLimited.limit() : properties.getDefaultLimit();
        var window = (rateLimited != null) ? rateLimited.window() : properties.getDefaultWindow();
        var algorithm = (rateLimited != null) ? rateLimited.algorithm() : Algorithm.SLIDING_WINDOW;

        var result = rateLimiterService.checkRateLimit(apiKey, limit, window, algorithm);

        // Always set rate-limit headers so clients can track their quota
        response.setIntHeader("X-RateLimit-Limit", result.limit());
        response.setIntHeader("X-RateLimit-Remaining", result.remaining());
        response.setHeader("X-RateLimit-Reset", String.valueOf(result.resetEpochSeconds()));
        response.setHeader("X-RateLimit-Algorithm", algorithm.name());

        if (!result.allowed()) {
            long retryAfter = Math.max(1, result.resetEpochSeconds() - (System.currentTimeMillis() / 1000));
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            return sendErrorResponse(response, HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded. Try again later.");
        }

        return true;
    }

    private boolean sendErrorResponse(HttpServletResponse response, HttpStatus status, String message)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);

        var jsonBody = String.format("{\"status\": %d, \"error\": \"%s\"}", status.value(), message);
        response.getWriter().write(jsonBody);
        return false;
    }
}
