# Security testing

Three ways to attack Mint, from most automated to most hands-on. Only run these against your own instance.

## 1. Automated attack script

[`tools/attack/mint_attack.py`](../../tools/attack/mint_attack.py) plays the attacker for 21 checks and
reports each as DEFENDED or VULNERABLE. It needs only the Python 3 standard library, and it exits
non-zero if anything is vulnerable, so it can gate CI.

```bash
docker compose up -d --build
python tools/attack/mint_attack.py --base-url https://localhost --insecure
# options: --fast (skip the 61 s lockout wait)   --report results.json
```

| # | Attack | OWASP | Expected |
|---|---|---|---|
| 1 | Read, list and debit another user's account and transfer by swapping IDs | API1 BOLA | 403, balance unchanged |
| 2 | Forge a JWT with the signing key once committed to the repo; `alg: none`; edit a real token's payload | API2, A04 | 401 |
| 3 | Replay a used refresh token; use access and refresh tokens after logout | API2 | 401, whole family revoked |
| 4 | Replay a transfer; reuse its idempotency key with another amount; negative amount; overdraft | API6 | Debited once, 409, 400, 422 |
| 5 | Mass assignment: register with `"role": "ROLE_ADMIN"` | API3 | Role stays `ROLE_USER` |
| 6 | Weak password; malformed JSON to provoke a stack trace; no token | A07, A10 | 400 with no internals, 401 |
| 7 | CORS preflight from `https://evil.example`; security headers | API8 | No `Access-Control-Allow-Origin`; headers present |
| 8 | Guess passwords with a fake `X-Forwarded-For` per attempt; correct password after 5 failures | API4, A07 | 429 by attempt 6, then `ACCOUNT_LOCKED` |

### Results

Run on 2026-12-22 against the full Docker stack over HTTPS (`https://localhost`, through Caddy):

```text
[1] Broken object-level authorization (IDOR): swap IDs in the URL
  DEFENDED   Read another user's account by ID            GET /accounts/<victim> -> 403
  DEFENDED   Read another user's statement                GET /accounts/<victim>/entries -> 403
  DEFENDED   Read another user's transfer                 GET /transfers/<victim> -> 403
  DEFENDED   Transfer money OUT of the victim's account   -> 403, victim balance 999.0 -> 999.0
[2] Token forgery
  DEFENDED   Sign a token with the key once committed to the repo   -> 401
  DEFENDED   Unsigned token (alg=none)                               -> 401
  DEFENDED   Edit a real token's payload, keep its signature        -> 401
[3] Token replay
  DEFENDED   Replay a stolen, already-used refresh token   reuse old -> 401; newest token -> 401 (family revoked)
  DEFENDED   Use access + refresh token after logout       access -> 401, refresh -> 401
[4] Transaction integrity
  DEFENDED   Replay the same transfer request twice        201/201, same transfer id, debited 10.0 once
  DEFENDED   Reuse an idempotency key with another amount  -> 409
  DEFENDED   Negative amount                               -> 400
  DEFENDED   Spend more than the balance                   -> 422
[5] Mass assignment
  DEFENDED   Register with "role": "ROLE_ADMIN"            role granted: ROLE_USER
[6] Weak input and error leakage
  DEFENDED   Register with a top-breached password         password123 -> 400
  DEFENDED   Malformed JSON to provoke a stack trace       -> 400, internals leaked: False
  DEFENDED   Protected endpoint with no token              -> 401
[7] Browser-facing protections
  DEFENDED   CORS preflight from a hostile website         -> 403, no Access-Control-Allow-Origin
  DEFENDED   Security response headers present             missing: none
[8] Password guessing
  DEFENDED   Guess passwords faking a new IP per attempt   blocked with 429 at attempt 5
  DEFENDED   Correct password right after 5 failures       -> 429 ACCOUNT_LOCKED

21/21 attacks defended
```

The same run left this trail in the `SECURITY_AUDIT` log: 8 `ACCESS_DENIED`, 9 `LOGIN_FAILURE`,
1 `LOGIN_LOCKED`, 6 `REFRESH_TOKEN_REUSE` and 2 `LOGOUT`. None of the fake `X-Forwarded-For`
addresses appear in it: Caddy replaced the header, and the app logged the real peer.

```text
event=ACCESS_DENIED ip=172.20.0.1 method=POST path=/api/v1/transfers user=attacker-1c1cbc1c77@attack.test
event=LOGIN_LOCKED email=bruteforce-f7e0cc6c86@attack.test ip=172.20.0.1 lockSeconds=900
```

The script also caught a bug in itself. Its first run reported the lockout as VULNERABLE because the
malformed-JSON check had used up one per-IP login attempt, so the guessing loop reached only 4 failures.
Moving that check to `/register` fixed it, which shows why the attack order matters when limits are shared.

## 2. OWASP ZAP baseline scan (passive, automated)

**Result (2026-12-22):** the first scan raised 3 warnings. Two were real: a wrong HTTP method
(`GET /login`) and unknown paths returned **500** instead of 405 and 404, because the catch-all error
handler swallowed Spring's own exceptions. That is now fixed and tested
(`AuthControllerTest.wrongMethodIsMethodNotAllowed`, `unknownPathIsNotFound`). The rescan shows
**67 passed, 0 failed, 1 warning**. The remaining warning, "Non-Storable Content", is intended:
API responses carry `Cache-Control: no-store` so tokens and balances are never cached.

ZAP crawls the API and flags missing headers, information leaks and cookie problems. With the stack running:

```bash
docker run --rm --network host -v "$(pwd)/docs/security:/zap/wrk" ghcr.io/zaproxy/zaproxy:stable \
  zap-baseline.py -t https://localhost/api/v1/auth/login -r zap-baseline.html
```

On Docker Desktop (Windows and macOS), `--network host` may not reach the host. Use
`-t https://host.docker.internal/api/v1/auth/login` instead. The HTML report lands in `docs/security/`.

## 3. Manual testing with Burp Suite Community

This is where you show you think like an attacker. Each test takes a few minutes.

1. **Set up.** Start Burp, then open its browser (Proxy → Intercept → Open browser). Either run the UI (`cd mint-ui && npm run dev`) and use it through Burp's browser, or send API calls from Burp Repeater directly.
2. **IDOR.** Register two users, A and B. Send A's `GET /api/v1/accounts/{id}` to **Repeater**, then swap in B's token. Expect `403`. Repeat on `/entries` and `POST /transfers` with A's account as the source. **Screenshot.**
3. **Token tampering.** Open the **JSON Web Tokens** extension (BApp Store) or paste the token into the Decoder. Change `role` to `ROLE_ADMIN` or `sub` to B's email, and resend. Expect `401`. **Screenshot.**
4. **Refresh-token replay.** In Repeater, call `/auth/refresh` with a refresh token. Call it again with the *same* token (`401`), then with the new one from the first response (also `401`: the whole family is revoked). **Screenshot.**
5. **Password guessing.** Send `/auth/login` to **Intruder**, mark the password as the payload position, and load 10 guesses. Watch the status turn to `429` after 5. Add a header `X-Forwarded-For: §1.2.3.4§` with changing values and confirm it still stops. **Screenshot of the results table.**
6. **Transfer replay.** In Repeater, send the same `POST /transfers` twice with the same `Idempotency-Key`: same transfer ID, one debit. Change the amount and keep the key: `409`. **Screenshot.**

Save screenshots in `docs/security/img/` and add one line to the table below for each.

| Test | Result | Screenshot |
|---|---|---|
| IDOR on accounts and transfers | | |
| JWT tampering | | |
| Refresh-token replay | | |
| Password guessing and XFF spoofing | | |
| Transfer replay and tampering | | |

## Automated tests that cover the same attacks

These run in CI on every push, so a fix cannot quietly regress:
- `SecurityIT`: the attacks above, end to end against real PostgreSQL and Redis.
- `AuthServiceTest`, `JwtTokenProviderTest`, `StrongPasswordValidatorTest`, `ClientIpResolverTest`, `AuthControllerTest`: unit-level checks for each control.
