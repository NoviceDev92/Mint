package com.mint.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class ClientIpResolverTest {

    @Test
    @DisplayName("Directly exposed: a forged X-Forwarded-For header is ignored")
    void ignoresForwardedForByDefault() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("203.0.113.7");
        request.addHeader("X-Forwarded-For", "1.2.3.4");

        assertThat(new ClientIpResolver(false).resolve(request)).isEqualTo("203.0.113.7");
    }

    @Test
    @DisplayName("Behind our proxy: the right-most hop (added by the proxy) is used, not the client's forged prefix")
    void usesRightMostHopWhenProxyTrusted() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.5"); // the proxy container
        request.addHeader("X-Forwarded-For", "1.2.3.4, 198.51.100.20");

        assertThat(new ClientIpResolver(true).resolve(request)).isEqualTo("198.51.100.20");
    }

    @Test
    @DisplayName("Behind our proxy with no header: falls back to the TCP peer")
    void fallsBackToRemoteAddr() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("172.18.0.5");

        assertThat(new ClientIpResolver(true).resolve(request)).isEqualTo("172.18.0.5");
    }

    @Test
    @DisplayName("Audit values cannot smuggle new lines or fields into the log")
    void auditSanitizesLogInjection() {
        assertThat(SecurityAuditLog.sanitize("evil@x.com\nevent=LOGIN_SUCCESS user=admin"))
                .doesNotContain("\n")
                .doesNotContain(" ")
                .doesNotContain("=");
    }
}
