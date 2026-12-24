package com.ofps.config;

import com.ofps.security.CustomUserDetailsService;
import com.ofps.security.JwtAuthenticationFilter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Autowired
    @SuppressWarnings("unused")  // Required by Spring Security internals
    private CustomUserDetailsService userDetailsService;

    @Autowired
    private JwtAuthenticationFilter jwtAuthenticationFilter;

    /** Dev origins (override in production via environment variable or prod properties) */
    @Value("${cors.allowed-origins:http://localhost:5173,http://localhost:5174,http://localhost:5175,http://127.0.0.1:5173,http://127.0.0.1:5174,http://127.0.0.1:5175}")
    private String corsAllowedOrigins;

    /** Production origin — shown in Settings UI */
    @Value("${cors.allowed-origins-prod:https://ofps.oryfolks.com,https://payrollsystem.oryfolks.com,https://oryfolks.com}")
    private String corsAllowedOriginsProd;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // UNAUTHENTICATED (expired/absent token) → 401, so the frontend's 401
                // interceptor can redirect to the login page (SEC-001). Without this,
                // Spring answered 403 for anonymous users and the SPA showed broken
                // pages instead of re-authenticating. Wrong-role stays 403.
                .exceptionHandling(e -> e.authenticationEntryPoint(
                        new org.springframework.security.web.authentication.HttpStatusEntryPoint(
                                org.springframework.http.HttpStatus.UNAUTHORIZED)))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                            "/api/auth/login", "/api/auth/register", "/api/auth/signup",
                            "/api/auth/check-email", "/api/auth/send-otp", "/api/auth/verify-otp",
                            "/api/auth/forgot-password", "/api/auth/verify-reset-code",
                            "/api/auth/reset-password",   // OTP recovery — pre-auth by nature
                            "/api/auth/2fa/verify-login", // completes a login that /login flagged
                                                           // twoFactorRequired — caller has only the
                                                           // opaque challengeToken, no session yet
                            "/api/auth/logout",           // logout must work even w/ expired token
                            "/api/auth/ping",             // liveness probe — must be public
                            "/api/settings/public")       // non-sensitive branding for all roles
                        .permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.OPTIONS, "/**").permitAll()
                        // Registration whitelist management — Admin-only (method-level
                        // @PreAuthorize agrees; without this URL rule the path fell through
                        // to default-deny and 403'd even administrators).
                        .requestMatchers("/api/auth/whitelist", "/api/auth/whitelist/**")
                        .hasAnyAuthority("ROLE_ADMIN")
                        // Sliding-session refresh (SEC-001) — any logged-in role, valid token
                        // required. Must be listed or the default-deny tail 403s it.
                        .requestMatchers("/api/auth/refresh-session").authenticated()
                        // Authenticated self-service password change (fresher onboarding uses
                        // this on first login). Without this rule, default-deny 403'd it.
                        .requestMatchers("/api/auth/change-password").authenticated()
                        .requestMatchers("/error").permitAll()
                        // Container/orchestrator probes — liveness/readiness must be public.
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // API docs (springdoc) — disabled entirely in the prod profile.
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // HR + Admin: payroll cycle endpoints (must be before the general /api/admin/** rule)
                        .requestMatchers(
                            "/api/admin/payroll/preflight",
                            "/api/admin/payroll/run-status",
                            "/api/admin/payroll/process",
                            "/api/admin/payroll/payslip-status",
                            "/api/admin/payroll/salary-comparison",
                            "/api/admin/payroll/anomalies",
                            "/api/admin/payroll/runs",
                            "/api/admin/payroll/calendar",
                            "/api/admin/payroll/bank-validate",
                            "/api/admin/payroll/bank-file/download",
                            "/api/admin/payroll/audit-log/**"
                        ).hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")
                        // (legacy /api/payroll-approval/** removed with PayrollApprovalController —
                        //  approvals/dispatch now run through the /api/v1/payroll/runs FSM endpoints)
                        // HR + Admin admin-subtrees (must precede the broad /api/admin/** ADMIN rule
                        // so HR is not shadowed out of reports, profile-approvals, and the import template)
                        .requestMatchers("/api/admin/reports/**").hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")
                        .requestMatchers("/api/admin/approvals/count", "/api/admin/approvals/profile-updates/**").hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")
                        .requestMatchers("/api/admin/payroll/import-template").hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")
                        // Admin-only: remaining admin endpoints (payroll-run approvals, dashboard, ai, settings-critical)
                        .requestMatchers("/api/admin/**").hasAnyAuthority("ROLE_ADMIN")

                        // Settings — reads: HR and MANAGER may VIEW (method-level tightens
                        // full-settings/audit/SMTP reads to Admin). MANAGER was missing here even
                        // though SettingsController's class-level @PreAuthorize and its GET root
                        // both explicitly allow MANAGER (CLAUDE.md §5) — the URL-level gate was
                        // silently vetoing every manager's GET /api/settings with a 403 before the
                        // controller was ever reached, which every logged-in session hits via
                        // CompanyDataContext.jsx's app-wide settings fetch. Fixed 2026-08-21.
                        .requestMatchers(HttpMethod.GET, "/api/settings/**")
                        .hasAnyAuthority("ROLE_HR", "ROLE_ADMIN", "ROLE_MANAGER")
                        // Settings — ALL writes are Admin-only. Settings is shared Admin(write)/HR(read-only);
                        // HR must get 403 on any mutation, including holidays/locations/salary-components/
                        // pt-slabs/lop-method, even via direct API call (REDESIGN role model).
                        .requestMatchers(HttpMethod.PUT,    "/api/settings/**").hasAnyAuthority("ROLE_ADMIN")
                        .requestMatchers(HttpMethod.POST,   "/api/settings/**").hasAnyAuthority("ROLE_ADMIN")
                        .requestMatchers(HttpMethod.DELETE, "/api/settings/**").hasAnyAuthority("ROLE_ADMIN")

                        // v1 payroll cycle API — coarse gate; method-level @PreAuthorize narrows each endpoint
                        .requestMatchers("/api/v1/**")
                        .hasAnyAuthority("ROLE_HR", "ROLE_MANAGER", "ROLE_ADMIN")

                        // HR + Admin endpoints
                        .requestMatchers("/api/hr/**").hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")
                        .requestMatchers("/api/email/**").hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")
                        // My Profile — employees may read THEIR OWN record; the method-level
                        // @PreAuthorize (isSelf or HR/ADMIN) is the real gate. Must precede the
                        // broad HR/Admin rule below, which otherwise 403s self-service reads.
                        .requestMatchers(HttpMethod.GET, "/api/employees/profile/**").authenticated()
                        // Self-service read (by numeric ID) & Manager self-edit (PUT /api/employees/{id}):
                        // Method-level @PreAuthorize (isSelf / isSelfById) enforces self-ownership for non-admins.
                        .requestMatchers(HttpMethod.GET, "/api/employees/*").authenticated()
                        .requestMatchers(HttpMethod.PUT, "/api/employees/*").authenticated()
                        // Employee master (/api/employees/template is permitted above; method-level narrows the rest)
                        .requestMatchers("/api/employees/**").hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")

                        // Attendance endpoints accessible to HR and Admin
                        .requestMatchers("/api/attendance/sync-period", "/api/attendance/approve", "/api/attendance/correct", "/api/attendance/unlock")
                        .hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")
                        // Attendance reads + record-scoped actions — authenticated (method-level narrows manager-scoped writes)
                        .requestMatchers("/api/attendance/**").authenticated()

                        // Manager endpoints
                        .requestMatchers("/api/manager/**").hasAnyAuthority("ROLE_MANAGER", "ROLE_ADMIN")
                        .requestMatchers("/api/probation-reviews", "/api/probation-reviews/**")
                        .hasAnyAuthority("ROLE_HR", "ROLE_MANAGER")
                        // the termination e-mail: preview for HR and Admin, wording for Admin (method-level)
                        .requestMatchers("/api/termination-email/**").hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")
                        // the wording of every automated e-mail (Settings -> E-mails): Admin only
                        .requestMatchers("/api/email-templates", "/api/email-templates/**").hasAnyAuthority("ROLE_ADMIN")

                        // Self-service + shared authenticated endpoints (method-level @PreAuthorize enforces ownership)
                        .requestMatchers("/api/employee/**").authenticated()
                        .requestMatchers("/api/tax-declaration/**").authenticated()
                        .requestMatchers("/api/notifications/**").authenticated()
                        .requestMatchers("/api/ai/**").authenticated()

                        // HR + Admin: attendance Excel template generator (AttendanceTemplateController).
                        // Needs an explicit allow-rule because /api/payroll/** otherwise falls to the
                        // default-deny below (where the deprecated PayrollController stub lives).
                        .requestMatchers(HttpMethod.GET, "/api/payroll/attendance-template")
                        .hasAnyAuthority("ROLE_HR", "ROLE_ADMIN")

                        // Default-deny: any path without an explicit rule above is rejected.
                        // /api/payroll/** (the deprecated PayrollController stub) intentionally falls here.
                        .anyRequest().denyAll())
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration authenticationConfiguration)
            throws Exception {
        return authenticationConfiguration.getAuthenticationManager();
    }

    /**
     * CLAUDE.md §12: Argon2id is the current best-practice; BCrypt(10) "worked" but
     * every existing stored hash in the DB is a bare, unprefixed BCrypt hash (created
     * before this change). A straight swap to Argon2PasswordEncoder would reject every
     * one of those on the next login. DelegatingPasswordEncoder solves this the
     * standard Spring Security way:
     *   - encode(...) always uses the "argon2" delegate — every NEW password (signup,
     *     reset, admin-set) is Argon2id from here on, stored as "{argon2}$argon2id$...".
     *   - matches(...) reads the "{id}" prefix to pick the right delegate for OLD rows.
     *   - setDefaultPasswordEncoderForMatches(bcrypt) handles the *no-prefix* legacy
     *     rows already in the DB (every hash created before this change) — without
     *     this, DelegatingPasswordEncoder can't verify them at all.
     * AuthService.authenticateUser() calls passwordEncoder.upgradeEncoding(...) after a
     * successful login and re-hashes to Argon2id in place — that's the actual
     * migration; this bean only makes both formats verifiable side by side.
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        Argon2PasswordEncoder argon2 = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
        BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder();

        Map<String, PasswordEncoder> encoders = new HashMap<>();
        encoders.put("argon2", argon2);
        encoders.put("bcrypt", bcrypt);

        DelegatingPasswordEncoder delegating = new DelegatingPasswordEncoder("argon2", encoders);
        delegating.setDefaultPasswordEncoderForMatches(bcrypt);
        return delegating;
    }

    @Bean
    public UrlBasedCorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();

        // Build allowed origins: dev from property + prod origins
        List<String> allOrigins = new java.util.ArrayList<>();
        if (corsAllowedOrigins != null && !corsAllowedOrigins.isBlank()) {
            allOrigins.addAll(Arrays.asList(corsAllowedOrigins.split(",")));
        }
        if (corsAllowedOriginsProd != null && !corsAllowedOriginsProd.isBlank()) {
            for (String prodOrigin : corsAllowedOriginsProd.split(",")) {
                String trimmed = prodOrigin.trim();
                if (!trimmed.isEmpty() && !allOrigins.contains(trimmed)) {
                    allOrigins.add(trimmed);
                }
            }
        }
        if (!allOrigins.isEmpty()) {
            configuration.setAllowedOrigins(allOrigins);
        }

        // Wildcard patterns are for local dev only (arbitrary Vite ports) — every real
        // prod origin is already named explicitly in cors.allowed-origins-prod above.
        // "https://*.oryfolks.com" used to sit here too, granting allowCredentials(true)
        // to ANY subdomain of oryfolks.com — not just this app's three named domains —
        // which is broader than this API needs (found 2026-09-08). Add a new prod
        // subdomain to cors.allowed-origins-prod, not back to a wildcard here.
        configuration.setAllowedOriginPatterns(Arrays.asList(
            "http://localhost:*",
            "http://127.0.0.1:*"
        ));
        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "DELETE", "OPTIONS", "PATCH", "HEAD"));
        configuration.setAllowedHeaders(Arrays.asList("*"));
        configuration.setExposedHeaders(Arrays.asList("Set-Cookie", "X-Roster-Count", "X-Roster-Generated", "X-Roster-Excluded", "Authorization"));
        configuration.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
