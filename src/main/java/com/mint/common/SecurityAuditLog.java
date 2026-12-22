package com.mint.common;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

/**
 * Writes security events to a dedicated "SECURITY_AUDIT" logger, one key=value line per event,
 * so they can be routed to a separate file or a SIEM without touching application logs.
 *
 * Events: LOGIN_SUCCESS, LOGIN_FAILURE, LOGIN_LOCKED, LOGIN_REJECTED_LOCKED, REFRESH_TOKEN_REUSE,
 * LOGOUT, ACCESS_DENIED, ADMIN_CROSS_ACCOUNT_READ.
 *
 * Never pass passwords or tokens here. Values are stripped of whitespace and CR/LF so an attacker
 * cannot forge extra log lines or fields (log injection, CWE-117).
 */
@Component
public class SecurityAuditLog {

    private static final Logger AUDIT = LoggerFactory.getLogger("SECURITY_AUDIT");

    private final ClientIpResolver clientIpResolver;

    public SecurityAuditLog(ClientIpResolver clientIpResolver) {
        this.clientIpResolver = clientIpResolver;
    }

    public void event(String type, Map<String, ?> fields) {
        StringJoiner line = new StringJoiner(" ");
        line.add("event=" + type);
        TreeMap<String, Object> sorted = new TreeMap<>(fields);
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            sorted.putIfAbsent("ip", clientIpResolver.resolve(attributes.getRequest()));
        }
        sorted.forEach((key, value) -> line.add(key + "=" + sanitize(value)));
        AUDIT.info(line.toString());
    }

    static String sanitize(Object value) {
        if (value == null) {
            return "-";
        }
        return value.toString().replaceAll("[\\s=]", "_");
    }
}
