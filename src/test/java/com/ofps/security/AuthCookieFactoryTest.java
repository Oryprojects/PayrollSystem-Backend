package com.ofps.security;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/** The session cookie is built in one place; "Secure" is switched on per environment. */
class AuthCookieFactoryTest {

    private AuthCookieFactory factory(boolean secure, long expirationMs) {
        AuthCookieFactory f = new AuthCookieFactory();
        ReflectionTestUtils.setField(f, "secure", secure);
        ReflectionTestUtils.setField(f, "jwtExpirationMs", expirationMs);
        return f;
    }

    @Test
    void sessionCookieIsHttpOnlyLaxAndLastsAsLongAsTheToken() {
        String cookie = factory(false, 1_800_000L).accessTokenCookie("a.b.c");

        assertThat(cookie).isEqualTo("access_token=a.b.c; Path=/; Max-Age=1800; HttpOnly; SameSite=Lax");
    }

    @Test
    void cookieLifetimeFollowsTheConfiguredTokenLifetime() {
        assertThat(factory(false, 900_000L).accessTokenCookie("t")).contains("Max-Age=900;");
    }

    @Test
    void secureEnvironmentsAddTheSecureAttribute() {
        AuthCookieFactory f = factory(true, 1_800_000L);

        assertThat(f.accessTokenCookie("a.b.c")).endsWith("; Secure");
        assertThat(f.expiredAccessTokenCookie()).endsWith("; Secure");
        assertThat(f.expiredLegacyRefreshCookie()).endsWith("; Secure");
    }

    @Test
    void insecureDevEnvironmentsNeverAddIt() {
        AuthCookieFactory f = factory(false, 1_800_000L);

        assertThat(f.accessTokenCookie("a.b.c")).doesNotContain("Secure");
        assertThat(f.expiredAccessTokenCookie()).doesNotContain("Secure");
    }

    @Test
    void expiredCookiesHaveNoValueAndZeroLifetime() {
        AuthCookieFactory f = factory(false, 1_800_000L);

        assertThat(f.expiredAccessTokenCookie())
                .isEqualTo("access_token=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax");
        assertThat(f.expiredLegacyRefreshCookie())
                .isEqualTo("refresh_token=; Path=/api/auth/; Max-Age=0; HttpOnly; SameSite=Lax");
    }

    @Test
    void aHandBuiltFactoryUsesTheProductionDefaults() {
        // The controller's unit tests construct AuthController by hand; this is what they get.
        assertThat(new AuthCookieFactory().accessTokenCookie("t"))
                .isEqualTo("access_token=t; Path=/; Max-Age=1800; HttpOnly; SameSite=Lax");
    }
}
