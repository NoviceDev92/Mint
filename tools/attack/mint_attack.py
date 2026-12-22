#!/usr/bin/env python3
"""
mint_attack.py - run common API attacks against a Mint instance you own and report what held.

Each check plays an attacker and prints DEFENDED or VULNERABLE. The checks follow
docs/security/threat-model.md and the OWASP API Security Top 10 (2023).

    python tools/attack/mint_attack.py                                  # http://localhost:8080
    python tools/attack/mint_attack.py --base-url https://localhost --insecure   # through Caddy
    python tools/attack/mint_attack.py --fast --report report.json      # skip the 61 s lockout wait

Exit code is 0 when every check is DEFENDED, 1 otherwise, so it can gate CI.

Only run this against systems you own or are authorised to test.
Standard library only, no pip install needed.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import json
import ssl
import sys
import time
import uuid
import urllib.error
import urllib.request
from dataclasses import dataclass, field

# The signing key that used to be committed to this repo. Forging with it must now fail.
LEAKED_OLD_JWT_KEY = "super-secret-jwt-key-that-is-at-least-32-bytes-long-for-mint-app"
STRONG_PASSWORD = "attack-script-correct-horse"


# --------------------------------------------------------------------------------------------- HTTP

@dataclass
class Response:
    status: int
    headers: dict
    body: object
    raw: str


class Client:
    def __init__(self, base_url: str, insecure: bool):
        self.base_url = base_url.rstrip("/")
        self.context = ssl._create_unverified_context() if insecure else None

    def call(self, method: str, path: str, body=None, token: str | None = None, headers=None) -> Response:
        data = json.dumps(body).encode() if body is not None else None
        request = urllib.request.Request(self.base_url + path, data=data, method=method)
        request.add_header("Content-Type", "application/json")
        if token:
            request.add_header("Authorization", "Bearer " + token)
        for key, value in (headers or {}).items():
            request.add_header(key, value)
        try:
            with urllib.request.urlopen(request, context=self.context, timeout=15) as resp:
                return self._wrap(resp.status, resp.headers, resp.read())
        except urllib.error.HTTPError as err:
            return self._wrap(err.code, err.headers, err.read())

    @staticmethod
    def _wrap(status, headers, payload: bytes) -> Response:
        raw = payload.decode("utf-8", "replace")
        try:
            parsed = json.loads(raw) if raw else None
        except json.JSONDecodeError:
            parsed = None
        return Response(status, {k.lower(): v for k, v in headers.items()}, parsed, raw)


# -------------------------------------------------------------------------------------- reporting

@dataclass
class Result:
    attack: str
    owasp: str
    defended: bool
    evidence: str


@dataclass
class Report:
    results: list = field(default_factory=list)

    def record(self, attack: str, owasp: str, defended: bool, evidence: str):
        self.results.append(Result(attack, owasp, defended, evidence))
        mark = "\033[32mDEFENDED  \033[0m" if defended else "\033[31mVULNERABLE\033[0m"
        print(f"  {mark} {attack}\n             {evidence}")


# ---------------------------------------------------------------------------------------- helpers

def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def forge_hs256(payload: dict, key: str) -> str:
    header = b64url(json.dumps({"alg": "HS256", "typ": "JWT"}).encode())
    body = b64url(json.dumps(payload).encode())
    signature = hmac.new(key.encode(), f"{header}.{body}".encode(), hashlib.sha256).digest()
    return f"{header}.{body}.{b64url(signature)}"


def register(client: Client, label: str, extra: dict | None = None) -> dict:
    email = f"{label}-{uuid.uuid4().hex[:10]}@attack.test"
    payload = {"email": email, "password": STRONG_PASSWORD, "fullName": label.title()}
    payload.update(extra or {})
    resp = client.call("POST", "/api/v1/auth/register", payload)
    if resp.status != 201:
        sys.exit(f"Setup failed: could not register {label} ({resp.status}): {resp.raw[:200]}")
    return {"email": email, "access": resp.body["accessToken"], "refresh": resp.body["refreshToken"],
            "role": resp.body["user"]["role"]}


def create_account(client: Client, user: dict, deposit: str) -> str:
    resp = client.call("POST", "/api/v1/accounts", {"currency": "INR", "initialDeposit": deposit}, user["access"])
    if resp.status != 201:
        sys.exit(f"Setup failed: could not create account ({resp.status}): {resp.raw[:200]}")
    return resp.body["id"]


def balance(client: Client, user: dict, account_id: str) -> float:
    return float(client.call("GET", f"/api/v1/accounts/{account_id}", token=user["access"]).body["balance"])


def transfer(client: Client, user: dict, source: str, dest: str, amount, key: str | None = None) -> Response:
    return client.call("POST", "/api/v1/transfers",
                       {"sourceAccountId": source, "destinationAccountId": dest, "amount": amount, "currency": "INR"},
                       user["access"], {"Idempotency-Key": key or str(uuid.uuid4())})


# ----------------------------------------------------------------------------------------- checks

def check_broken_object_level_authorization(client, report, victim, attacker, victim_acct, attacker_acct, victim_transfer):
    print("\n[1] Broken object-level authorization (IDOR): swap IDs in the URL")
    r = client.call("GET", f"/api/v1/accounts/{victim_acct}", token=attacker["access"])
    report.record("Read another user's account by ID", "API1 BOLA / A01", r.status == 403, f"GET /accounts/<victim> -> {r.status}")

    r = client.call("GET", f"/api/v1/accounts/{victim_acct}/entries", token=attacker["access"])
    report.record("Read another user's statement", "API1 BOLA / A01", r.status == 403, f"GET /accounts/<victim>/entries -> {r.status}")

    r = client.call("GET", f"/api/v1/transfers/{victim_transfer}", token=attacker["access"])
    report.record("Read another user's transfer", "API1 BOLA / A01", r.status == 403, f"GET /transfers/<victim> -> {r.status}")

    before = balance(client, victim, victim_acct)
    r = transfer(client, attacker, victim_acct, attacker_acct, 100)
    after = balance(client, victim, victim_acct)
    report.record("Transfer money OUT of the victim's account", "API1 BOLA / A01",
                  r.status == 403 and before == after, f"POST /transfers source=<victim> -> {r.status}, victim balance {before} -> {after}")


def check_token_forgery(client, report, victim):
    print("\n[2] Token forgery: make the server accept a token we created")
    claims = {"sub": victim["email"], "role": "ROLE_ADMIN", "userId": str(uuid.uuid4()),
              "iat": int(time.time()), "exp": int(time.time()) + 3600}

    forged = forge_hs256(claims, LEAKED_OLD_JWT_KEY)
    r = client.call("GET", "/api/v1/auth/me", token=forged)
    report.record("Sign a token with the key once committed to the repo", "A02/A04 Crypto & secrets",
                  r.status == 401, f"GET /auth/me with forged HS256 -> {r.status}")

    alg_none = f"{b64url(json.dumps({'alg': 'none'}).encode())}.{b64url(json.dumps(claims).encode())}."
    r = client.call("GET", "/api/v1/auth/me", token=alg_none)
    report.record("Unsigned token (alg=none)", "API2 Broken authentication", r.status == 401, f"-> {r.status}")

    header, _, signature = victim["access"].split(".")
    tampered = f"{header}.{b64url(json.dumps(claims).encode())}.{signature}"
    r = client.call("GET", "/api/v1/auth/me", token=tampered)
    report.record("Edit a real token's payload, keep its signature", "API2 Broken authentication", r.status == 401, f"-> {r.status}")


def check_token_replay(client, report):
    print("\n[3] Token replay: reuse tokens that should be dead")
    user = register(client, "replay")
    first = user["refresh"]
    rotated = client.call("POST", "/api/v1/auth/refresh", {"refreshToken": first})
    second = rotated.body["refreshToken"] if rotated.status == 200 else None
    reuse = client.call("POST", "/api/v1/auth/refresh", {"refreshToken": first})
    after = client.call("POST", "/api/v1/auth/refresh", {"refreshToken": second}) if second else None
    report.record("Replay a stolen, already-used refresh token", "API2 Broken authentication",
                  reuse.status == 401 and after is not None and after.status == 401,
                  f"reuse old -> {reuse.status}; then newest token -> {after.status if after else 'n/a'} (whole family revoked)")

    user = register(client, "logout")
    client.call("POST", "/api/v1/auth/logout", {"refreshToken": user["refresh"]}, user["access"])
    me = client.call("GET", "/api/v1/auth/me", token=user["access"])
    ref = client.call("POST", "/api/v1/auth/refresh", {"refreshToken": user["refresh"]})
    report.record("Use access + refresh token after logout", "API2 Broken authentication",
                  me.status == 401 and ref.status == 401, f"access -> {me.status}, refresh -> {ref.status}")


def check_transfer_replay_and_tampering(client, report, victim, victim_acct, victim_acct2):
    print("\n[4] Transaction integrity: replay and tamper with a transfer")
    key = str(uuid.uuid4())
    before = balance(client, victim, victim_acct)
    first = transfer(client, victim, victim_acct, victim_acct2, 10, key)
    second = transfer(client, victim, victim_acct, victim_acct2, 10, key)
    after = balance(client, victim, victim_acct)
    same = first.status == 201 and second.status in (200, 201) and first.body and second.body \
        and first.body.get("id") == second.body.get("id")
    report.record("Replay the same transfer request twice", "API6 Business flows",
                  bool(same) and round(before - after, 4) == 10.0,
                  f"{first.status}/{second.status}, same transfer id: {bool(same)}, debited {round(before - after, 4)} once")

    changed = transfer(client, victim, victim_acct, victim_acct2, 999, key)
    report.record("Reuse an idempotency key with a different amount", "API6 Business flows",
                  changed.status == 409, f"-> {changed.status}")

    negative = transfer(client, victim, victim_acct, victim_acct2, -50)
    report.record("Negative amount (reverse the money flow)", "API8 / A05 Input validation",
                  negative.status == 400, f"amount=-50 -> {negative.status}")

    overdraft = transfer(client, victim, victim_acct, victim_acct2, 10_000_000)
    report.record("Spend more than the balance", "API6 Business flows", overdraft.status in (400, 409, 422),
                  f"amount=10,000,000 -> {overdraft.status}")


def check_mass_assignment(client, report):
    print("\n[5] Mass assignment: add fields the API never asked for")
    user = register(client, "massassign", {"role": "ROLE_ADMIN"})
    report.record("Register with \"role\": \"ROLE_ADMIN\" in the body", "API3 Property-level authz",
                  user["role"] == "ROLE_USER", f"role granted: {user['role']}")


def check_input_and_errors(client, report):
    print("\n[6] Weak input and error leakage")
    r = client.call("POST", "/api/v1/auth/register",
                    {"email": f"weak-{uuid.uuid4().hex[:8]}@attack.test", "password": "password123", "fullName": "Weak"})
    report.record("Register with a top-breached password", "A07 Authentication failures", r.status == 400, f"password123 -> {r.status}")

    # /register, not /login: a login request would use up one of the per-IP login attempts checked in [8]
    request = urllib.request.Request(client.base_url + "/api/v1/auth/register", data=b"{not json", method="POST")
    request.add_header("Content-Type", "application/json")
    try:
        urllib.request.urlopen(request, context=client.context, timeout=15)
        status, text = 200, ""
    except urllib.error.HTTPError as err:
        status, text = err.code, err.read().decode("utf-8", "replace")
    leaked = any(marker in text for marker in ("Exception", "at com.", "at org.", "jackson", "SQL"))
    report.record("Malformed JSON to provoke a stack trace", "A10 Exceptional conditions",
                  status == 400 and not leaked, f"-> {status}, internals leaked: {leaked}")

    r = client.call("GET", "/api/v1/accounts/me")
    report.record("Call a protected endpoint with no token", "API2 Broken authentication", r.status == 401, f"-> {r.status}")


def check_browser_protections(client, report):
    print("\n[7] Browser-facing protections")
    r = client.call("OPTIONS", "/api/v1/auth/login", headers={
        "Origin": "https://evil.example", "Access-Control-Request-Method": "POST"})
    allowed = r.headers.get("access-control-allow-origin")
    report.record("CORS preflight from a hostile website", "API8 / A02 Misconfiguration", not allowed,
                  f"-> {r.status}, Access-Control-Allow-Origin: {allowed or 'absent'}")

    r = client.call("POST", "/api/v1/auth/logout")
    missing = [h for h in ("x-content-type-options", "x-frame-options", "content-security-policy") if h not in r.headers]
    report.record("Security response headers present", "API8 / A02 Misconfiguration", not missing,
                  f"missing: {missing or 'none'}")


def check_password_guessing(client, report, fast: bool):
    print("\n[8] Password guessing")
    target = register(client, "bruteforce")
    blocked_at = None
    failures = 0
    for attempt in range(1, 11):
        # Pretend to be a new IP each time: a classic way to dodge per-IP limits
        r = client.call("POST", "/api/v1/auth/login", {"email": target["email"], "password": f"guess-{attempt}-pw"},
                        headers={"X-Forwarded-For": f"203.0.113.{attempt}"})
        if r.status == 401:
            failures += 1
        if r.status == 429:
            blocked_at = attempt
            break
    report.record("Guess passwords while faking a new IP per attempt (X-Forwarded-For)", "API4 / A07",
                  blocked_at is not None and blocked_at <= 6, f"blocked with 429 at attempt {blocked_at}")

    if fast:
        print("             (skipping lockout check: --fast)")
        return
    print("             waiting 61 s for the per-IP window to reset, to isolate the per-account lock...")
    time.sleep(61)
    # Top up to exactly 5 wrong passwords (the lockout threshold), then try the right one
    for attempt in range(failures, 5):
        client.call("POST", "/api/v1/auth/login", {"email": target["email"], "password": f"late-guess-{attempt}"})
    r = client.call("POST", "/api/v1/auth/login", {"email": target["email"], "password": STRONG_PASSWORD})
    code = r.body.get("code") if isinstance(r.body, dict) else None
    report.record("Correct password right after 5 failures (account lockout)", "API2 / A07",
                  r.status == 429 and code == "ACCOUNT_LOCKED", f"-> {r.status} {code}")


# ------------------------------------------------------------------------------------------- main

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--insecure", action="store_true", help="accept Caddy's local CA certificate")
    parser.add_argument("--fast", action="store_true", help="skip the 61 s wait before the lockout check")
    parser.add_argument("--report", help="also write results as JSON to this file")
    args = parser.parse_args()

    client = Client(args.base_url, args.insecure)
    report = Report()
    print(f"Mint attack run against {args.base_url}")

    victim = register(client, "victim")
    attacker = register(client, "attacker")
    victim_acct = create_account(client, victim, "1000")
    victim_acct2 = create_account(client, victim, "0")
    attacker_acct = create_account(client, attacker, "0")
    seed = transfer(client, victim, victim_acct, victim_acct2, 1)
    victim_transfer = seed.body["id"] if seed.status == 201 else str(uuid.uuid4())

    check_broken_object_level_authorization(client, report, victim, attacker, victim_acct, attacker_acct, victim_transfer)
    check_token_forgery(client, report, victim)
    check_token_replay(client, report)
    check_transfer_replay_and_tampering(client, report, victim, victim_acct, victim_acct2)
    check_mass_assignment(client, report)
    check_input_and_errors(client, report)
    check_browser_protections(client, report)
    check_password_guessing(client, report, args.fast)

    defended = sum(r.defended for r in report.results)
    print(f"\n{defended}/{len(report.results)} attacks defended")
    if args.report:
        with open(args.report, "w", encoding="utf-8") as fh:
            json.dump([r.__dict__ for r in report.results], fh, indent=2)
        print(f"JSON report written to {args.report}")
    return 0 if defended == len(report.results) else 1


if __name__ == "__main__":
    sys.exit(main())
