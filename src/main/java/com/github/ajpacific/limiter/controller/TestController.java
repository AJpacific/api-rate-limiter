package com.github.ajpacific.limiter.controller;

import com.github.ajpacific.limiter.config.Algorithm;
import com.github.ajpacific.limiter.config.RateLimited;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/transaction")
public class TestController {

    /**
     * Payment endpoint — uses Sliding Window (precise, no boundary bursts).
     * Limit: 3 requests per 60 seconds.
     */
    @RateLimited(limit = 3, window = 60, algorithm = Algorithm.SLIDING_WINDOW)
    @PostMapping("/payments")
    public Map<String, String> processPayment(@RequestBody Map<String, Object> paymentDetails) {
        return Map.of(
                "transactionId", "TXN-99991",
                "status", "PROCESSED",
                "message", "Payment completed successfully");
    }

    /**
     * Transfer endpoint — uses Token Bucket (allows controlled bursts).
     * Capacity: 5 tokens, refills over 60 seconds.
     */
    @RateLimited(limit = 5, window = 60, algorithm = Algorithm.TOKEN_BUCKET)
    @PostMapping("/transfers")
    public Map<String, String> processTransfer(@RequestBody Map<String, Object> transferDetails) {
        return Map.of(
                "transactionId", "TXN-99992",
                "status", "PROCESSED",
                "message", "Transfer completed successfully");
    }
}
