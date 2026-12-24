package com.ofps.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Builds the {@code Set-Cookie} header values for the session cookie in ONE place.
 *
 * <p>They used to be hand-concatenated in four spots in AuthController (login, 2FA
 * login, refresh, logout), none with {@code Secure}. {@code Secure} keeps the browser
 * from ever sending the session cookie over plain http. It is switched on per
 * environment ({@code app.auth.cookie-secure}, true in the prod profile) rather than
 * always, because a Secure cookie is dropped by browsers on a plain-http dev server.
 * The app also sends the token as a Bearer header, so a dropped cookie never breaks login.
 */
@Component
public class AuthCookieFactory {

    public static final String ACCESS_COOKIE = "access_token";

    @Value("${app.auth.cookie-secure:false}")
    private boolean secure = false;

    /** Cookie lifetime = token lifetime, so the cookie never outlives the JWT it carries. */
    @Value("${app.jwt.expiration:1800000}")
    private long jwtExpirationMs = 1_800_000L;

    /** Master switch (SESSION_EXPIRY_ENABLED, default OFF on the server); see JwtTokenProvider. Initialised
     *  to true so a hand-built factory (unit tests) keeps the old behaviour. */
    @Value("${app.session.expiry-enabled:true}")
    private boolean sessionExpiryEnabled = true;

    private long lifetimeMs() {
        return sessionExpiryEnabled ? jwtExpirationMs : JwtTokenProvider.NO_EXPIRY_LIFETIME_MS;
    }

    private String attributes(String path, long maxAgeSeconds) {
        return "; Path=" + path + "; Max-Age=" + maxAgeSeconds + "; HttpOnly; SameSite=Lax" + (secure ? "; Secure" : "");
    }

    /** The session cookie carrying a freshly issued access token. */
    public String accessTokenCookie(String jwt) {
        return ACCESS_COOKIE + "=" + jwt + attributes("/", lifetimeMs() / 1000);
    }

    /** Expires the session cookie. */
    public String expiredAccessTokenCookie() {
        return ACCESS_COOKIE + "=" + attributes("/", 0);
    }

    /** Expires the long-gone refresh_token cookie, which older sessions may still hold. */
    public String expiredLegacyRefreshCookie() {
        return "refresh_token=" + attributes("/api/auth/", 0);
    }
}
