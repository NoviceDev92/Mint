package com.mint.common;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Works out the caller's IP address for rate limiting and audit logs.
 *
 * X-Forwarded-For is a plain request header: any client can send "X-Forwarded-For: 1.2.3.4" and pick
 * a fresh value on every request. Trusting it blindly lets an attacker dodge the per-IP login limit
 * forever. So by default the header is ignored and the TCP peer address is used.
 *
 * Only when the app sits behind our own reverse proxy (Caddy in docker-compose, which overwrites the
 * header with the real client address) is {@code mint.security.trust-forwarded-for=true} set. Even then
 * the right-most entry is used: that is the one our proxy appended, while anything to its left came
 * from the client and may be forged.
 */
@Component
public class ClientIpResolver {

    private final boolean trustForwardedFor;

    public ClientIpResolver(@Value("${mint.security.trust-forwarded-for:false}") boolean trustForwardedFor) {
        this.trustForwardedFor = trustForwardedFor;
    }

    public String resolve(HttpServletRequest request) {
        if (trustForwardedFor) {
            String forwardedFor = request.getHeader("X-Forwarded-For");
            if (forwardedFor != null && !forwardedFor.isBlank()) {
                String[] hops = forwardedFor.split(",");
                String lastHop = hops[hops.length - 1].trim();
                if (!lastHop.isEmpty()) {
                    return lastHop;
                }
            }
        }
        return request.getRemoteAddr();
    }
}
