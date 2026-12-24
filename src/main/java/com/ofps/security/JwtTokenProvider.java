package com.ofps.security;

import io.jsonwebtoken.*;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import java.security.Key;
import java.util.Date;

@Component
public class JwtTokenProvider {

    @Value("${app.jwt.secret}")
    private String jwtSecret;

    // Access-token lifetime. Was wrongly bound to app.jwt.refresh-expiration (7 days),
    // so an idle session never expired (QA bug SEC-001). 30 minutes matches the
    // required inactivity window; ACTIVE sessions stay alive via the sliding
    // /api/auth/refresh-session call the frontend makes while the user is active.
    @Value("${app.jwt.expiration:1800000}")
    private long jwtExpirationInMs; // defaults to 30 minutes

    /** How long a token lasts while session expiry is switched off: a year, i.e. until the person signs out. */
    public static final long NO_EXPIRY_LIFETIME_MS = 365L * 24 * 60 * 60 * 1000;

    /** Master switch (SESSION_EXPIRY_ENABLED, default OFF on the server). Initialised to true so a
     *  hand-built provider (unit tests) keeps the 30-minute behaviour; Spring supplies the real value. */
    @Value("${app.session.expiry-enabled:true}")
    private boolean sessionExpiryEnabled = true;

    private Key key;

    /** Lifetime of a token issued now: the configured idle window, or a year when expiry is off. */
    public long sessionLifetimeMs() {
        return sessionExpiryEnabled ? jwtExpirationInMs : NO_EXPIRY_LIFETIME_MS;
    }

    @PostConstruct
    public void init() {
        // Pad or trim the secret to ensure it meets HS256 minimum (32 bytes)
        byte[] secretBytes = jwtSecret.getBytes();
        if (secretBytes.length < 32) {
            byte[] padded = new byte[32];
            System.arraycopy(secretBytes, 0, padded, 0, secretBytes.length);
            this.key = Keys.hmacShaKeyFor(padded);
        } else {
            this.key = Keys.hmacShaKeyFor(secretBytes);
        }
        System.out.println("[JwtTokenProvider] Initialized with configured secret (length=" + secretBytes.length + ")");
    }

    public String generateToken(String username, String role, String email, Long id) {
        return generateToken(username, role, email, id, false);
    }

    /** @param leaver the sign-in of someone who has left: the screens show the read-only view (the server enforces it) */
    public String generateToken(String username, String role, String email, Long id, boolean leaver) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + sessionLifetimeMs());

        return Jwts.builder()
                .setSubject(username)
                // jti: a unique id per token, so logout can revoke exactly this one
                // (TokenRevocationService). Without it a token could not be singled out.
                .setId(java.util.UUID.randomUUID().toString())
                .claim("role", role)
                .claim("email", email)
                .claim("id", id)
                .claim("leaver", leaver ? true : null)
                .setIssuedAt(now)
                .setExpiration(expiryDate)
                .signWith(key)
                .compact();
    }

    public String getUsernameFromJWT(String token) {
        Claims claims = Jwts.parserBuilder()
                .setSigningKey(key)
                .build()
                .parseClaimsJws(token)
                .getBody();

        return claims.getSubject();
    }

    /**
     * The verified claims of {@code token}, or {@code null} if it is malformed, tampered
     * with or expired. Silent on purpose: the filter tries several candidate tokens per
     * request (cookie, then Bearer header) and a stale one is normal, not an error.
     */
    public Claims parseClaimsOrNull(String token) {
        if (token == null || token.isBlank()) return null;
        try {
            Claims claims = Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(token).getBody();
            // Expiry switched back ON: a token minted while it was OFF (valid for a year) must stop
            // working, or switching the policy on would change nothing for people already signed in.
            if (sessionExpiryEnabled && claims.getIssuedAt() != null && claims.getExpiration() != null
                    && claims.getExpiration().getTime() - claims.getIssuedAt().getTime() > jwtExpirationInMs + 60_000L) {
                return null;
            }
            return claims;
        } catch (JwtException | IllegalArgumentException ex) {
            return null;
        }
    }

    public boolean validateToken(String authToken) {
        try {
            Jwts.parserBuilder().setSigningKey(key).build().parseClaimsJws(authToken);
            return true;
        } catch (JwtException | IllegalArgumentException ex) {
            System.err.println("[JwtTokenProvider] Invalid token: " + ex.getMessage());
        }
        return false;
    }
}
