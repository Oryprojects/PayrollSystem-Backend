package com.ofps.controller;

import com.ofps.security.AuthCookieFactory;
import com.ofps.security.JwtTokenProvider;
import com.ofps.security.TokenRevocationService;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Logout used to expire the cookies and nothing else, so a token the browser (or anyone who
 * copied it) was holding kept working for the rest of its 30 minutes. It now revokes every
 * token on the request server-side.
 */
class AuthControllerLogoutTest {

    private AuthController ctrl;
    private JwtTokenProvider tokenProvider;
    private TokenRevocationService revocations;
    private AuthCookieFactory cookies;

    @BeforeEach
    void setUp() {
        tokenProvider = mock(JwtTokenProvider.class);
        revocations = new TokenRevocationService();
        cookies = new AuthCookieFactory();
        ctrl = new AuthController();
        ReflectionTestUtils.setField(ctrl, "tokenProvider", tokenProvider);
        ReflectionTestUtils.setField(ctrl, "tokenRevocationService", revocations);
        ReflectionTestUtils.setField(ctrl, "cookieFactory", cookies);
    }

    private Claims claims(String jti) {
        Date now = new Date();
        return Jwts.claims().setSubject("alice").setId(jti)
                .setIssuedAt(new Date(now.getTime() - 60_000))
                .setExpiration(new Date(now.getTime() + 600_000));
    }

    private boolean revoked(String jti) {
        return revocations.isRevoked(jti, "alice", new Date(System.currentTimeMillis() - 60_000));
    }

    @Test
    void theBearerTokenIsRevoked() {
        when(tokenProvider.parseClaimsOrNull("bearer.jwt")).thenReturn(claims("jti-bearer"));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer bearer.jwt");

        ResponseEntity<?> resp = ctrl.logout(req, new MockHttpServletResponse());

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(revoked("jti-bearer")).isTrue();
    }

    @Test
    void onlyTheTabsOwnBearerTokenIsRevokedWhenTheCookieHoldsAnotherTabsSignIn() {
        // Two tabs of one browser, two accounts: the cookie is whichever tab signed in last. Signing out in one tab
        // must not end the other tab's sign-in.
        when(tokenProvider.parseClaimsOrNull("cookie.jwt")).thenReturn(claims("jti-cookie"));
        when(tokenProvider.parseClaimsOrNull("bearer.jwt")).thenReturn(claims("jti-bearer"));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie("access_token", "cookie.jwt"));
        req.addHeader("Authorization", "Bearer bearer.jwt");

        ctrl.logout(req, new MockHttpServletResponse());

        assertThat(revoked("jti-bearer")).isTrue();
        assertThat(revoked("jti-cookie")).isFalse();
    }

    @Test
    void aRequestWithOnlyTheCookieRevokesTheCookiesToken() {
        when(tokenProvider.parseClaimsOrNull("cookie.jwt")).thenReturn(claims("jti-cookie"));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie("access_token", "cookie.jwt"));

        ctrl.logout(req, new MockHttpServletResponse());

        assertThat(revoked("jti-cookie")).isTrue();
    }

    @Test
    void aTokenNobodyLoggedOutIsUntouched() {
        when(tokenProvider.parseClaimsOrNull("bearer.jwt")).thenReturn(claims("jti-bearer"));
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer bearer.jwt");

        ctrl.logout(req, new MockHttpServletResponse());

        assertThat(revoked("jti-someone-else")).isFalse();
    }

    @Test
    void anInvalidOrExpiredTokenIsIgnoredAndLogoutStillSucceeds() {
        // parseClaimsOrNull -> null for anything it cannot verify (unstubbed mock default)
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie("access_token", "expired.or.forged"));

        ResponseEntity<?> resp = ctrl.logout(req, new MockHttpServletResponse());

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
    }

    @Test
    void aRequestWithNoTokenAtAllStillLogsOutCleanly() {
        MockHttpServletResponse res = new MockHttpServletResponse();

        ResponseEntity<?> resp = ctrl.logout(new MockHttpServletRequest(), res);

        assertThat(resp.getStatusCode().value()).isEqualTo(200);
        assertThat(res.getHeaders("Set-Cookie")).hasSize(2);
    }

    @Test
    void bothCookiesAreExpired() {
        MockHttpServletResponse res = new MockHttpServletResponse();

        ctrl.logout(new MockHttpServletRequest(), res);

        // (MockHttpServletResponse re-serialises Set-Cookie, e.g. adds Expires, so match the parts that
        //  matter; the exact header text is pinned in AuthCookieFactoryTest.)
        List<String> headers = res.getHeaders("Set-Cookie");
        assertThat(headers).hasSize(2);
        assertThat(headers.get(0)).startsWith("access_token=;").contains("Path=/").contains("Max-Age=0").contains("HttpOnly");
        assertThat(headers.get(1)).startsWith("refresh_token=;").contains("Path=/api/auth/").contains("Max-Age=0").contains("HttpOnly");
    }

    @Test
    void expiredCookiesCarrySecureInASecureEnvironment() {
        ReflectionTestUtils.setField(cookies, "secure", true);
        MockHttpServletResponse res = new MockHttpServletResponse();

        ctrl.logout(new MockHttpServletRequest(), res);

        assertThat(res.getHeaders("Set-Cookie")).hasSize(2)
                .allSatisfy(h -> assertThat(h).contains("Secure"));
    }
}
