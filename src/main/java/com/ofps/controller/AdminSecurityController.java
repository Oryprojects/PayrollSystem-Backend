package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.security.LoginRateLimiter;
import com.ofps.security.TokenRevocationService;
import com.ofps.service.AuditLogService;
import com.ofps.service.EmailService;
import com.ofps.service.TwoFactorService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Account-recovery actions only an administrator may take.
 *
 * <p>Currently one: resetting another person's two-factor sign-in. Two-factor is optional and
 * self-service ({@code /api/employee/2fa/*}); its backup codes are the only way back in when the
 * authenticator app is lost. Someone who has lost BOTH is locked out, and until this existed the only
 * fix was editing the server. Resetting 2FA is the most security-sensitive thing an admin can do to
 * someone else's account (it removes a protection), so it is fenced:
 * <ul>
 *   <li>ADMIN only — enforced by the URL rule for {@code /api/admin/**} AND by this class's
 *       {@code @PreAuthorize}.</li>
 *   <li>The admin must re-enter THEIR OWN password. A stolen session alone is not enough, and wrong
 *       tries are rate-limited (5 per 15 minutes) like every other password check.</li>
 *   <li>An admin cannot use it on themselves. Otherwise anyone holding an admin's session could
 *       switch off that admin's own 2FA; the self-service Disable (which needs the password and an
 *       ordinary session) remains the route for that.</li>
 *   <li>It is audit-logged, the affected person is told by e-mail, and their existing sessions are
 *       ended.</li>
 * </ul>
 * It changes nothing but that one person's 2FA data (see {@link TwoFactorService#resetByAdmin}).
 */
@RestController
@RequestMapping("/api/admin/security")
@PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
public class AdminSecurityController {

    @Autowired private UserRepository userRepository;
    @Autowired private TwoFactorService twoFactorService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private EmailService emailService;
    @Autowired private AuditLogService auditLogService;

    // Initialised so a hand-built controller (unit tests) works; Spring replaces both with the singletons.
    @Autowired private LoginRateLimiter loginRateLimiter = new LoginRateLimiter();
    @Autowired private TokenRevocationService tokenRevocationService = new TokenRevocationService();

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    /**
     * Body: {@code {"account": "<email or username>", "adminPassword": "<the admin's own password>"}}.
     * Wrong password / not found / self / not enrolled all answer 4xx but never 401 — the front end
     * treats every 401 as "session expired" and signs the admin out.
     */
    @PostMapping("/two-factor/reset")
    public ResponseEntity<ApiResponse<?>> resetTwoFactor(@RequestBody Map<String, String> body,
                                                          Authentication authentication,
                                                          HttpServletRequest request) {
        String account = body == null ? null : body.get("account");
        String adminPassword = body == null ? null : body.get("adminPassword");
        if (blank(account)) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Enter the email or username of the account."));
        }
        if (blank(adminPassword)) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Enter your own password to confirm."));
        }

        // Identity is the authenticated principal — never anything in the request body.
        User admin = authentication == null || authentication.getName() == null ? null
                : userRepository.findByUsernameIgnoreCase(authentication.getName())
                        .or(() -> userRepository.findByEmailIgnoreCase(authentication.getName()))
                        .orElse(null);
        if (admin == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(ApiResponse.error("Not authenticated."));
        }

        String ip = request.getRemoteAddr();
        String rateKey = "2fa-reset:" + admin.getUsername();
        LoginRateLimiter.Attempt attempt = loginRateLimiter.tryAttempt(ip, rateKey).orElse(null);
        if (attempt == null) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(ApiResponse.error("Too many attempts. Try again in a few minutes."));
        }
        boolean passwordMatches;
        try {
            passwordMatches = passwordEncoder.matches(adminPassword, admin.getPassword());
        } catch (RuntimeException e) {
            loginRateLimiter.release(attempt);
            throw e;
        }
        if (!passwordMatches) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Your password is incorrect."));   // the try stays counted
        }
        loginRateLimiter.release(attempt);   // the right password is not a guess, whatever happens next

        String lookup = account.trim();
        User target = userRepository.findByEmailIgnoreCase(lookup)
                .or(() -> userRepository.findByUsernameIgnoreCase(lookup))
                .orElse(null);
        if (target == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(ApiResponse.error("No account found for \"" + lookup + "\"."));
        }
        if (target.getId() != null && target.getId().equals(admin.getId())) {
            return ResponseEntity.badRequest().body(ApiResponse.error(
                    "You cannot reset your own two-factor sign-in here. Use Disable under Security in your own profile."));
        }
        if (!target.isTwoFactorEnabled() && target.getTwoFactorSecret() == null) {
            return ResponseEntity.badRequest().body(ApiResponse.error(
                    "Two-factor sign-in is not turned on for " + target.getEmail() + ", so there is nothing to reset."));
        }

        twoFactorService.resetByAdmin(target);
        loginRateLimiter.recordSuccess(ip, rateKey);

        // Whoever might be holding a session on this account (the reason a device is "lost" can be
        // that someone else has it) is signed out; the person signs in again and re-enrols.
        tokenRevocationService.revokeAllForUser(target.getUsername());

        // The reset is done; none of these may undo or fail it.
        try {
            auditLogService.log(admin.getUsername(), "TWO_FACTOR_RESET", "SECURITY",
                    "Reset two-factor sign-in for " + target.getEmail() + " (" + target.getRole() + ")");
        } catch (RuntimeException e) {
            System.err.println("[AdminSecurityController] audit entry for 2FA reset failed: " + e);
        }
        try {
            emailService.sendTwoFactorResetNotice(target.getEmail(), admin.getUsername());
        } catch (RuntimeException e) {
            System.err.println("[AdminSecurityController] 2FA reset notice to " + target.getEmail() + " failed: " + e);
        }

        return ResponseEntity.ok(ApiResponse.ok(
                "Two-factor sign-in was reset for " + target.getEmail()
                        + ". They can now sign in with their password and turn it on again.",
                Map.of("account", target.getEmail())));
    }
}
