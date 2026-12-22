# Mint threat model

Mint is a small payments API: people register, open wallets, and move money between them. This page
asks one question from an attacker's side: **what would I want from Mint, and what stops me?** For each
goal it lists the defence in the code, the test that proves it, and what is still weak.

Last reviewed: 2026-12-22.

## What is worth attacking

| Asset | Why an attacker wants it | What breaks if they get it (CIA) |
|---|---|---|
| Account balances and the ledger | Money | Integrity: balances stop being true |
| Passwords, access tokens, refresh tokens | They unlock someone's account | Confidentiality and integrity of that account |
| Personal data (email, name, transaction history) | Fraud, phishing, resale | Confidentiality |
| The JWT signing key | Lets you mint a valid login for *anyone* | Everything |
| The service staying up | Ransom, or cover for fraud | Availability |

## Who might attack

1. **Anonymous internet user.** Can reach the API, has no account, or makes a throwaway one.
2. **Logged-in customer who goes too far.** Has a real account and tries to see or spend someone else's money.
3. **Someone holding a stolen token**, for example taken from the browser's `localStorage` through an XSS bug.
4. **A support admin**, or an attacker who has stolen an admin's token.
5. **Someone with a copy of the database** (leaked backup) **or a seat on the network** (public Wi-Fi).

## Where trust changes

```mermaid
flowchart LR
    B[Browser / script<br/>untrusted] -- HTTPS --> C[Caddy<br/>TLS, HSTS]
    C -- HTTP on private<br/>Docker network --> A[Mint API<br/>authn, authz, validation]
    A --> P[(PostgreSQL<br/>ledger, users,<br/>refresh-token hashes)]
    A --> R[(Redis, password-protected<br/>blacklist, rate limits,<br/>lockout, idempotency)]
```

Everything left of the API is attacker-controlled: the request body, every header (including
`X-Forwarded-For`), the token. The API checks all of it. Postgres and Redis trust the API, so they must
not be reachable by anyone else.

## Attacker goals, defences and gaps

### 1. Steal money

| How I would try | What stops it | Proof |
|---|---|---|
| Send a transfer from *your* account ID with *my* token (IDOR / BOLA) | The source account is locked (`SELECT ... FOR UPDATE`) and its owner must be the caller | `SecurityIT.cannotReadOrDebitAnotherUsersAccount` |
| Use an admin token to drain any account | Debits are owner-only. Admins can read for support, never spend | `SecurityIT.adminCannotDebitOtherUsersAccount`, `TransferServiceTest` |
| Send a negative amount so money flows to me | Bean validation, plus a database `CHECK` that balances cannot go below 0 | `TransferValidationIT`, `DatabaseConstraintIT` |
| Fire the same transfer twice at once to spend twice | Row locks in a fixed order, balance checked under the lock | `ConcurrencyIT` (20 runs) |
| Replay a captured transfer request | `Idempotency-Key`: the same key returns the original result and never debits twice. The same key with a different body gets 409 | `IdempotencyIT` |

**Still weak:** there are no per-day transfer limits, no step-up check (such as an OTP) for large
transfers, and no fraud scoring. A stolen token can still spend up to the balance, at 10 transfers per minute.

### 2. Take over an account

| How I would try | What stops it | Proof |
|---|---|---|
| Guess a password | BCrypt hashing; at least 10 characters and not on a common-password list; 5 login attempts per minute per IP; 5 failures lock that email for 15 minutes from any IP | `StrongPasswordValidatorTest`, `SecurityIT.repeatedFailuresLockTheAccount` |
| Dodge the per-IP limit by sending a fake `X-Forwarded-For` each time | The header is ignored unless the app sits behind our own proxy, which overwrites it | `ClientIpResolverTest`, `SecurityIT.spoofedForwardedForDoesNotBypassRateLimit` |
| Find out which emails are registered, then target them | Login takes the same time and gives the same message for "no such user" and "wrong password". Lockout applies to unknown emails too | `AuthServiceTest.unknownEmailStillComparesAgainstDummyHash`, `SecurityIT.lockoutAppliesToUnknownEmailsToo` |
| Forge a token | Tokens are HMAC-SHA256 signed. The app will not start without a 32-byte key and refuses the key that was once committed to the repo. `alg: none` and edited tokens are rejected | `JwtTokenProviderTest` |
| Reuse a stolen access token | It expires after 15 minutes. Logout blacklists it in Redis at once | `SecurityIT.logoutRevokesAccessAndRefreshTokens` |
| Reuse a stolen refresh token | Single use. Presenting a used one revokes every token from that login, for both thief and owner | `SecurityIT.refreshTokenReuseRevokesFamilyDurably` |
| Read refresh tokens out of a leaked database backup | Only their SHA-256 hash is stored | `SecurityIT.refreshTokensAreHashedAtRest` |
| Register with a weak password like `password123` | Rejected with 400 | `AuthControllerTest.shouldRejectCommonPassword` |

**Still weak:**
- There is no multi-factor authentication.
- Tokens live in `localStorage`, so any XSS bug in the front end could read them. Moving the refresh token into an `HttpOnly` cookie would close that, at the cost of needing CSRF protection.
- Anyone can lock a victim out for 15 minutes on purpose. That is the price of lockout; the lock is short for that reason.
- Registration still says "email already exists" (409), so it can reveal whether an email is registered. Fixing that needs email verification.
- HS256 uses one shared key for signing and checking. If more services ever need to check tokens, switch to RS256 or EdDSA so only the issuer holds the signing key.

### 3. Read other people's data

| How I would try | What stops it | Proof |
|---|---|---|
| Change the account or transfer ID in the URL | Owner check on every read. Admin reads of other accounts are logged as `ADMIN_CROSS_ACCOUNT_READ` | `SecurityIT`, `AccountServiceTest` |
| Call endpoints with no token | 401 everywhere except register, login, refresh and logout. `/auth/me` used to be public by mistake and returned 404 | `SecurityIT.anonymousCallsAreUnauthorized` |
| Make the server crash so its error shows internals | The catch-all handler returns a generic message and logs the detail server-side | `mint_attack.py` check 6 |
| Call the API from a malicious website in the victim's browser | CORS allows only the configured front-end origin, and never with credentials | `AuthControllerTest.corsRejectsUnknownOrigin` |
| Listen on the network | HTTPS through Caddy, with HSTS, so browsers refuse to drop back to plain HTTP | [HTTPS and Wireshark](https-and-wireshark.md) |

**Still weak:** "not found" (404) and "not yours" (403) are different answers, so a user can tell
whether an account ID exists. IDs are random UUIDs, so they cannot be guessed. Inside Docker, the hop
from Caddy to the API and the API's links to Postgres and Redis are not encrypted.

### 4. Cover my tracks or deny I did it (repudiation)

Every money movement writes two ledger entries (debit and credit) in the same transaction, and the
`SECURITY_AUDIT` log records logins, failures, lockouts, token reuse, logouts, refused access and admin
reads. Values are cleaned before logging so nobody can forge log lines.

**Still weak:** audit lines go to the normal application log. Nothing makes them tamper-evident, sends
them to a separate store, or raises an alert on a spike of `ACCESS_DENIED` or `LOGIN_LOCKED`.

### 5. Attack the infrastructure

- **Redis** needs a password, and Postgres and Redis listen on 127.0.0.1 only. Previously Redis was open on all interfaces with no password, so anyone on the network could clear the token blacklist or reset rate limits.
- **The API container** runs as a non-root user, and only Caddy is exposed.
- **Secrets** come from `.env` (gitignored) or environment variables, and nothing secret has a default.
- **Dependencies:** Dependabot, CodeQL and dependency review run in GitHub. Spring Boot was upgraded from 3.3.4 to 3.3.13, which fixes CVE-2025-22228: BCrypt accepted any password whose first 72 characters matched.

**Deliberate tradeoff:** when Redis is down, rate limiting, lockout and the token blacklist **fail open**.
Money stays correct because Postgres is the source of truth. For up to 15 minutes, though, a
logged-out access token still works and guessing is limited only by BCrypt's cost. A bank might choose
to fail closed for login instead.

### 6. Knock the service over (availability)

Login (5 per minute per IP) and transfers (10 per minute per user) are rate-limited in Redis with an
atomic Lua script. BCrypt keeps each password check slow on purpose.

**Still weak:** there is no global rate limit, and registration, refresh and reads are unlimited. A real
deployment would add limits at the proxy or a WAF.

## Findings from my own review

I reviewed the code as an attacker, scanned it with OWASP ZAP, and fixed what I found. The severities are my own rough rating.

| # | Severity | Finding | Fix |
|---|---|---|---|
| 1 | Critical | `application.yml` fell back to a JWT key committed to the public repo. Anyone could sign a token for any user. | No default. Startup fails without a 32-byte key, and the leaked key is refused. |
| 2 | High | Refresh-token reuse detection did nothing. `@Transactional` rolled the revocation back when the method threw. | `noRollbackFor = InvalidTokenException.class`, plus an integration test proving the revocation is saved. |
| 3 | High | The login rate limit trusted `X-Forwarded-For`, so a new fake IP per request bypassed it. | `ClientIpResolver` ignores the header unless behind our proxy, and then takes the proxy's entry. |
| 4 | High | Spring Security 6.3.3 had CVE-2025-22228 (BCrypt password over 72 characters). | Spring Boot upgraded to 3.3.13. Passwords capped at 72 bytes in code as well. |
| 5 | Medium | Refresh tokens were stored in plain text. | Only the SHA-256 hash is stored, migrated in place (`V6`). Tokens are now 256 random bits. |
| 6 | Medium | Logout left the refresh token alive for 7 days, and the UI's logout never called the server at all. | Logout revokes the refresh-token family, and the UI now calls it. |
| 7 | Medium | Admins could move money out of any account. | Debits are owner-only; admin reads are audited. |
| 8 | Medium | CORS allowed every origin, with credentials. | Explicit origin list, no credentials, short method and header lists. |
| 9 | Medium | Minimum password length was 6, with no blocklist. No per-account lockout. | 10 to 72 bytes plus a blocklist (NIST 800-63B style), and per-email lockout. |
| 10 | Low | Login timing showed which emails exist. The 500 handler echoed raw exception messages. | Dummy BCrypt check for unknown emails; generic 500 message. |
| 11 | Low | `/auth/me` was public by mistake. Missing tokens got 403 instead of 401. Logout with an expired token returned 500. | Fixed, each with a test. |
| 12 | Low | No CSP, frame or referrer headers. Redis open without a password. No audit log. | Added. |
| 13 | Low | Found by OWASP ZAP: a wrong HTTP method or unknown path returned 500 instead of 405 or 404. | Dedicated handlers, with tests. |

See [OWASP mapping](owasp-mapping.md) for how these line up with the OWASP lists, and
[security testing](security-testing.md) for how to run the attacks yourself.
