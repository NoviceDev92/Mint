# Phase 3: Redis Distributed Infrastructure — Developer Guide

This guide explains how Phase 3 integrates Redis into Mint to provide distributed rate limiting, two-tier idempotency, read-through balance caching, and instant JWT logout revocation.

---

## 1. How Phase 3 Works (The 4 Core Architectural Contributions)

### 1.1 Distributed Rate Limiting (Atomic Redis Lua Script)
* **Problem:** Credential stuffing on login endpoints and transaction velocity abuse on money movement routes.
* **Solution:** We use an atomic Redis Lua script (`scripts/rate_limiter.lua`) that executes `INCR` and sets an initial `EXPIRE` window in a single round-trip.
* **Why Lua?** In high-concurrency environments, a separate `INCR` followed by `EXPIRE` over the network can leak orphaned keys without TTL if an application instance restarts or network partitions mid-call.
* **Protected Routes:**
  - `POST /api/v1/auth/login`: Throttled to 5 requests per minute per IP.
  - `POST /api/v1/transfers`: Throttled to 10 requests per minute per authenticated user.
* **HTTP Standards:** Rejections trigger `RateLimitExceededException` mapped to `HTTP 429 Too Many Requests` with RFC headers:
  - `X-RateLimit-Limit`, `X-RateLimit-Remaining`, `X-RateLimit-Reset`, `Retry-After`.

---

### 1.2 Two-Tier Distributed Idempotency (SETNX Lock + RAM Result Cache)
* **Problem:**
  - **In-flight race condition:** If two identical transfer requests with the same `Idempotency-Key` hit the server concurrently (within milliseconds), both could pass the initial database check before either commits.
  - **Database read load:** Retried requests still require hitting PostgreSQL disk storage.
* **Two-Tier Solution:**
  1. **In-Flight Lock (`idempotency:lock:{key}`):** Acquired using Redis `SETNX` with a 30-second TTL. If lock acquisition fails, another request with this key is currently in progress $\to$ immediate `HTTP 409 Conflict` (`CONCURRENT_REQUEST_IN_PROGRESS`).
  2. **RAM Response Cache (`idempotency:result:{key}`):** Upon successful commit in PostgreSQL, the `TransferResponse` JSON is stored in Redis with a 24-hour TTL. Retries within 24 hours are served directly from Redis RAM in **<1ms**, bypassing PostgreSQL entirely.

---

### 1.3 Read-Through Account Balance Cache (Cache-Aside + Invalidation)
* **Problem:** Balance lookups (`GET /api/v1/accounts/{id}`) dominate traffic (90%+ read vs 10% write).
* **Solution:**
  - **Read:** `AccountService` checks `account:cache:{id}` in Redis. On cache miss, loads from PostgreSQL and stores in Redis with a 5-minute TTL.
  - **Eviction on Mutation:** When `TransferService` executes a transfer, it evicts both `sourceAccountId` and `destinationAccountId` cache keys in Redis (`accountCacheService.evictAll()`), guaranteeing zero stale balance reads.

---

### 1.4 Instant JWT Revocation / Logout Blacklist
* **Problem:** Stateless JWTs are valid until their expiration timestamp (15 minutes). Traditional logout cannot revoke a JWT without making the database stateful.
* **Solution:**
  - `POST /api/v1/auth/logout` extracts the token's remaining lifespan ($\text{exp} - \text{now}$) and stores `jwt:blacklist:{token}` in Redis with that exact TTL.
  - `JwtAuthenticationFilter` checks `tokenBlacklistService.isBlacklisted(token)`. Blacklisted tokens receive an immediate `401 Unauthorized`.
  - Redis automatically evicts the token once its natural expiry timestamp passes, keeping RAM usage minimal.

---

## 2. Redis Key Naming & TTL Reference

| Key Pattern | Type | TTL | Purpose |
| :--- | :--- | :--- | :--- |
| `ratelimit:{endpoint}:{id}` | `INTEGER` | 60 sec | Request counter managed via atomic Lua script |
| `idempotency:lock:{key}` | `STRING` | 30 sec | Distributed mutex for in-flight requests |
| `idempotency:result:{key}` | `STRING (JSON)` | 24 hours | Cached `TransferResponse` payload |
| `account:cache:{accountId}` | `STRING (JSON)` | 5 minutes | Read-through cached `AccountResponse` |
| `jwt:blacklist:{token}` | `STRING` | $\le 15$ min | Revoked access tokens until expiration |

---

## 3. How to Test Endpoints

### 1. Test Instant Logout (JWT Blacklist)
```bash
# Call logout with current access token
curl -X POST http://localhost:8080/api/v1/auth/logout \
  -H "Authorization: Bearer <ACCESS_TOKEN>"
# Returns: 204 No Content

# Attempt to reuse the same access token:
curl -X GET http://localhost:8080/api/v1/auth/me \
  -H "Authorization: Bearer <ACCESS_TOKEN>"
# Returns: 401 Unauthorized ("Token has been revoked")
```

### 2. Test Rate Limiting
Spam `POST /api/v1/auth/login` 6 times within 1 minute:
```bash
# 6th attempt returns:
# HTTP 429 Too Many Requests
# Retry-After: 55
# X-RateLimit-Limit: 5
# X-RateLimit-Remaining: 0
{
  "status": 429,
  "error": "Too Many Requests",
  "code": "RATE_LIMIT_EXCEEDED",
  "message": "Rate limit exceeded. Please retry in 55 seconds."
}
```

### 3. Test Idempotency Fast Cache
```bash
# First execution creates transfer in DB and caches in Redis:
curl -X POST http://localhost:8080/api/v1/transfers \
  -H "Authorization: Bearer <TOKEN>" \
  -H "Idempotency-Key: <UUID>" \
  -H "Content-Type: application/json" \
  -d '{"sourceAccountId":"...","destinationAccountId":"...","amount":100.00,"currency":"INR"}'

# Second execution returns within <1ms directly from Redis RAM:
# (Verify in logs: no PostgreSQL SELECT / UPDATE executed)
```

