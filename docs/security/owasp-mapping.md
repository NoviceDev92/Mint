# OWASP mapping

How Mint's controls line up with the two OWASP lists that matter for a payments API. Each row names the
code and the test, so every claim can be checked.

## OWASP API Security Top 10 (2023)

| Risk | Mint's control | Code | Test |
|---|---|---|---|
| **API1 Broken object-level authorization** | Every account and transfer read or debit checks the owner. Admin reads are audited | `AccountService.authorizeRead`, `TransferService` | `SecurityIT.cannotReadOrDebitAnotherUsersAccount` |
| **API2 Broken authentication** | BCrypt; signed 15-minute JWTs; single-use refresh tokens with family revocation, hashed at rest; logout revokes both tokens; per-IP limit plus per-email lockout | `AuthService`, `JwtTokenProvider`, `LoginAttemptService` | `AuthServiceTest`, `JwtTokenProviderTest`, `SecurityIT` |
| **API3 Broken object-property-level authorization** | Request DTOs carry only client-settable fields. `role` cannot be sent at registration. Responses are DTOs and never expose `passwordHash` | `RegisterRequest`, `UserResponse` | `mint_attack.py` check 5 (mass assignment) |
| **API4 Unrestricted resource consumption** | Redis rate limits: login 5/min per IP, transfers 10/min per user. Field size limits on input | `RateLimitInterceptor`, `rate_limiter.lua` | `RedisCacheIT.eleventhTransferInWindowIsRateLimited` |
| **API5 Broken function-level authorization** | Admin role cannot debit others. Only register, login, refresh and logout are public | `SecurityConfig`, `TransferService` | `SecurityIT.adminCannotDebitOtherUsersAccount`, `SecurityIT.anonymousCallsAreUnauthorized` |
| **API6 Unrestricted access to sensitive business flows** | Idempotency keys stop replayed transfers. The same key with a different body gets 409. Balance checked under a row lock | `IdempotencyService`, `RequestHasher`, `TransferService` | `IdempotencyIT`, `ConcurrencyIT` |
| **API7 Server-side request forgery** | Not applicable: the API never fetches a URL a user supplies | n/a | n/a |
| **API8 Security misconfiguration** | Restricted CORS; CSP, frame and no-sniff headers; HTTPS and HSTS at Caddy; no secret defaults; Redis password; DB ports on localhost only | `SecurityConfig`, `Caddyfile`, `docker-compose.yml` | `AuthControllerTest.cors*`, `AuthControllerTest.sendsSecurityHeaders` |
| **API9 Improper inventory management** | One versioned API (`/api/v1`), documented in the README | README | n/a |
| **API10 Unsafe consumption of APIs** | Not applicable: no third-party APIs are called | n/a | n/a |

## OWASP Top 10 (2025)

| Risk | Mint's control |
|---|---|
| **A01 Broken access control** | Owner checks (API1, API5 above). 401 for missing tokens and 403 for someone else's data |
| **A02 Security misconfiguration** | See API8. Unused public routes (Swagger paths with no Swagger installed) were removed from the allow-list |
| **A03 Software supply chain failures** | Dependabot (Maven, npm, Docker, Actions), CodeQL, dependency review on PRs. Spring Boot patched for CVE-2025-22228. CI token is read-only |
| **A04 Cryptographic failures** | BCrypt for passwords; SHA-256 for refresh tokens at rest; HMAC-SHA256 for JWTs with a 256-bit-minimum key; TLS in front. See [crypto primer](crypto-primer.md) |
| **A05 Injection** | Spring Data JPA with bound parameters only, no string-built SQL. Bean validation on all input. Audit log strips CR/LF (log injection) |
| **A06 Insecure design** | This threat model; double-entry ledger; database `CHECK` constraints as a last line of defence |
| **A07 Authentication failures** | See API2. Password policy follows NIST SP 800-63B: length and blocklist, no composition rules |
| **A08 Software or data integrity failures** | Signed tokens with the algorithm pinned by the key type (`alg: none` rejected). Flyway migrations are versioned and validated at startup (`ddl-auto: validate`) |
| **A09 Security logging and alerting failures** | `SECURITY_AUDIT` log for logins, failures, lockouts, token reuse, logouts, denied access and admin reads. **Gap:** no alerting yet |
| **A10 Mishandling of exceptional conditions** | A global handler returns generic messages, with no stack traces or SQL. Redis outage fails open on purpose and is documented. Logout with a bad token returns 204, not 500 |
