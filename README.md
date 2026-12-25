# Mint

[![Java](https://img.shields.io/badge/Java-21-orange.svg)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.3.13-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-blue.svg)](https://www.postgresql.org/)
[![Flyway](https://img.shields.io/badge/Flyway-Migrations-red.svg)](https://flywaydb.org/)
[![CI](https://github.com/NoviceDev92/Mint/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/NoviceDev92/Mint/actions/workflows/ci.yml)
[![CodeQL](https://github.com/NoviceDev92/Mint/actions/workflows/codeql.yml/badge.svg?branch=main)](https://github.com/NoviceDev92/Mint/actions/workflows/codeql.yml)

> A high-integrity, double-entry financial ledger and payment movement engine designed for accuracy, concurrency safety, and idempotent operations.

---

## Overview

**Mint** is a production-grade ledger backend engineered around the core principles used by modern payments infrastructure (such as Stripe and Modern Treasury). It provides an immutable, append-only record of financial transactions where money cannot be created or destroyed out of thin air.

### Core Engineering Principles

* **Double-Entry Bookkeeping:** Every monetary transfer generates exactly two paired, immutable ledger entries: one `DEBIT` and one `CREDIT` ($\sum \Delta = 0$). Every account tracks `opening_balance`, maintaining the invariant `balance = opening_balance + credits - debits`, backed by database `CHECK (balance >= 0)` and `CHECK (amount > 0)` constraints.
* **Exact Financial Precision:** Uses PostgreSQL `NUMERIC(19,4)` and Java `BigDecimal` throughout the domain with `@Digits(integer = 15, fraction = 4)` input validation to eliminate floating-point and over-precision rounding drift.
* **Deterministic Concurrency & Deadlock Prevention:** Prevents balance corruption from concurrent transfers using PostgreSQL pessimistic row-level write locks (`SELECT ... FOR UPDATE`). Deadlocks from simultaneous cross-transfers ($A \to B$ and $B \to A$) are mathematically prevented by enforcing strict lexical sorting on account UUIDs prior to lock acquisition.
* **Guaranteed Idempotency:** Endpoints accept an `Idempotency-Key` HTTP header backed by PostgreSQL `UNIQUE` constraints and a SHA-256 `request_hash` check (returning `409 Conflict` if a key is reused with a different payload). Redis serves `0`-SQL-query cached replays and `SETNX` in-flight locks, written strictly `AFTER_COMMIT` via `TransactionTemplate`, with graceful fail-open fallback to PostgreSQL (`REQUIRES_NEW` replay on concurrent unique-key races).
* **Distributed Rate Limiting:** Enforces atomic fixed-window rate limits via Redis Lua scripts (`INCR` + `EXPIRE`) on auth (`POST /login`: 5 req/min) and money movement (`POST /transfers`: 10 req/min), returning `429 Too Many Requests` with `Retry-After` and `X-RateLimit-*` headers (toggleable via `MINT_RATE_LIMIT_ENABLED`).
* **Read-Through Caching:** Offloads balance lookups (`GET /accounts/{id}`) to Redis with automatic `AFTER_COMMIT` cache eviction upon transfer completion.
* **Stateless Security with Instant Revocation:** Built with Spring Security and JJWT. Uses short-lived (15-minute) cryptographic access tokens paired with single-use refresh token rotation + family reuse detection (RFC 6819), refresh tokens stored only as SHA-256 hashes, and logout that revokes both tokens.
* **Attacker-Tested Security:** Threat model, OWASP API Top 10 mapping, per-account lockout, spoof-proof IP rate limiting, owner-only debits (admins included), restricted CORS, HTTPS via Caddy, a security audit log, CodeQL + Dependabot, and an attack script (`tools/attack/mint_attack.py`). See [SECURITY.md](SECURITY.md).

---

## Architecture

```
┌───────────────────────────┐
│  Client / mint-ui (React) │
└─────────────┬─────────────┘
              │ HTTPS / JSON (Bearer JWT + Idempotency-Key)
              ▼
┌────────────────────────────────────────────────────────┐
│ Caddy Reverse Proxy (TLS 1.2/1.3, HSTS, HTTP→HTTPS)    │
└─────────────┬──────────────────────────────────────────┘
              │
              ▼
┌────────────────────────────────────────────────────────┐
│ Spring Boot API & Filter Chain                         │
│ ├── JwtAuthenticationFilter (HMAC-SHA256 + Blacklist)  │
│ ├── RateLimitInterceptor (Atomic Redis Lua)            │
│ └── GlobalExceptionHandler (Unified JSON errors)       │
└─────────────┬──────────────────────────┬───────────────┘
              │                          │
              ▼                          ▼
┌──────────────────────────┐  ┌──────────────────────────┐
│ Service Layer            │  │ Redis 7                  │
│ ├── TransferService      │  │ ├── Rate-limit counters  │
│ ├── AccountService       │  │ ├── Idempotency cache    │
│ ├── AuthService          │  │ ├── In-flight locks      │
│ └── SecurityAuditLog     │  │ ├── JWT blacklist        │
└─────────────┬────────────┘  │ └── Account read cache   │
              │               └──────────────────────────┘
              ▼
┌────────────────────────────────────────────────────────┐
│ PostgreSQL 16 (Managed via Flyway V1–V6)               │
│ ├── users (Credentials & Profiles)                     │
│ ├── refresh_tokens (SHA-256 Hashed + Family Rotation)  │
│ ├── accounts (Balances + CHECK >= 0 + Row Locks)       │
│ ├── transfers (Idempotency Key + SHA-256 Request Hash) │
│ └── ledger_entries (Immutable Append-Only Audit Trail) │
└────────────────────────────────────────────────────────┘
```

---

## Database Schema & Migrations

Database evolution is version-controlled through Flyway migrations in `src/main/resources/db/migration/`:

* **`V1__create_users_table.sql`**: Identity management (`users`) and refresh token storage with cascading revocation.
* **`V2__create_accounts_table.sql`**: Wallets/ledger accounts with `NUMERIC(19,4)` balances and optimistic locking versions.
* **`V3__create_transfers_and_entries.sql`**: Transfer tracking with unique `idempotency_key` constraints and immutable double-entry `ledger_entries`.
* **`V4__add_token_family_to_refresh_tokens.sql`**: Adds `family_id`, `used`, and `revoked` columns for RFC 6819 refresh token reuse detection.
* **`V5__add_balance_check_and_idempotency_hash.sql`**: Adds `opening_balance`, `CHECK (balance >= 0)`, `CHECK (opening_balance >= 0)`, `CHECK (amount > 0)`, and `request_hash` on `transfers`.
* **`V6__hash_refresh_tokens.sql`**: Migrates refresh token storage to SHA-256 hashes (invalidating legacy plaintext rows).

---

## API Specification

### Authentication & Identity

| Method | Endpoint | Description | Auth Required |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/auth/register` | Register new user account with BCrypt password hashing | No |
| `POST` | `/api/v1/auth/login` | Authenticate credentials and receive Access + Refresh tokens | No |
| `POST` | `/api/v1/auth/refresh` | Rotate expired Access Token using valid Refresh Token | No |
| `POST` | `/api/v1/auth/logout` | Revoke the Access Token (Redis blacklist) and, with `{"refreshToken": "..."}` in the body, that session's refresh tokens | Bearer JWT |
| `GET` | `/api/v1/auth/me` | Fetch currently authenticated user profile | Bearer JWT |

### Accounts & Wallets

| Method | Endpoint | Description | Auth Required |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/accounts` | Open a new wallet/account with specified currency | Bearer JWT |
| `GET` | `/api/v1/accounts/me` | List all accounts owned by the authenticated caller | Bearer JWT |
| `GET` | `/api/v1/accounts/{id}` | Retrieve account details and current balance | Bearer JWT |
| `GET` | `/api/v1/accounts/{id}/entries` | Get paginated statement lines for an account | Bearer JWT |

### Transfers (Money Movement)

| Method | Endpoint | Header Required | Description |
| :--- | :--- | :--- | :--- |
| `POST` | `/api/v1/transfers` | `Idempotency-Key: <UUID>` | Execute double-entry transfer between accounts |
| `GET` | `/api/v1/transfers/{id}` | None | Fetch transfer execution status and details |

---

## Getting Started

### Prerequisites

* **Java 21** or later
* **Docker & Docker Compose** (for PostgreSQL and Redis)

### 1. Start Infrastructure

Create `.env` first (step 2). Then either start only PostgreSQL 16 and Redis, to run the API from your IDE or Maven:

```bash
docker compose up -d postgres redis
```

or the whole stack behind HTTPS (Caddy → API → PostgreSQL + Redis), reachable at `https://localhost`:

```bash
docker compose up -d --build
```

### 2. Configure Environment

Copy the example environment configuration and fill in the secrets:

```bash
cp .env.example .env
openssl rand -base64 48   # paste as JWT_SECRET
openssl rand -hex 24      # paste as REDIS_PASSWORD
```

There are no built-in default secrets: the app refuses to start without a `JWT_SECRET` of at least 32 bytes, and Docker Compose refuses to start without `DB_PASSWORD` and `REDIS_PASSWORD`. `./mvnw spring-boot:run` reads the same `.env` file. If you already have a `pgdata` volume from an older version, set `DB_PASSWORD=mintpassword` (the password it was created with).

### 3. Run the Application

Using the provided Maven Wrapper:

```bash
# On Windows (PowerShell / CMD):
.\mvnw.cmd spring-boot:run

# On macOS / Linux:
./mvnw spring-boot:run
```

The server starts on `http://localhost:8080`. Flyway will automatically execute pending database migrations upon startup.

---

## End-to-End Workflow Example

### 1. Register a User
```bash
curl -X POST http://localhost:8080/api/v1/auth/register \
  -H "Content-Type: application/json" \
  -d '{
    "email": "alex@example.com",
    "password": "SecurePassword123!",
    "fullName": "Alex Mercer"
  }'
```

*Response:*
```json
{
  "accessToken": "eyJhbGciOiJIUzI1NiJ9...",
  "refreshToken": "q3Jt0bX0m2u7vN1yJ4kV9cE8sLpR6wZaHfTgUiOdYeM",
  "tokenType": "Bearer",
  "expiresIn": 900
}
```

### 2. Create an Account
```bash
curl -X POST http://localhost:8080/api/v1/accounts \
  -H "Authorization: Bearer <ACCESS_TOKEN>" \
  -H "Content-Type: application/json" \
  -d '{
    "currency": "USD",
    "initialDeposit": 1000.00
  }'
```

### 3. Execute a Transfer
```bash
curl -X POST http://localhost:8080/api/v1/transfers \
  -H "Authorization: Bearer <ACCESS_TOKEN>" \
  -H "Idempotency-Key: 9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d" \
  -H "Content-Type: application/json" \
  -d '{
    "sourceAccountId": "771e8400-e29b-41d4-a716-446655440001",
    "destinationAccountId": "882e8400-e29b-41d4-a716-446655440002",
    "amount": 250.00,
    "currency": "USD"
  }'
```

*Response:*
```json
{
  "id": "111e8400-e29b-41d4-a716-446655440011",
  "idempotencyKey": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "sourceAccountId": "771e8400-e29b-41d4-a716-446655440001",
  "destinationAccountId": "882e8400-e29b-41d4-a716-446655440002",
  "amount": 250.0000,
  "currency": "USD",
  "status": "COMPLETED",
  "createdAt": "2026-10-18T09:30:00Z",
  "completedAt": "2026-10-18T09:30:00Z"
}
```

### 4. Query Audit Statement
```bash
curl -X GET "http://localhost:8080/api/v1/accounts/771e8400-e29b-41d4-a716-446655440001/entries?page=0&size=10" \
  -H "Authorization: Bearer <ACCESS_TOKEN>"
```

---

## Running the Automated Test Suite

Unit tests (`*Test.java` via Surefire) and Testcontainers integration tests (`*IT.java` via Failsafe against real PostgreSQL 16 and Redis 7) are separated:

```bash
# Unit tests (75 tests):
.\mvnw.cmd test        # Windows
./mvnw test            # macOS / Linux

# Integration tests with Testcontainers (51 tests — requires Docker):
.\mvnw.cmd verify      # Windows
./mvnw verify          # macOS / Linux
```

Integration test suites in `src/test/java/com/mint/integration/`:
* **`LedgerInvariantsIT`**: Verifies zero-sum ledger entries and `balance = opening_balance + credits - debits`.
* **`TransferValidationIT`**: Tests negative/zero amounts, self-transfers, unknown accounts, insufficient funds, overflow, and 5-decimal precision rejection.
* **`DatabaseConstraintIT`**: Verifies PostgreSQL `CHECK (balance >= 0)` (`SQLSTATE 23514`) directly via SQL.
* **`ConcurrencyIT`**: 20 iterations × 200 threads × 1,000 random/opposing/hot-account transfers with 0 deadlocks and 0 invariant drift.
* **`IdempotencyIT`**: Replay returns original response, mismatched payload returns `409 Conflict`, and concurrent duplicate keys write once.
* **`RedisCacheIT`**: Verifies 0 SQL queries on cached replays via `datasource-proxy`, rate limiting (`429`), and PostgreSQL fallback when Redis is flushed or paused.
* **`SecurityIT`**: Attacks over the real HTTP stack: IDOR on accounts and transfers, admin debit, refresh-token replay (family revocation actually committed), logout revocation, hashed tokens at rest, account lockout, `X-Forwarded-For` spoofing, and anonymous access.

Against a running instance, `python tools/attack/mint_attack.py` runs 21 attacks and reports each as DEFENDED or VULNERABLE (see [security testing](docs/security/security-testing.md)).

---

## Load Testing (Gatling) & Measured Benchmark

A Gatling simulation (`src/gatling/java/com/mint/load/TransferLoadSimulation.java`) + SQL invariant check (`loadtest/invariants.sql`) is included. See [`loadtest/README.md`](loadtest/README.md) for run instructions.

Measured locally against PostgreSQL 16 + Redis 7 containers (1,000 accounts, 50 virtual users, 60 seconds, `MINT_RATE_LIMIT_ENABLED=false`):

| Metric | Requests | Errors | p50 | p95 | p99 | Throughput |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| **All requests** | 31,448 | 0 | 86 ms | 173 ms | 265 ms | 515.54 req/s |
| **New transfers** | 28,569 | 0 | 88 ms | 177 ms | 269 ms | 468.34 req/s |
| **Idempotent replays** | 2,879 | 0 | 3 ms | 9 ms | 17 ms | 47.20 req/s |

Post-load SQL invariant check (`loadtest/invariants.sql`): `total_balance = 10000000.0000`, `total_opening_balance = 10000000.0000`, `difference = 0.0000`, `ledger_net = 0.0000`, `drifted_accounts = 0`, `negative_balances = 0`.

---

## Docker & CI

* **Docker image:** Multi-stage `Dockerfile` builds the Spring Boot JAR on `eclipse-temurin:21-jre-alpine` (`docker build -t mint:latest .`).
* **GitHub Actions:** [`.github/workflows/ci.yml`](.github/workflows/ci.yml) runs `mvnw test`, `mvnw verify` (Testcontainers), and `docker build` with Maven dependency caching and a read-only token. [`codeql.yml`](.github/workflows/codeql.yml) runs CodeQL SAST on Java and TypeScript, plus dependency review on pull requests. [`dependabot.yml`](.github/dependabot.yml) keeps Maven, npm, Docker and Actions dependencies patched.
* **HTTPS:** [`Caddyfile`](Caddyfile) terminates TLS (local CA for `localhost`, Let's Encrypt for a real domain), redirects HTTP, and sets HSTS.
* **Security Docs:** See [`SECURITY.md`](SECURITY.md), [`docs/security/threat-model.md`](docs/security/threat-model.md), [`docs/security/owasp-mapping.md`](docs/security/owasp-mapping.md), [`docs/security/security-testing.md`](docs/security/security-testing.md), and [`docs/security/https-and-wireshark.md`](docs/security/https-and-wireshark.md).
* **React Console (`mint-ui`):** Run `cd mint-ui && npm install && npm run dev` to launch the UI on `http://localhost:5173`.

---

## License

This project is licensed under the [MIT License](LICENSE).
