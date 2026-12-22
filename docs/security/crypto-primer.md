# Hashing, encryption and signing in Mint

Three different tools, often confused. Mint uses each for a different job.

| | Hashing | Encryption | Signing |
|---|---|---|---|
| **Question it answers** | "Is this the same thing I saw before?" | "Can only the right person read this?" | "Did this really come from us, unchanged?" |
| **Reversible?** | No, it's one-way | Yes, with the key | Not the point: the data is readable, the signature proves who made it |
| **Key** | None (a salt for passwords) | Needed to decrypt | Needed to sign; needed (or a public key) to verify |
| **In Mint** | Passwords (BCrypt), refresh tokens (SHA-256), idempotency payloads (SHA-256) | TLS between the browser and Caddy | Access tokens (JWT, HMAC-SHA256) |

## Why each choice

**Passwords: BCrypt, a slow hash with a salt.** People pick guessable passwords, so if the users table
leaks, an attacker will try billions of guesses. BCrypt is deliberately slow (about 100 ms per guess at
cost 10), and each password gets its own random salt, so precomputed tables are useless. BCrypt reads
only the first 72 bytes, so Mint caps passwords there instead of silently ignoring the rest.

**Refresh tokens: SHA-256, a fast hash.** A refresh token is 256 random bits, not something a person
chose, so there is nothing to guess and a slow hash would only slow down every refresh. Storing the
hash means a leaked database gives the attacker strings that `/refresh` will not accept.

**Access tokens: HMAC-SHA256 signature.** The JWT payload (email, role, expiry) is only Base64, so
anyone can *read* it. The signature means nobody can *change* it: edit one character and verification
fails. Whoever holds the key can sign, so the key must be secret, at least 256 bits, and never committed.
That is why Mint refuses to start without one.

**Network: TLS encryption.** Caddy encrypts traffic between the client and the server, so someone on
the same Wi-Fi cannot read passwords or tokens in transit. HSTS tells browsers never to try plain HTTP
for this site again. [HTTPS and Wireshark](https-and-wireshark.md) shows the difference on the wire.

## What Mint does not encrypt

Data at rest in Postgres (names, emails, balances) is not encrypted at the column level. A production
system would rely on disk or managed-database encryption, and might encrypt personal data with keys held
in a KMS, so that a stolen backup alone is useless.
