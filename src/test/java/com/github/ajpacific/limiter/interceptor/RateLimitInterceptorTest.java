package com.github.ajpacific.limiter.interceptor;

import com.github.ajpacific.limiter.config.Algorithm;
import com.github.ajpacific.limiter.config.RateLimiterProperties;
import com.github.ajpacific.limiter.service.RateLimiterService;
import com.github.ajpacific.limiter.service.RateLimiterService.RateLimitResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest
@Import(RateLimiterProperties.class)
class RateLimitInterceptorTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RateLimiterService rateLimiterService;

    @Test
    @DisplayName("Should return 401 when X-API-KEY header is missing")
    void shouldReturn401WhenApiKeyMissing() throws Exception {
        mockMvc.perform(post("/api/transaction/payments")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": 100}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("Missing API Key"));
    }

    @Test
    @DisplayName("Should return 401 when X-API-KEY header is blank")
    void shouldReturn401WhenApiKeyBlank() throws Exception {
        mockMvc.perform(post("/api/transaction/payments")
                .header("X-API-KEY", "   ")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": 100}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Should return 200 with sliding window headers for payments endpoint")
    void shouldReturn200WithSlidingWindowHeaders() throws Exception {
        when(rateLimiterService.checkRateLimit(anyString(), anyInt(), anyInt(), eq(Algorithm.SLIDING_WINDOW)))
                .thenReturn(new RateLimitResult(true, 3, 2, System.currentTimeMillis() / 1000 + 60));

        mockMvc.perform(post("/api/transaction/payments")
                .header("X-API-KEY", "valid-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": 100}"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Limit", "3"))
                .andExpect(header().string("X-RateLimit-Remaining", "2"))
                .andExpect(header().string("X-RateLimit-Algorithm", "SLIDING_WINDOW"))
                .andExpect(header().exists("X-RateLimit-Reset"));
    }

    @Test
    @DisplayName("Should return 200 with token bucket headers for transfers endpoint")
    void shouldReturn200WithTokenBucketHeaders() throws Exception {
        when(rateLimiterService.checkRateLimit(anyString(), anyInt(), anyInt(), eq(Algorithm.TOKEN_BUCKET)))
                .thenReturn(new RateLimitResult(true, 5, 4, System.currentTimeMillis() / 1000 + 60));

        mockMvc.perform(post("/api/transaction/transfers")
                .header("X-API-KEY", "valid-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": 500}"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Limit", "5"))
                .andExpect(header().string("X-RateLimit-Remaining", "4"))
                .andExpect(header().string("X-RateLimit-Algorithm", "TOKEN_BUCKET"));
    }

    @Test
    @DisplayName("Should return 429 with Retry-After when rate limit exceeded")
    void shouldReturn429WhenRateLimitExceeded() throws Exception {
        long resetTime = System.currentTimeMillis() / 1000 + 30;
        when(rateLimiterService.checkRateLimit(anyString(), anyInt(), anyInt(), any(Algorithm.class)))
                .thenReturn(new RateLimitResult(false, 3, 0, resetTime));

        mockMvc.perform(post("/api/transaction/payments")
                .header("X-API-KEY", "valid-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": 100}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("X-RateLimit-Remaining", "0"))
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.error").value("Rate limit exceeded. Try again later."));
    }

    @Test
    @DisplayName("Should include algorithm header on all responses")
    void shouldIncludeAlgorithmHeader() throws Exception {
        when(rateLimiterService.checkRateLimit(anyString(), anyInt(), anyInt(), eq(Algorithm.SLIDING_WINDOW)))
                .thenReturn(new RateLimitResult(true, 10, 7, 1700000000L));

        mockMvc.perform(post("/api/transaction/payments")
                .header("X-API-KEY", "valid-key")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\": 100}"))
                .andExpect(header().string("X-RateLimit-Algorithm", "SLIDING_WINDOW"));
    }
}
