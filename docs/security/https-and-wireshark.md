# HTTPS with Caddy, and seeing the difference in Wireshark

## Run the stack behind HTTPS

```bash
cp .env.example .env          # fill in DB_PASSWORD, REDIS_PASSWORD, JWT_SECRET
docker compose up -d --build
curl -k https://localhost/api/v1/accounts/me     # 401: reached the API over TLS
curl -I http://localhost/                        # 308 redirect to https://
```

`-k` is needed because Caddy issues the `localhost` certificate from its own local certificate
authority. To trust it instead, copy the root certificate out and add it to your OS trust store:

```bash
docker compose cp caddy:/data/caddy/pki/authorities/local/root.crt ./caddy-root.crt
```

How it fits together:
- Caddy is the only service published on 80 and 443. It redirects HTTP to HTTPS and adds `Strict-Transport-Security`.
- The API listens only on the private Docker network.
- Caddy replaces any `X-Forwarded-For` the client sends with the real client IP. That is why the API can trust that header here (`MINT_TRUST_FORWARDED_FOR=true`), and must not when exposed directly.

## Capture the same login with and without TLS

Port `127.0.0.1:8081` is a **demo-only** plain-HTTP route through the same Caddy, so the request is
identical and only the encryption differs.

1. Install Wireshark. On Windows, tick **Npcap** with "Support loopback traffic" during setup.
2. Start a capture on the **Adapter for loopback traffic capture** (Windows) or `lo` / `lo0` (Linux and macOS).
3. **Without TLS.** Apply the display filter `tcp.port == 8081`, then run:
   ```bash
   curl http://127.0.0.1:8081/api/v1/auth/login -H "Content-Type: application/json" \
        -d '{"email":"demo@mint.test","password":"demo-password-123"}'
   ```
   Right-click a packet, then **Follow → HTTP Stream**. The email, password and response are readable as plain text. **Screenshot 1.**
4. **With TLS.** Filter on `tcp.port == 443`, then run the same request against `https://localhost` (with `-k`).
   Follow the TCP stream: you see a TLS handshake (Client Hello with SNI `localhost`) and then only "Application Data" records. **Screenshot 2.**
5. Optional: look at the Client Hello and Server Hello to see the TLS version (1.3) and cipher suite that were agreed.

What this shows: without TLS, anyone on the path (shared Wi-Fi, a compromised router, the ISP) can read
credentials and tokens. TLS gives confidentiality and integrity in transit, and HSTS stops a downgrade
back to HTTP.

Put screenshots in `docs/security/img/` as `wireshark-plain-http.png` and `wireshark-tls.png`.
