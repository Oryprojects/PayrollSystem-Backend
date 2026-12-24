package com.ofps.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * The session token a request carries: the Authorization Bearer header when there is one, otherwise the httpOnly cookie.
 *
 * <p>A browser has ONE cookie for all its tabs, but each tab keeps its own token and sends it as the Bearer header. That is
 * what lets two tabs be signed in as two different accounts at once (the testers' need). The cookie belongs to whichever tab
 * signed in last, so it is read only when a request has no header. It is never tried after a header: a tab whose own token has
 * ended (signed out, revoked, expired) must be refused, not quietly run as the account another tab signed in with.
 *
 * <p>A {@code ?token=} query parameter used to be accepted as a third place, "for PDF download links". Nothing in the application,
 * its tests or its scripts used it, and a token in a URL is copied into the web server's access log, the browser history and the
 * Referer header of every page that link leads to, so it is no longer read.
 *
 * <p>Logout revokes only this token, so signing out in one tab leaves the others signed in.
 */
public final class RequestTokens {

    private RequestTokens() {}

    /** The tokens to try, in order: the Bearer header alone when the request has one, else the cookie. Empty when neither. */
    public static List<String> candidates(HttpServletRequest request) {
        String bearer = request.getHeader("Authorization");
        if (StringUtils.hasText(bearer) && bearer.startsWith("Bearer ")) {
            String value = bearer.substring(7);
            if (StringUtils.hasText(value)) return List.of(value);
        }
        if (request.getCookies() != null) {
            for (Cookie cookie : request.getCookies()) {
                if (AuthCookieFactory.ACCESS_COOKIE.equals(cookie.getName()) && StringUtils.hasText(cookie.getValue())) {
                    return List.of(cookie.getValue());
                }
            }
        }
        return List.of();
    }
}
