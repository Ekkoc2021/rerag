package com.rerag.boot.api;

import com.rerag.boot.iam.BrowserSessions;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;

import static org.junit.jupiter.api.Assertions.*;

class BrowserIdentityTest {
    @Test void cookieSessionsRequireAnExplicitSameOriginRequest() {
        var request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        request.setServerName("127.0.0.1");
        request.setRemoteAddr("127.0.0.1");
        request.addHeader("Host","127.0.0.1:18080");
        request.addHeader("Origin","http://127.0.0.1:18080");
        assertFalse(BrowserSessions.sameOrigin(request));
        request.addHeader("X-Rerag-Browser","1");
        assertTrue(BrowserSessions.sameOrigin(request));
        request.addHeader("Sec-Fetch-Site","same-site");
        assertFalse(BrowserSessions.sameOrigin(request));
        request.removeHeader("Sec-Fetch-Site");
        request.removeHeader("Origin");
        request.addHeader("Origin","http://127.0.0.1:18181");
        assertFalse(BrowserSessions.sameOrigin(request));
        request.setRemoteAddr("192.168.1.100");
        assertFalse(BrowserSessions.transport(request));
        request.setSecure(true);
        assertTrue(BrowserSessions.transport(request));
    }

    @Test void browserTokenBindsTenantNonceAudienceAndAuthorizedParty() {
        Jwt jwt = Jwt.withTokenValue("test").header("alg","RS256").subject("user")
                .claim("tenant","primary").claim("nonce","one").claim("azp","web")
                .audience(List.of("web","second")).issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300)).build();
        var identity = new EnterpriseIdentity(t -> jwt,"api","primary");
        assertEquals("user",identity.browser("test","web","one").actor());
        assertFalse(identity.matches("user","Bearer test"));
        assertThrows(JwtException.class, () -> identity.browser("test","web","two"));
        assertThrows(JwtException.class, () -> identity.browser("test","second","one"));
        assertThrows(JwtException.class, () -> identity.browser("test","unknown","one"));
        assertThrows(JwtException.class, () ->
                new EnterpriseIdentity(t -> jwt,"api","other").browser("test","web","one"));
    }
}
