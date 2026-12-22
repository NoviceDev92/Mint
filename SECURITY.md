# Security

Mint moves money, so it is built and tested from an attacker's point of view. This page is the entry
point. The detail is in [`docs/security/`](docs/security/).

| Document | What it covers |
|---|---|
| [Threat model](docs/security/threat-model.md) | What an attacker wants from Mint, what stops them, what is still weak, and the findings fixed from my own review |
| [OWASP mapping](docs/security/owasp-mapping.md) | Each OWASP API Top 10 (2023) and Top 10 (2025) risk, mapped to code and tests |
| [Security testing](docs/security/security-testing.md) | How to attack Mint yourself (`mint_attack.py`, OWASP ZAP, Burp), with results |
| [Crypto primer](docs/security/crypto-primer.md) | Hashing vs encryption vs signing, and why Mint uses each where it does |
| [HTTPS and Wireshark](docs/security/https-and-wireshark.md) | TLS with Caddy, and a plain-HTTP vs TLS packet capture |

## Controls at a glance

- **Authentication:**
  - BCrypt passwords, 10 to 72 bytes, checked against a common-password blocklist.
  - 15-minute HMAC-signed JWTs. There is no default signing key: the app refuses to start without a strong one.
  - Single-use refresh tokens, stored only as SHA-256 hashes. Reuse revokes every token from that login.
  - Logout revokes both the access token and the refresh token.
- **Brute force:** 5 login attempts per minute per IP (a spoofed `X-Forwarded-For` does not help), and 5 failures lock that email for 15 minutes from any IP.
- **Authorization:** owner-only reads and debits. Admins can read for support but cannot move money, and every admin read is audited.
- **Transactions:** idempotency keys against replay, row locks against double-spending, and database `CHECK` constraints as a last line of defence.
- **Transport and browser:** HTTPS with HSTS through Caddy, CORS limited to the front end, and CSP, frame-deny and no-sniff headers.
- **Infrastructure:** Redis needs a password, databases are bound to localhost, and the container runs as non-root.
- **Supply chain:** Dependabot, CodeQL (`security-extended`), and dependency review on pull requests.
- **Detection:** a `SECURITY_AUDIT` log of logins, failures, lockouts, token reuse, refused access and admin reads.

## Reporting a vulnerability

Please don't open a public issue. Use GitHub's **Report a vulnerability** button
(Security → Advisories) on this repository. I aim to reply within a week.
