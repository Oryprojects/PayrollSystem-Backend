package com.ofps.security;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class RequestTokensTest {

    @Test
    @DisplayName("the Bearer header is the tab's own token and wins; the cookie (the last tab's) is read only without one")
    void bearerWinsAndTheCookieIsOnlyTheFallback() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setCookies(new Cookie(AuthCookieFactory.ACCESS_COOKIE, "cookie.jwt"));
        r.addHeader("Authorization", "Bearer header.jwt");
        assertThat(RequestTokens.candidates(r)).containsExactly("header.jwt");

        MockHttpServletRequest same = new MockHttpServletRequest();
        same.setCookies(new Cookie(AuthCookieFactory.ACCESS_COOKIE, "one.jwt"));
        same.addHeader("Authorization", "Bearer one.jwt");
        assertThat(RequestTokens.candidates(same)).containsExactly("one.jwt");

        MockHttpServletRequest cookieOnly = new MockHttpServletRequest();
        cookieOnly.setCookies(new Cookie(AuthCookieFactory.ACCESS_COOKIE, "cookie.jwt"));
        assertThat(RequestTokens.candidates(cookieOnly)).containsExactly("cookie.jwt");
    }

    @Test
    @DisplayName("a blank or non-Bearer Authorization header does not hide the cookie")
    void aUselessHeaderFallsBackToTheCookie() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setCookies(new Cookie(AuthCookieFactory.ACCESS_COOKIE, "cookie.jwt"));
        r.addHeader("Authorization", "Basic abc");
        assertThat(RequestTokens.candidates(r)).containsExactly("cookie.jwt");

        MockHttpServletRequest blank = new MockHttpServletRequest();
        blank.setCookies(new Cookie(AuthCookieFactory.ACCESS_COOKIE, "cookie.jwt"));
        blank.addHeader("Authorization", "Bearer ");
        assertThat(RequestTokens.candidates(blank)).containsExactly("cookie.jwt");
    }

    @Test
    @DisplayName("a token in the query string is never read: it would end up in access logs, history and Referer headers")
    void queryStringTokenIsIgnored() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setParameter("token", "leaky.jwt");

        assertThat(RequestTokens.candidates(r)).isEmpty();

        r.addHeader("Authorization", "Bearer header.jwt");
        assertThat(RequestTokens.candidates(r)).containsExactly("header.jwt");
    }

    @Test
    @DisplayName("a blank cookie, a non-Bearer scheme and a blank Bearer value give nothing")
    void blanksGiveNothing() {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setCookies(new Cookie(AuthCookieFactory.ACCESS_COOKIE, ""));
        r.addHeader("Authorization", "Basic abc");
        assertThat(RequestTokens.candidates(r)).isEmpty();

        MockHttpServletRequest blankBearer = new MockHttpServletRequest();
        blankBearer.addHeader("Authorization", "Bearer ");
        assertThat(RequestTokens.candidates(blankBearer)).isEmpty();
    }
}
