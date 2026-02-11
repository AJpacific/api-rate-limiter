package com.github.ajpacific.limiter.service;

import com.github.ajpacific.limiter.config.Algorithm;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doReturn;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RateLimiterServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    private RateLimiterService rateLimiterService;

    @BeforeEach
    void setUp() {
        rateLimiterService = new RateLimiterService(redisTemplate);
    }

    @Nested
    @DisplayName("Sliding Window Algorithm")
    class SlidingWindowTests {

        @Test
        @DisplayName("Should allow request when under the limit")
        void shouldAllowRequestWhenUnderLimit() {
            long now = System.currentTimeMillis();
            long resetTime = now + 60_000;

            doReturn(List.of(1L, 4L, resetTime))
                    .when(redisTemplate).execute(any(RedisScript.class), anyList(), any(), any(), any(), any());

            var result = rateLimiterService.checkRateLimit("test-key", 5, 60, Algorithm.SLIDING_WINDOW);

            assertThat(result.allowed()).isTrue();
            assertThat(result.remaining()).isEqualTo(4);
            assertThat(result.limit()).isEqualTo(5);
        }

        @Test
        @DisplayName("Should deny request when limit is exceeded")
        void shouldDenyRequestWhenLimitExceeded() {
            long resetTime = System.currentTimeMillis() + 30_000;

            doReturn(List.of(0L, 0L, resetTime))
                    .when(redisTemplate).execute(any(RedisScript.class), anyList(), any(), any(), any(), any());

            var result = rateLimiterService.checkRateLimit("test-key", 5, 60, Algorithm.SLIDING_WINDOW);

            assertThat(result.allowed()).isFalse();
            assertThat(result.remaining()).isEqualTo(0);
        }

        @Test
        @DisplayName("Should fail open when Redis returns null")
        void shouldFailOpenWhenRedisReturnsNull() {
            doReturn(null)
                    .when(redisTemplate).execute(any(RedisScript.class), anyList(), any(), any(), any(), any());

            var result = rateLimiterService.checkRateLimit("test-key", 10, 60, Algorithm.SLIDING_WINDOW);

            assertThat(result.allowed()).isTrue();
            assertThat(result.remaining()).isEqualTo(9);
        }

        @Test
        @DisplayName("Should use correct Redis key prefix for sliding window")
        @SuppressWarnings("unchecked")
        void shouldUseCorrectRedisKeyPrefix() {
            ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);

            doReturn(List.of(1L, 4L, System.currentTimeMillis() + 60_000))
                    .when(redisTemplate)
                    .execute(any(RedisScript.class), keysCaptor.capture(), any(), any(), any(), any());

            rateLimiterService.checkRateLimit("my-api-key", 5, 60, Algorithm.SLIDING_WINDOW);

            assertThat(keysCaptor.getValue()).containsExactly("rate_limit:sw:my-api-key");
        }
    }

    @Nested
    @DisplayName("Token Bucket Algorithm")
    class TokenBucketTests {

        @Test
        @DisplayName("Should allow request when tokens available")
        void shouldAllowRequestWhenTokensAvailable() {
            long resetTime = System.currentTimeMillis() + 10_000;

            doReturn(List.of(1L, 4L, resetTime))
                    .when(redisTemplate).execute(any(RedisScript.class), anyList(), any(), any(), any());

            var result = rateLimiterService.checkRateLimit("test-key", 5, 60, Algorithm.TOKEN_BUCKET);

            assertThat(result.allowed()).isTrue();
            assertThat(result.remaining()).isEqualTo(4);
            assertThat(result.limit()).isEqualTo(5);
        }

        @Test
        @DisplayName("Should deny request when no tokens left")
        void shouldDenyRequestWhenNoTokensLeft() {
            long resetTime = System.currentTimeMillis() + 12_000;

            doReturn(List.of(0L, 0L, resetTime))
                    .when(redisTemplate).execute(any(RedisScript.class), anyList(), any(), any(), any());

            var result = rateLimiterService.checkRateLimit("test-key", 5, 60, Algorithm.TOKEN_BUCKET);

            assertThat(result.allowed()).isFalse();
            assertThat(result.remaining()).isEqualTo(0);
        }

        @Test
        @DisplayName("Should fail open when Redis returns null")
        void shouldFailOpenWhenRedisReturnsNull() {
            doReturn(null)
                    .when(redisTemplate).execute(any(RedisScript.class), anyList(), any(), any(), any());

            var result = rateLimiterService.checkRateLimit("test-key", 10, 60, Algorithm.TOKEN_BUCKET);

            assertThat(result.allowed()).isTrue();
        }

        @Test
        @DisplayName("Should use correct Redis key prefix for token bucket")
        @SuppressWarnings("unchecked")
        void shouldUseCorrectRedisKeyPrefix() {
            ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);

            doReturn(List.of(1L, 4L, System.currentTimeMillis() + 60_000))
                    .when(redisTemplate).execute(any(RedisScript.class), keysCaptor.capture(), any(), any(), any());

            rateLimiterService.checkRateLimit("my-api-key", 5, 60, Algorithm.TOKEN_BUCKET);

            assertThat(keysCaptor.getValue()).containsExactly("rate_limit:tb:my-api-key");
        }
    }

    @Test
    @DisplayName("Default overload should use SLIDING_WINDOW")
    void defaultOverloadShouldUseSlidingWindow() {
        ArgumentCaptor<List<String>> keysCaptor = ArgumentCaptor.forClass(List.class);

        doReturn(List.of(1L, 4L, System.currentTimeMillis() + 60_000))
                .when(redisTemplate).execute(any(RedisScript.class), keysCaptor.capture(), any(), any(), any(), any());

        rateLimiterService.checkRateLimit("test-key", 5, 60);

        assertThat(keysCaptor.getValue()).containsExactly("rate_limit:sw:test-key");
    }
}
