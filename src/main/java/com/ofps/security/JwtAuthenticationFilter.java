package com.ofps.security;

import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    @Autowired
    private JwtTokenProvider tokenProvider;

    @Autowired
    private CustomUserDetailsService customUserDetailsService;

    /**
     * How long a loaded user is reused before the database is asked again. Every API call used to
     * cost one database round trip here — to Neon in another continent that is ~250 ms per call, and
     * a dashboard fires 6-10 calls at once. A role change or deactivation therefore takes effect within
     * this window (30 s by default; 0 disables the cache).
     */
    @Value("${app.security.user-cache-ms:30000}")
    private long userCacheMs;

    private final java.util.concurrent.ConcurrentHashMap<String, CachedUser> userCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private record CachedUser(UserDetails details, long loadedAtMs) {}

    /** Tokens revoked by logout / password reset (see {@link TokenRevocationService}). */
    @Autowired
    private TokenRevocationService tokenRevocationService;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String tokenUsername = usernameFromValidToken(request);

        if (tokenUsername != null) {
            try {
                UserDetails userDetails = loadUserWithOneRetry(tokenUsername);
                if (!userDetails.isEnabled()) {
                    // A valid token for an account that has since been switched off (e.g. the
                    // employee was removed). Not authenticated — the security chain answers 401.
                    logger.warn("Valid token for a disabled account — treating as unauthenticated: " + tokenUsername);
                } else {
                    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                            userDetails, null, userDetails.getAuthorities());
                    authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

                    SecurityContextHolder.getContext().setAuthentication(authentication);
                }
            } catch (UsernameNotFoundException ex) {
                // The token is valid but its user no longer exists — genuinely unauthenticated (401 downstream).
                logger.warn("Valid token for unknown user: " + ex.getMessage());
            } catch (Exception ex) {
                // The database (Neon over the network, pool exhausted, connection dropped) could not be
                // reached. That is NOT an invalid session: carrying on unauthenticated made the request 401,
                // and the frontend treats every 401 as "session expired" and signs the person out mid-work.
                // Answer 503 instead — the client keeps the session and simply retries.
                logger.error("Could not load user for a valid token — responding 503 instead of 401", ex);
                response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                response.setHeader("Retry-After", "2");
                response.setContentType("application/json");
                response.getWriter().write("{\"message\":\"Service temporarily unavailable. Please retry.\"}");
                return;
            }
        }

        filterChain.doFilter(request, response);
    }

    /** One quick retry absorbs a dropped/recycled pooled connection without bothering the user. */
    private UserDetails loadUserWithOneRetry(String username) {
        long now = System.currentTimeMillis();
        if (userCacheMs > 0) {
            CachedUser hit = userCache.get(username);
            if (hit != null && now - hit.loadedAtMs() < userCacheMs) return hit.details();
        }
        UserDetails loaded = loadUserFromDb(username);
        if (userCacheMs > 0) {
            if (userCache.size() > 5000) userCache.clear();   // hard bound; entries are tiny and short-lived
            userCache.put(username, new CachedUser(loaded, now));
        }
        return loaded;
    }

    private UserDetails loadUserFromDb(String username) {
        try {
            return customUserDetailsService.loadUserByUsername(username);
        } catch (UsernameNotFoundException e) {
            throw e;
        } catch (RuntimeException first) {
            try {
                Thread.sleep(250);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw first;
            }
            return customUserDetailsService.loadUserByUsername(username);
        }
    }

    /**
     * The username of the token on the request when it is genuine, unexpired AND not revoked — the Bearer
     * header, or the httpOnly cookie only when there is no header (see {@link RequestTokens}). A dead cookie
     * does not hide a live Bearer token, and a live cookie never stands in for an ended Bearer token, so a
     * tab is refused rather than run as another tab's account. A token revoked by logout / password reset
     * is refused.
     */
    private String usernameFromValidToken(HttpServletRequest request) {
        // A request that changes something (including refresh-session, which issues a new token) asks the
        // database whether the sign-in was ended on another instance; a read may use a few-seconds-old look.
        boolean askNow = !isReadOnly(request.getMethod());
        for (String candidate : RequestTokens.candidates(request)) {
            Claims claims = tokenProvider.parseClaimsOrNull(candidate);
            if (claims == null) continue;
            if (tokenRevocationService.isRevoked(claims.getId(), claims.getSubject(), claims.getIssuedAt(), askNow)) continue;
            return claims.getSubject();
        }
        return null;
    }

    private static boolean isReadOnly(String method) {
        return "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method) || "OPTIONS".equalsIgnoreCase(method);
    }
}
