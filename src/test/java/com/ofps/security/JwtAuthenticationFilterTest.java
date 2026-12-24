package com.ofps.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * A database hiccup while loading the user for a VALID token must never look like an invalid session:
 * the frontend signs people out on any 401, which made active users "expire" mid-action.
 *
 * <p>Also pins how a token is accepted: it must be genuine and unexpired, must NOT have been revoked
 * (logout / password reset), a dead cookie must not hide a live Bearer token, and a valid token for a
 * disabled account must not authenticate.
 */
class JwtAuthenticationFilterTest {

    private final JwtTokenProvider tokens = mock(JwtTokenProvider.class);
    private final CustomUserDetailsService users = mock(CustomUserDetailsService.class);
    private final FilterChain chain = mock(FilterChain.class);
    private final TokenRevocationService revocations = new TokenRevocationService();
    private JwtAuthenticationFilter filter;

    private MockHttpServletRequest requestWithToken() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.addHeader("Authorization", "Bearer good.token.value");
        return req;
    }

    /** Claims as the provider would hand them back for a verified token. */
    private Claims claims(String subject, String jti, Date issuedAt) {
        return Jwts.claims().setSubject(subject).setId(jti).setIssuedAt(issuedAt);
    }

    private void wire() {
        filter = new JwtAuthenticationFilter();
        ReflectionTestUtils.setField(filter, "tokenProvider", tokens);
        ReflectionTestUtils.setField(filter, "customUserDetailsService", users);
        ReflectionTestUtils.setField(filter, "tokenRevocationService", revocations);
        ReflectionTestUtils.setField(filter, "userCacheMs", 0L);
        when(tokens.parseClaimsOrNull("good.token.value"))
                .thenReturn(claims("alice", "jti-alice-1", new Date(System.currentTimeMillis() - 60_000)));
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    private User alice() {
        return new User("alice", "x", List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE")));
    }

    @Test
    void oneDroppedConnectionIsRetriedAndTheRequestStaysAuthenticated() throws Exception {
        wire();
        when(users.loadUserByUsername("alice"))
                .thenThrow(new DataAccessResourceFailureException("connection closed"))
                .thenReturn(alice());
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(requestWithToken(), res, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        verify(chain).doFilter(any(), any());
        assertThat(res.getStatus()).isEqualTo(200);
    }

    @Test
    void aDatabaseOutageAnswers503NotA401() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenThrow(new DataAccessResourceFailureException("pool timeout"));
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(requestWithToken(), res, chain);

        assertThat(res.getStatus()).isEqualTo(503);
        verify(chain, never()).doFilter(any(), any());
    }

    @Test
    void aValidTokenForAMissingUserStaysUnauthenticated() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenThrow(new UsernameNotFoundException("gone"));
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(requestWithToken(), res, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(chain).doFilter(any(), any());   // the security chain then answers 401
    }

    @Test
    void aLoadedUserIsReusedWithinTheCacheWindowSoEachCallDoesNotHitTheDatabase() throws Exception {
        wire();
        ReflectionTestUtils.setField(filter, "userCacheMs", 30_000L);
        when(users.loadUserByUsername("alice")).thenReturn(alice());

        for (int i = 0; i < 5; i++) {
            SecurityContextHolder.clearContext();
            filter.doFilter(requestWithToken(), new MockHttpServletResponse(), chain);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        }

        verify(users, times(1)).loadUserByUsername("alice");
    }

    // ── Revocation (logout / password reset) ─────────────────────────────────

    @Test
    void aTokenRevokedByLogoutDoesNotAuthenticate() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenReturn(alice());
        revocations.revokeToken("jti-alice-1", new Date(System.currentTimeMillis() + 600_000));

        filter.doFilter(requestWithToken(), new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(chain).doFilter(any(), any());          // continues unauthenticated -> 401 downstream
        verify(users, never()).loadUserByUsername(anyString());   // never even loaded the user
    }

    @Test
    void aTokenIssuedBeforeAPasswordResetDoesNotAuthenticate() throws Exception {
        wire();                                         // the token was issued 60 s ago
        when(users.loadUserByUsername("alice")).thenReturn(alice());
        revocations.revokeAllForUser("alice");

        filter.doFilter(requestWithToken(), new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void aTokenIssuedAfterAPasswordResetStillWorks() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenReturn(alice());
        revocations.revokeAllForUser("alice");
        when(tokens.parseClaimsOrNull("good.token.value"))
                .thenReturn(claims("alice", "jti-alice-2", new Date(System.currentTimeMillis() + 5_000)));

        filter.doFilter(requestWithToken(), new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    // ── Ended on another instance ────────────────────────────────────────────

    @Test
    void aReadMayUseARecentLookButAWriteAsksTheSharedListNow() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenReturn(alice());
        TokenRevocationStore shared = mock(TokenRevocationStore.class);
        when(shared.find("jti-alice-1", "alice"))
                .thenReturn(new TokenRevocationStore.Ended(null, null))                                   // first look
                .thenReturn(new TokenRevocationStore.Ended(System.currentTimeMillis() + 600_000, null));  // logged out elsewhere
        ReflectionTestUtils.setField(filter, "tokenRevocationService",
                new TokenRevocationService(System::currentTimeMillis, shared, 60_000));

        MockHttpServletRequest read = requestWithToken();
        read.setMethod("GET");
        filter.doFilter(read, new MockHttpServletResponse(), chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();

        SecurityContextHolder.clearContext();
        filter.doFilter(read, new MockHttpServletResponse(), chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).as("second read, same window").isNotNull();
        verify(shared, times(1)).find("jti-alice-1", "alice");

        SecurityContextHolder.clearContext();
        MockHttpServletRequest write = requestWithToken();
        write.setMethod("POST");
        write.setRequestURI("/api/auth/refresh-session");     // above all, no new token for an ended one
        filter.doFilter(write, new MockHttpServletResponse(), chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    // ── Which token wins ─────────────────────────────────────────────────────

    @Test
    void aDeadCookieDoesNotHideALiveBearerToken() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenReturn(alice());
        MockHttpServletRequest req = requestWithToken();
        req.setCookies(new Cookie("access_token", "stale.cookie.value"));   // parseClaimsOrNull -> null (unstubbed)

        filter.doFilter(req, new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void aRevokedCookieDoesNotHideALiveBearerToken() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenReturn(alice());
        when(tokens.parseClaimsOrNull("old.cookie.value"))
                .thenReturn(claims("alice", "jti-old", new Date(System.currentTimeMillis() - 60_000)));
        revocations.revokeToken("jti-old", new Date(System.currentTimeMillis() + 600_000));
        MockHttpServletRequest req = requestWithToken();
        req.setCookies(new Cookie("access_token", "old.cookie.value"));

        filter.doFilter(req, new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void aTabIsItsOwnAccountEvenWhenTheCookieBelongsToAnotherTab() throws Exception {
        // The cookie is shared by every tab of a browser; each tab sends its own token as the Bearer header.
        wire();
        when(users.loadUserByUsername("alice")).thenReturn(alice());
        when(tokens.parseClaimsOrNull("bob.cookie.value"))
                .thenReturn(claims("bob", "jti-bob-1", new Date(System.currentTimeMillis() - 60_000)));
        MockHttpServletRequest req = requestWithToken();
        req.setCookies(new Cookie("access_token", "bob.cookie.value"));

        filter.doFilter(req, new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("alice");
    }

    @Test
    void aLiveCookieNeverStandsInForATabWhoseOwnTokenHasEnded() throws Exception {
        // Alice's tab signed out (her token is revoked) while Bob's sign-in, in another tab, left a live cookie. Her tab
        // must be refused, not quietly run as Bob.
        wire();
        when(users.loadUserByUsername("bob")).thenReturn(new User("bob", "x", List.of(new SimpleGrantedAuthority("ROLE_HR"))));
        when(tokens.parseClaimsOrNull("bob.cookie.value"))
                .thenReturn(claims("bob", "jti-bob-1", new Date(System.currentTimeMillis() - 60_000)));
        revocations.revokeToken("jti-alice-1", new Date(System.currentTimeMillis() + 600_000));
        MockHttpServletRequest req = requestWithToken();
        req.setCookies(new Cookie("access_token", "bob.cookie.value"));

        filter.doFilter(req, new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void aRequestWithOnlyACookieStillAuthenticates() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenReturn(alice());
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setCookies(new Cookie("access_token", "good.token.value"));

        filter.doFilter(req, new MockHttpServletResponse(), chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
    }

    @Test
    void noTokenAtAllIsSimplyUnauthenticated() throws Exception {
        wire();
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), chain);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(chain).doFilter(any(), any());
    }

    // ── Disabled accounts ────────────────────────────────────────────────────

    @Test
    void aValidTokenForADisabledAccountDoesNotAuthenticate() throws Exception {
        wire();
        when(users.loadUserByUsername("alice")).thenReturn(
                new User("alice", "x", false, true, true, true, List.of(new SimpleGrantedAuthority("ROLE_EMPLOYEE"))));
        MockHttpServletResponse res = new MockHttpServletResponse();

        filter.doFilter(requestWithToken(), res, chain);

        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(chain).doFilter(any(), any());
        assertThat(res.getStatus()).isEqualTo(200);   // the filter itself does not answer; the chain returns 401
    }
}
