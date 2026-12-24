package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.security.LoginRateLimiter;
import com.ofps.service.TwoFactorService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;
import java.util.Map;

/**
 * Self-service TOTP 2FA enrollment/management for the SIGNED-IN user. Falls
 * under the existing SecurityConfig rule for /api/employee/** (.authenticated())
 * — no SecurityConfig change needed for this controller. Resolves identity via
 * the User table directly (not Employee) since 2FA must work for every role,
 * and not every User has an Employee row.
 *
 * <p>The pre-auth login-time verification endpoint (POST /api/auth/2fa/verify-login)
 * lives in AuthController instead — it runs before a session exists, so it can't
 * sit behind isAuthenticated() here.
 */
@RestController
@RequestMapping("/api/employee/2fa")
@com.ofps.security.LeaverMayUse
@CrossOrigin(origins = { "http://localhost:5173", "http://localhost:5174", "http://127.0.0.1:5173", "http://127.0.0.1:5174" })
public class TwoFactorController {

    @Autowired private UserRepository userRepository;
    @Autowired private TwoFactorService twoFactorService;
    @Autowired private LoginRateLimiter loginRateLimiter;

    /** Master switch (TWO_FACTOR_ENABLED, default OFF on the server). While off, nobody can enrol or
     *  regenerate codes; /status says so, so the UI can hide the controls. Initialised to true so a
     *  hand-built controller (unit tests) keeps the old behaviour; Spring supplies the real value. */
    @org.springframework.beans.factory.annotation.Value("${app.twofa.enabled:false}")
    private boolean available = true;

    private static final String UNAVAILABLE = "Two-factor authentication is currently switched off.";

    private User resolveUser(Principal principal) {
        if (principal == null) return null;
        return userRepository.findByUsernameIgnoreCase(principal.getName())
                .or(() -> userRepository.findByEmailIgnoreCase(principal.getName()))
                .orElse(null);
    }

    private String clientIp(HttpServletRequest request) {
        return com.ofps.util.ClientIpUtil.getClientIp(request);
    }

    @GetMapping("/status")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<Map<String, Boolean>>> status(Principal principal) {
        User user = resolveUser(principal);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("User not found"));
        return ResponseEntity.ok(ApiResponse.ok(Map.of("enabled", user.isTwoFactorEnabled(), "available", available)));
    }

    @PostMapping("/setup")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> setup(Principal principal) {
        if (!available) return ResponseEntity.badRequest().body(ApiResponse.error(UNAVAILABLE));
        User user = resolveUser(principal);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("User not found"));
        if (user.isTwoFactorEnabled()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Two-factor authentication is already enabled"));
        }
        TwoFactorService.SetupResult result = twoFactorService.initiateSetup(user);
        return ResponseEntity.ok(ApiResponse.ok(Map.of(
                "secret", result.secret(),
                "otpauthUri", result.otpauthUri())));
    }

    @PostMapping("/confirm")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> confirm(@RequestBody Map<String, String> body, Principal principal) {
        if (!available) return ResponseEntity.badRequest().body(ApiResponse.error(UNAVAILABLE));
        User user = resolveUser(principal);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("User not found"));
        String code = body.get("code");
        try {
            List<String> backupCodes = twoFactorService.confirmSetup(user, code);
            return ResponseEntity.ok(ApiResponse.ok("Two-factor authentication enabled", Map.of("backupCodes", backupCodes)));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
    }

    @PostMapping("/disable")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> disable(@RequestBody Map<String, String> body, Principal principal,
                                                    HttpServletRequest request) {
        User user = resolveUser(principal);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("User not found"));

        String ip = clientIp(request);
        String rateLimitKey = "2fa-manage:" + user.getUsername();
        LoginRateLimiter.Attempt attempt = loginRateLimiter.tryAttempt(ip, rateLimitKey).orElse(null);
        if (attempt == null) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(ApiResponse.error("Too many attempts. Try again in a few minutes."));
        }
        try {
            twoFactorService.disable(user, body.get("password"));
            loginRateLimiter.recordSuccess(ip, rateLimitKey);
            return ResponseEntity.ok(ApiResponse.ok("Two-factor authentication disabled", null));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));   // the try stays counted
        } catch (RuntimeException e) {
            loginRateLimiter.release(attempt);
            throw e;
        }
    }

    @PostMapping("/backup-codes/regenerate")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<?>> regenerateBackupCodes(@RequestBody Map<String, String> body, Principal principal,
                                                                   HttpServletRequest request) {
        if (!available) return ResponseEntity.badRequest().body(ApiResponse.error(UNAVAILABLE));
        User user = resolveUser(principal);
        if (user == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error("User not found"));

        String ip = clientIp(request);
        String rateLimitKey = "2fa-manage:" + user.getUsername();
        LoginRateLimiter.Attempt attempt = loginRateLimiter.tryAttempt(ip, rateLimitKey).orElse(null);
        if (attempt == null) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(ApiResponse.error("Too many attempts. Try again in a few minutes."));
        }
        try {
            List<String> backupCodes = twoFactorService.regenerateBackupCodes(user, body.get("password"));
            loginRateLimiter.recordSuccess(ip, rateLimitKey);
            return ResponseEntity.ok(ApiResponse.ok(Map.of("backupCodes", backupCodes)));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));   // the try stays counted
        } catch (RuntimeException e) {
            loginRateLimiter.release(attempt);
            throw e;
        }
    }
}
