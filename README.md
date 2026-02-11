# API Rate Limiter 🛡️

[![Java](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)](https://www.oracle.com/java/technologies/downloads/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.5.10-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Redis](https://img.shields.io/badge/Redis-7.x-DC382D?logo=redis&logoColor=white)](https://redis.io/)
[![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

A **production-grade, distributed API rate limiter** built with **Spring Boot** and **Redis**. It implements two industry-standard algorithms — **Sliding Window Log** and **Token Bucket** — selectable per-endpoint via a simple annotation, with full atomicity guaranteed through **Redis Lua scripting**.

---

## Table of Contents

- [Why This Project?](#-why-this-project)
- [System Design](#-system-design)
- [Algorithm Deep Dive](#-algorithm-deep-dive)
- [Tech Stack](#-tech-stack)
- [Project Structure](#-project-structure)
- [Getting Started](#-getting-started)
- [API Reference](#-api-reference)
- [Configuration](#%EF%B8%8F-configuration)
- [Testing](#-testing)

---

## 💡 Why This Project?

In a distributed microservice architecture, every API server runs as a separate process — often across multiple containers or VMs. **In-memory rate limiting fails** here because each node tracks its own counter. A user can simply rotate between nodes to bypass limits entirely.

**The solution:** Centralize rate-limit state in **Redis** — a shared, in-memory data store — so that *all* nodes enforce the same limit for every client, regardless of which node handles the request.

### Key Design Goals

| Goal | How It's Achieved |
|:---|:---|
| **Atomicity** | Lua scripts execute as a single Redis command — no race conditions |
| **Flexibility** | Two algorithms, selectable per-endpoint via `@RateLimited` annotation |
| **Observability** | Standard `X-RateLimit-*` and `Retry-After` headers on every response |
| **Resilience** | Configurable fail-open when Redis is unavailable |
| **Zero Config** | Docker Compose auto-starts Redis; Spring Boot auto-connects |

---

## 🏗️ System Design

### High-Level Architecture

```mermaid
graph TB
    subgraph Clients
        C1["Client A"]
        C2["Client B"]
        C3["Client C"]
    end

    subgraph Load Balancer
        LB["Nginx / ALB"]
    end

    subgraph Spring Boot Cluster
        S1["API Node 1"]
        S2["API Node 2"]
        S3["API Node 3"]
    end

    subgraph Data Layer
        R[("Redis<br/>Single Source of Truth")]
    end

    C1 & C2 & C3 --> LB
    LB --> S1 & S2 & S3
    S1 & S2 & S3 -->|"EVAL Lua Script<br/>(atomic check)"| R

    style R fill:#DC382D,color:#fff,stroke:#DC382D
    style LB fill:#4a90d9,color:#fff,stroke:#4a90d9
    style S1 fill:#6DB33F,color:#fff,stroke:#6DB33F
    style S2 fill:#6DB33F,color:#fff,stroke:#6DB33F
    style S3 fill:#6DB33F,color:#fff,stroke:#6DB33F
```

> All API nodes share the **same Redis instance** for rate-limit state. No matter which node receives the request, the client's quota is enforced globally.

### Request Lifecycle

```mermaid
sequenceDiagram
    actor Client
    participant Interceptor as RateLimitInterceptor
    participant Service as RateLimiterService
    participant Redis as Redis Engine

    Client->>Interceptor: HTTP Request + X-API-KEY header

    alt Missing API Key
        Interceptor-->>Client: 401 Unauthorized
    end

    Interceptor->>Interceptor: Read @RateLimited annotation<br/>(limit, window, algorithm)
    Interceptor->>Service: checkRateLimit(apiKey, limit, window, algorithm)

    alt Sliding Window
        Service->>Redis: EVAL rate_limiter.lua
        Note over Redis: 1. ZREMRANGEBYSCORE (purge expired)<br/>2. ZCARD (count current)<br/>3. ZADD timestamp:uuid (record)<br/>4. PEXPIRE (set TTL)
    else Token Bucket
        Service->>Redis: EVAL token_bucket.lua
        Note over Redis: 1. HMGET (read bucket state)<br/>2. Calculate refill from elapsed time<br/>3. Consume 1 token or reject<br/>4. HSET + PEXPIRE (update state)
    end

    Redis-->>Service: [allowed, remaining, resetTime]
    Service-->>Interceptor: RateLimitResult record

    Interceptor->>Interceptor: Set X-RateLimit-* headers

    alt Allowed
        Interceptor-->>Client: 200 OK + rate-limit headers
    else Denied
        Interceptor-->>Client: 429 Too Many Requests + Retry-After
    end
```

### Component Architecture

```mermaid
graph LR
    subgraph Spring Boot Application
        direction TB
        
        subgraph Web Layer
            WC["WebConfig"]
            INT["RateLimitInterceptor"]
            CTRL["TestController"]
            GEH["GlobalExceptionHandler"]
        end

        subgraph Config Layer
            RL["@RateLimited"]
            ALG["Algorithm Enum"]
            PROPS["RateLimiterProperties"]
        end

        subgraph Service Layer
            SVC["RateLimiterService"]
        end

        subgraph Lua Scripts
            SW["rate_limiter.lua<br/>(Sliding Window)"]
            TB["token_bucket.lua<br/>(Token Bucket)"]
        end
    end

    subgraph External
        REDIS[("Redis")]
    end

    WC -->|registers| INT
    INT -->|reads| RL
    INT -->|reads| PROPS
    INT -->|calls| SVC
    RL -->|selects| ALG
    SVC -->|executes| SW
    SVC -->|executes| TB
    SW -->|atomic ops| REDIS
    TB -->|atomic ops| REDIS

    style REDIS fill:#DC382D,color:#fff
    style SVC fill:#6DB33F,color:#fff
    style INT fill:#4a90d9,color:#fff
```

### Redis Data Model

```mermaid
erDiagram
    SLIDING_WINDOW {
        string key "rate_limit:sw:{clientId}"
        string type "Sorted Set (ZSET)"
        float score "request timestamp (ms)"
        string member "timestamp:UUID"
    }

    TOKEN_BUCKET {
        string key "rate_limit:tb:{clientId}"
        string type "Hash"
        float tokens "current token count"
        float last_refill "last refill timestamp (ms)"
    }
```

| Algorithm | Redis Type | Key Pattern | Fields |
|:---|:---|:---|:---|
| **Sliding Window** | Sorted Set | `rate_limit:sw:{apiKey}` | Score = timestamp, Member = `timestamp:UUID` |
| **Token Bucket** | Hash | `rate_limit:tb:{apiKey}` | `tokens` (float), `last_refill` (ms) |

---

## 🔬 Algorithm Deep Dive

### 1. Sliding Window Log

Tracks **every individual request timestamp** in a Redis Sorted Set. On each new request, expired entries (outside the window) are purged, and the remaining count is checked against the limit.

```
Window: 60 seconds, Limit: 5 requests

Timeline: ──────────────────────────────────────────────────►
                   |◄──── 60s sliding window ────►|
                   
Requests:    ①  ②    ③      ④    ⑤     ⑥ ← BLOCKED (429)
             ↑ expired       ↑ current window ↑
             (removed)
```

**Why it's superior to Fixed Window:**
A fixed window resets at hard boundaries (e.g., on the minute). This allows a "boundary burst" — a user could send 5 requests at 11:59:59 and 5 more at 12:00:01, effectively sending 10 requests in 2 seconds. The sliding window prevents this entirely because it always looks back exactly `windowSize` seconds from _now_.

**Lua Script Logic (`rate_limiter.lua`):**
```
1. ZREMRANGEBYSCORE → remove entries older than (now - window)
2. ZCARD → count entries remaining in the window
3. If count < limit:
     ZADD timestamp:UUID → record the request (UUID prevents collision)
     PEXPIRE → auto-cleanup TTL
     Return [1, remaining, resetTime]
4. Else:
     Return [0, 0, resetTime based on oldest entry]
```

### 2. Token Bucket

A bucket starts **full** with `capacity` tokens. Each request consumes one token. Tokens refill at a steady rate (`capacity / window` tokens per second). This allows **controlled bursts** up to the bucket capacity.

```
Capacity: 5 tokens, Refill: 1 token every 12 seconds

Time 0s:   [●][●][●][●][●]  ← bucket full (5 tokens)
Request 1: [●][●][●][●][ ]  ← 4 remaining ✅
Request 2: [●][●][●][ ][ ]  ← 3 remaining ✅
Request 3: [●][●][ ][ ][ ]  ← 2 remaining ✅
  ...12s passes → 1 token refills...
           [●][●][●][ ][ ]  ← 3 tokens now
Request 4: [●][●][ ][ ][ ]  ← 2 remaining ✅
```

**Lua Script Logic (`token_bucket.lua`):**
```
1. HMGET → read current tokens + last_refill timestamp
2. Calculate elapsed time → add proportional tokens (capped at capacity)
3. If tokens >= 1:
     Consume 1 token → HSET updated state → PEXPIRE
     Return [1, remaining, nextTokenTime]
4. Else:
     Calculate wait time for next token
     Return [0, 0, resetTime]
```

### Algorithm Comparison

| Feature | Sliding Window Log | Token Bucket |
|:---|:---|:---|
| **Burst Handling** | ❌ Strict — no burst allowed | ✅ Burst up to bucket capacity |
| **Precision** | ✅ Exact per-request tracking | ⚠️ Approximate (fractional tokens) |
| **Memory Usage** | ⚠️ O(N) — stores every request | ✅ O(1) — only 2 fields per key |
| **Time Complexity** | O(log N + M) per check | O(1) per check |
| **Best For** | Financial APIs, auth endpoints | Search, general CRUD, file uploads |
| **Boundary Burst** | ✅ Impossible | ✅ Controlled by capacity |

> **N** = requests in the current window; **M** = expired entries removed per check.

### Per-Endpoint Selection

Use the `@RateLimited` annotation to configure each endpoint independently:

```java
// Strict limit — no bursts allowed (ideal for payments)
@RateLimited(limit = 3, window = 60, algorithm = Algorithm.SLIDING_WINDOW)
@PostMapping("/payments")
public Map<String, String> processPayment(@RequestBody Map<String, Object> details) { ... }

// Burst-friendly — allows short traffic spikes (ideal for general APIs)
@RateLimited(limit = 5, window = 60, algorithm = Algorithm.TOKEN_BUCKET)
@PostMapping("/transfers")
public Map<String, String> processTransfer(@RequestBody Map<String, Object> details) { ... }
```

---

## 🧰 Tech Stack

| Technology | Version | Purpose |
|:---|:---|:---|
| **Java** | 21 | Modern language features (records, switch expressions, var) |
| **Spring Boot** | 3.5.10 | Web framework, dependency injection, auto-configuration |
| **Spring Data Redis** | via Boot | `StringRedisTemplate` for Redis operations |
| **Redis** | 7.x | Centralized rate-limit state store |
| **Lua** | (embedded in Redis) | Atomic check-and-update scripts |
| **Docker Compose** | latest | One-command Redis infrastructure |
| **Spring Boot Actuator** | via Boot | Health checks (`/actuator/health`) and metrics |
| **Lombok** | 1.18.x | Reduces boilerplate (`@RequiredArgsConstructor`, `@Slf4j`) |
| **JUnit 5 + Mockito** | via Boot | Unit and integration testing |

---

## 📁 Project Structure

```
api-rate-limiter/
├── compose.yaml                          # Docker Compose — Redis service
├── pom.xml                               # Maven build (com.github.ajpacific)
│
├── src/main/java/com/github/ajpacific/limiter/
│   ├── ApiRateLimiterApplication.java    # Spring Boot entry point
│   │
│   ├── config/
│   │   ├── Algorithm.java                # Enum: SLIDING_WINDOW, TOKEN_BUCKET
│   │   ├── RateLimited.java              # Annotation: limit, window, algorithm
│   │   ├── RateLimiterProperties.java    # Externalized config (@ConfigurationProperties)
│   │   └── WebConfig.java               # Registers interceptor on configured paths
│   │
│   ├── controller/
│   │   └── TestController.java           # Sample endpoints (payments + transfers)
│   │
│   ├── exception/
│   │   └── GlobalExceptionHandler.java   # Catches Redis failures + generic errors
│   │
│   ├── interceptor/
│   │   └── RateLimitInterceptor.java     # Core enforcement — reads annotation, calls service
│   │
│   └── service/
│       └── RateLimiterService.java       # Executes Lua scripts, returns RateLimitResult record
│
├── src/main/resources/
│   ├── application.properties            # All app configuration
│   └── scripts/
│       ├── rate_limiter.lua              # Sliding Window — Redis Sorted Set
│       └── token_bucket.lua              # Token Bucket — Redis Hash
│
└── src/test/java/com/github/ajpacific/limiter/
    ├── ApiRateLimiterApplicationTests.java   # Context loads test
    ├── interceptor/
    │   └── RateLimitInterceptorTest.java     # 6 integration tests (MockMvc)
    └── service/
        └── RateLimiterServiceTest.java       # 9 unit tests (Mockito)
```

---

## 🚀 Getting Started

### Prerequisites

| Tool | Minimum Version |
|:---|:---|
| **Java JDK** | 21 |
| **Docker Desktop** | Any recent version |
| **Maven** | Bundled via `mvnw` wrapper |

### Quick Start

```bash
# 1. Clone the repository
git clone https://github.com/AJpacific/api-rate-limiter.git
cd api-rate-limiter

# 2. Start Redis (Docker Compose auto-starts with Spring Boot)
docker-compose up -d

# 3. Run the application
./mvnw spring-boot:run
```

The app starts on `http://localhost:8080`. Redis is automatically connected via Docker Compose service connection.

---

## 📡 API Reference

### Endpoints

| Method | Path | Algorithm | Limit | Window |
|:---|:---|:---|:---|:---|
| `POST` | `/api/transaction/payments` | Sliding Window | 3 req | 60 sec |
| `POST` | `/api/transaction/transfers` | Token Bucket | 5 tokens | 60 sec |
| `GET` | `/actuator/health` | — | — | — |

### Request Examples

**Payment (Sliding Window):**
```bash
curl -X POST http://localhost:8080/api/transaction/payments \
  -H "X-API-KEY: my-api-key" \
  -H "Content-Type: application/json" \
  -d '{"amount": 100, "currency": "USD"}'
```

**Transfer (Token Bucket):**
```bash
curl -X POST http://localhost:8080/api/transaction/transfers \
  -H "X-API-KEY: my-api-key" \
  -H "Content-Type: application/json" \
  -d '{"amount": 500, "to": "recipient-id"}'
```

### Response Headers

Every response includes these headers for client-side quota tracking:

```
HTTP/1.1 200 OK
X-RateLimit-Limit: 5
X-RateLimit-Remaining: 3
X-RateLimit-Reset: 1707667260
X-RateLimit-Algorithm: TOKEN_BUCKET
```

When the limit is exceeded:

```
HTTP/1.1 429 Too Many Requests
X-RateLimit-Limit: 5
X-RateLimit-Remaining: 0
X-RateLimit-Reset: 1707667260
X-RateLimit-Algorithm: TOKEN_BUCKET
Retry-After: 12

{"status": 429, "error": "Rate limit exceeded. Try again later."}
```

| Header | Description |
|:---|:---|
| `X-RateLimit-Limit` | Maximum requests allowed in the window / bucket capacity |
| `X-RateLimit-Remaining` | Requests remaining before throttling |
| `X-RateLimit-Reset` | Unix epoch (seconds) when the window resets or next token available |
| `X-RateLimit-Algorithm` | `SLIDING_WINDOW` or `TOKEN_BUCKET` |
| `Retry-After` | Seconds to wait before retrying (only on `429` responses) |

### Error Responses

| Status | Condition | Body |
|:---|:---|:---|
| `401` | Missing or blank `X-API-KEY` header | `{"status": 401, "error": "Missing API Key"}` |
| `429` | Rate limit exceeded | `{"status": 429, "error": "Rate limit exceeded. Try again later."}` |
| `503` | Redis unavailable (fail-open disabled) | `{"status": 503, "error": "Service Temporarily Unavailable"}` |

---

## ⚙️ Configuration

All settings are externalized in `application.properties` and can be overridden via environment variables:

```properties
# ---- Rate Limiter ----
rate-limiter.default-limit=10          # Default max requests (when no @RateLimited)
rate-limiter.default-window=60         # Default window in seconds
rate-limiter.path-patterns=/api/**     # URL patterns to intercept
rate-limiter.fail-open=true            # Allow requests if Redis is down

# ---- Actuator ----
management.endpoints.web.exposure.include=health,info,metrics
management.endpoint.health.show-details=when-authorized

# ---- Redis ----
spring.data.redis.host=localhost
spring.data.redis.port=6379
```

| Property | Default | Description |
|:---|:---|:---|
| `rate-limiter.default-limit` | `10` | Fallback limit when `@RateLimited` is absent |
| `rate-limiter.default-window` | `60` | Fallback window (seconds) |
| `rate-limiter.path-patterns` | `/api/**` | Comma-separated URL patterns for the interceptor |
| `rate-limiter.fail-open` | `true` | If `true`, requests are allowed when Redis is unreachable |

---

## 🧪 Testing

### Run All Tests

```bash
./mvnw test
```

### Test Suite Summary

| Test Class | Type | Tests | Coverage |
|:---|:---|:---|:---|
| `RateLimiterServiceTest` | Unit (Mockito) | 9 | Both algorithms, fail-open, key prefixes, default overload |
| `RateLimitInterceptorTest` | Integration (MockMvc) | 6 | Auth validation, headers, 200/401/429 responses, algorithm routing |
| `ApiRateLimiterApplicationTests` | Smoke | 1 | Spring context loads |
| **Total** | | **16** | |

### Manual Testing

```bash
# Send 4 rapid requests to a 3-request-limit endpoint:
for i in 1 2 3 4; do
  echo "--- Request $i ---"
  curl -s -o /dev/null -w "HTTP %{http_code}" \
    -X POST http://localhost:8080/api/transaction/payments \
    -H "X-API-KEY: test-key" \
    -H "Content-Type: application/json" \
    -d '{"amount": 100}'
  echo ""
done

# Expected output:
# --- Request 1 --- HTTP 200
# --- Request 2 --- HTTP 200
# --- Request 3 --- HTTP 200
# --- Request 4 --- HTTP 429  ← rate limited!
```

---

## 🔒 Why Lua Scripts?

In a high-concurrency environment, the "check then update" pattern creates a **race condition**:

```
Thread A: reads count = 4 (limit = 5) → allows request
Thread B: reads count = 4 (limit = 5) → allows request   ← BOTH pass!
Thread A: writes count = 5
Thread B: writes count = 5   ← should have been 6 → LIMIT BREACHED
```

By using **Redis Lua scripts**, the entire check-and-update executes as a **single atomic command**. Redis is single-threaded, so no other command can interleave during script execution:

```
Thread A: EVAL script → reads 4, writes 5, returns ALLOWED   (atomic)
Thread B: EVAL script → reads 5, returns DENIED               (atomic)
```

This guarantees **100% correctness** even under extreme concurrency across multiple application nodes.
