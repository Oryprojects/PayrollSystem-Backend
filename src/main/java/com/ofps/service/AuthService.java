package com.ofps.service;

import com.ofps.dto.AuthResponse;
import com.ofps.dto.LoginRequest;
import com.ofps.model.User;
import com.ofps.repository.UserRepository;
import com.ofps.security.JwtTokenProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

        @Autowired
        private AuthenticationManager authenticationManager;

        @Autowired
        private UserRepository userRepository;

        @Autowired
        private JwtTokenProvider tokenProvider;

        @Autowired
        private com.ofps.repository.EmployeeRepository employeeRepository;

        @Autowired
        private com.ofps.repository.AllowedEmailRepository allowedEmailRepository;

        @Autowired
        private SystemRoleResolver systemRoleResolver;

        @Autowired
        private EmailService emailService;

        @Autowired
        private com.ofps.repository.TwoFactorChallengeRepository twoFactorChallengeRepository;

        /** Master switch for the login-time 2FA challenge. Defaults to ON; set env
         *  TWO_FACTOR_ENFORCED=false to let accounts that enabled 2FA log in with a
         *  password alone (e.g. a QA environment). Enrolment screens are unaffected. */
        @org.springframework.beans.factory.annotation.Value("${app.twofa.enforce-at-login:true}")
        private boolean twoFactorEnforced = true;

        /** Master switch for two-factor authentication as a whole (TWO_FACTOR_ENABLED, default
         *  OFF in the running server). When off, no login is ever challenged for a code, whatever
         *  an account enrolled before. Initialised to true so a hand-built service (unit tests)
         *  behaves as before; Spring replaces it with the configured value. */
        @org.springframework.beans.factory.annotation.Value("${app.twofa.enabled:false}")
        private boolean twoFactorAvailable = true;

        private static final java.security.SecureRandom SECURE_RANDOM = new java.security.SecureRandom();
        private static final java.time.Duration TWO_FACTOR_CHALLENGE_TTL = java.time.Duration.ofMinutes(5);

        /** Security notice AFTER a successful password change/reset. Best-effort:
         *  the change is already committed, so a mail outage must never surface as
         *  a failed password operation. */
        private void notifyPasswordChanged(String email, String context) {
                try {
                        emailService.sendPasswordChangedNotice(email, context);
                } catch (Exception e) {
                        System.err.println("[AuthService] password-changed notice failed for "
                                        + email + ": " + e.getMessage());
                }
        }

        public AuthResponse authenticateUser(LoginRequest loginRequest) {
                Authentication authentication = authenticationManager.authenticate(
                                new UsernamePasswordAuthenticationToken(
                                                loginRequest.getUsernameOrEmail(),
                                                loginRequest.getPassword()));

                SecurityContextHolder.getContext().setAuthentication(authentication);

                User user = userRepository.findByUsernameIgnoreCase(loginRequest.getUsernameOrEmail())
                                .or(() -> userRepository.findByEmailIgnoreCase(loginRequest.getUsernameOrEmail()))
                                .orElseThrow(() -> new UsernameNotFoundException("User not found"));

                // Migrate-on-login (CLAUDE.md §12): authenticate() above already verified the
                // raw password against user.getPassword() via the DelegatingPasswordEncoder
                // (SecurityConfig.passwordEncoder()), so reaching this line means the
                // password matched — whichever format it was stored in. upgradeEncoding(...)
                // reports true only for a non-Argon2 hash (bare-legacy or "{bcrypt}"), so this
                // re-hashes each account to Argon2id exactly once, the first time it logs in
                // after this change, and never touches already-upgraded rows.
                if (passwordEncoder.upgradeEncoding(user.getPassword())) {
                        user.setPassword(passwordEncoder.encode(loginRequest.getPassword()));
                        userRepository.save(user);
                }

                // Auto-sync Role from Employee Table. (employeeId/employeeName for the response
                // are resolved separately in issueSession() — this lookup exists only to drive
                // the role self-repair below.)
                com.ofps.model.Employee emp = employeeRepository.findByEmail(user.getEmail()).orElse(null);

                if (emp != null) {
                        // ── System accounts must NEVER have their roles overwritten ──
                        // These are seeded by DataSeeder and have fixed roles.
                        boolean isSystemAccount = SystemRoleResolver.isSystemAccount(user);

                        if (!isSystemAccount) {
                                // Heuristic role mapping (only for regular employees). One
                                // implementation, shared with account provisioning — see
                                // SystemRoleResolver for why it reads designation, not role.
                                com.ofps.model.Role systemRole = com.ofps.model.Role.valueOf(systemRoleResolver.resolve(emp));

                                // Update User Role if different (Self-Repair for non-system users)
                                if (user.getRole() != systemRole && user.getRole() != com.ofps.model.Role.ADMIN) {
                                        user.setRole(systemRole);
                                        userRepository.save(user);
                                }
                        }
                }

                // Password verified — but if 2FA is enabled, stop here. Do NOT mint a real
                // token yet; issue a short-lived, single-use, opaque challenge instead and
                // let AuthController's POST /2fa/verify-login complete the login once the
                // TOTP/backup code is proven. Deliberately withholds role/email/employeeId
                // from this response — nothing beyond the username is confirmed yet.
                // app.twofa.enforce-at-login=false skips this gate (test environments only).
                if (twoFactorAvailable && twoFactorEnforced && user.isTwoFactorEnabled()) {
                        String challengeToken = createTwoFactorChallenge(user);
                        AuthResponse pending = new AuthResponse(null, user.getUsername(), null, null, null, null, null);
                        pending.setTwoFactorRequired(true);
                        pending.setChallengeToken(challengeToken);
                        return pending;
                }

                return issueSession(user);
        }

        /** Mints a real access token and builds the full AuthResponse for a user whose
         *  identity is already fully verified (password, and 2FA if enabled). Shared by
         *  the direct-login path above and AuthController's POST /2fa/verify-login,
         *  which calls this after the TOTP/backup code checks out — kept as one method
         *  so the two paths can't drift apart (e.g. one forgetting mustChangePassword). */
        public AuthResponse issueSession(User user) {
                com.ofps.model.Employee emp = employeeRepository.findByEmail(user.getEmail()).orElse(null);
                String employeeId = emp != null ? emp.getEmployeeId() : null;
                String employeeName = emp != null ? emp.getName() : null;

                boolean leaver = com.ofps.security.LeaverAccess.applies(user, emp);
                String role = leaver ? "employee" : user.getRole().name().toLowerCase();
                String jwt = leaver
                                ? tokenProvider.generateToken(user.getUsername(), role, user.getEmail(), user.getId(), true)
                                : tokenProvider.generateToken(user.getUsername(), role, user.getEmail(), user.getId());

                AuthResponse resp = new AuthResponse(jwt, user.getUsername(), role,
                                user.getEmail(), user.getId(), employeeId, employeeName);
                // Fresher onboarding: still on the admin-issued temporary password →
                // the frontend prompts "change password / remind me later" post-login.
                resp.setMustChangePassword(user.isMustChangePassword());
                resp.setLeaver(leaver);
                return resp;
        }

        /** Random opaque token (not a JWT — see TwoFactorChallenge) proving "this caller
         *  just supplied the correct password for this user", valid for 5 minutes and
         *  single-use. 32 random bytes, URL/JSON-safe base64. */
        private String createTwoFactorChallenge(User user) {
                byte[] bytes = new byte[32];
                SECURE_RANDOM.nextBytes(bytes);
                String token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

                com.ofps.model.TwoFactorChallenge challenge = new com.ofps.model.TwoFactorChallenge();
                challenge.setUser(user);
                challenge.setToken(token);
                challenge.setExpiresAt(java.time.LocalDateTime.now().plus(TWO_FACTOR_CHALLENGE_TTL));
                twoFactorChallengeRepository.save(challenge);
                return token;
        }

        @Autowired
        private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

        public boolean isEmailWhitelisted(String email) {
                return allowedEmailRepository.findByEmailIgnoreCase(email)
                                .filter(allowed -> sameAddress(allowed.getEmail(), email))
                                .isPresent();
        }

        /**
         * Where a reset code for this sign-in goes. Someone who has left may no longer have the company mailbox, so theirs
         * goes to the personal e-mail on record, and only there: the old mailbox may be read by someone else by then.
         */
        public String codeAddressFor(String loginEmail) {
                return userRepository.findByEmailIgnoreCase(loginEmail)
                                .flatMap(this::leaverPersonalEmail)
                                .orElse(loginEmail);
        }

        private java.util.Optional<String> leaverPersonalEmail(User user) {
                if (user.getEmail() == null) return java.util.Optional.empty();
                return employeeRepository.findByEmail(user.getEmail())
                                .filter(emp -> com.ofps.security.LeaverAccess.applies(user, emp))
                                .map(com.ofps.model.Employee::getPersonalEmail)
                                .filter(address -> address != null && !address.isBlank());
        }

        /** The reset notice follows the code. Looking the address up must never undo or fail the reset itself. */
        private String noticeAddress(User user) {
                try {
                        return leaverPersonalEmail(user).orElse(user.getEmail());
                } catch (RuntimeException e) {
                        return user.getEmail();
                }
        }

        public boolean userExistsByEmail(String email) {
                return userRepository.findByEmailIgnoreCase(email)
                                .filter(user -> sameAddress(user.getEmail(), email))
                                .isPresent();
        }

        /**
         * Whether a typed address is the stored one: equal once surrounding spaces and the case of A-Z are set aside.
         * The database's case-blind search is wider than that. It compares upper case, so "admın" (a dotless i) finds
         * "admin"; a code asked for under such a look-alike was mailed to the look-alike, was counted apart from the real
         * address's codes, and reset the real account's password.
         */
        static boolean sameAddress(String stored, String typed) {
                return stored != null && typed != null && lowerAscii(stored.trim()).equals(lowerAscii(typed.trim()));
        }

        private static String lowerAscii(String s) {
                StringBuilder out = new StringBuilder(s.length());
                for (int i = 0; i < s.length(); i++) {
                        char c = s.charAt(i);
                        out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
                }
                return out.toString();
        }

        /** Ends sessions on logout / password reset. Initialised so a hand-built AuthService (unit
         *  tests) works; Spring replaces it with the shared singleton. */
        @Autowired
        private com.ofps.security.TokenRevocationService tokenRevocationService =
                        new com.ofps.security.TokenRevocationService();

        /** OTP-verified password reset (forgot-password flow) — caller must have validated the OTP. */
        public void resetPassword(String email, String newPassword) {
                User user = userRepository.findByEmailIgnoreCase(email)
                        .orElseThrow(() -> new RuntimeException("User not found"));
                user.setPassword(passwordEncoder.encode(newPassword));
                // They just chose their own password, so an admin-issued temporary one no longer applies.
                // Left set, the next login demanded ANOTHER change straight after this one.
                user.setMustChangePassword(false);
                userRepository.save(user);
                // Whoever might be holding a session on the old password — including the reason people
                // reset a password at all, an intruder — is signed out. Tokens issued from now on are fine.
                tokenRevocationService.revokeAllForUser(user.getUsername());
                notifyPasswordChanged(noticeAddress(user), "the \"Forgot Password\" reset flow");
        }

        /** Change the AUTHENTICATED user's password — identity comes from the JWT
         *  principal (username), never from a client-supplied email. Enforces the
         *  strong-password policy server-side and clears the first-login
         *  must-change flag (fresher onboarding). Ends EVERY sign-in the account has,
         *  the caller's own included: a caller who should stay signed in needs a new
         *  token afterwards (AuthController.changePassword hands one out). */
        public void changePasswordForPrincipal(String username, String currentPassword, String newPassword) {
                User user = userRepository.findByUsernameIgnoreCase(username)
                        .orElseThrow(() -> new RuntimeException("User not found"));
                if (!passwordEncoder.matches(currentPassword, user.getPassword())) {
                        throw new RuntimeException("Current password is incorrect");
                }
                validatePasswordStrength(newPassword);
                if (passwordEncoder.matches(newPassword, user.getPassword())) {
                        throw new RuntimeException("New password must be different from the current password");
                }
                user.setPassword(passwordEncoder.encode(newPassword));
                user.setMustChangePassword(false);
                userRepository.save(user);
                // Whoever else is signed in with the old password — a shared computer, a phone, someone who
                // learnt it — has to sign in again with the new one.
                tokenRevocationService.revokeAllForUser(user.getUsername());
                notifyPasswordChanged(user.getEmail(), "the signed-in \"Change Password\" form");
        }

        /** Strong-password policy (mirrors the frontend checklist — server is the
         *  authority): ≥8 chars with upper, lower, digit and special character. */
        public static void validatePasswordStrength(String password) {
                if (password == null || password.length() < 8) {
                        throw new RuntimeException("Password must be at least 8 characters long");
                }
                if (!password.matches(".*[A-Z].*")) {
                        throw new RuntimeException("Password must contain an uppercase letter");
                }
                if (!password.matches(".*[a-z].*")) {
                        throw new RuntimeException("Password must contain a lowercase letter");
                }
                if (!password.matches(".*[0-9].*")) {
                        throw new RuntimeException("Password must contain a digit");
                }
                if (!password.matches(".*[^A-Za-z0-9].*")) {
                        throw new RuntimeException("Password must contain a special character");
                }
        }

        @Autowired
        private com.ofps.repository.OtpTokenRepository otpTokenRepository;

        /** Window after OTP verification within which signup must complete. */
        private static final java.time.Duration SIGNUP_OTP_WINDOW = java.time.Duration.ofMinutes(15);

        public User registerUser(com.ofps.dto.RegisterRequest request) {
                // 0. Server-side input validation — never trust the client alone
                if (request.getUsername() == null || request.getUsername().isBlank()) {
                        throw new RuntimeException("Username is required");
                }
                if (request.getEmail() == null || !request.getEmail().matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
                        throw new RuntimeException("A valid email address is required");
                }
                // Same strength policy as reset-password and change-password. This used to be a
                // bare length >= 6 check, so a direct POST /signup could create an account with
                // a password the other two endpoints would have refused — the signup form's
                // own checklist was the only thing standing in the way.
                validatePasswordStrength(request.getPassword());

                // Normalize email to lowercase
                String normalizedEmail = request.getEmail().toLowerCase();

                // 1. Verify email is whitelisted
                if (!isEmailWhitelisted(normalizedEmail)) {
                        throw new RuntimeException("Email not authorized to register");
                }

                // 2. Server-enforced email verification: the latest OTP for this email must
                //    have been verified (consumed) recently. Without this, POST /signup could
                //    be called directly and skip email verification entirely.
                com.ofps.model.OtpToken latestOtp = otpTokenRepository
                                .findTopByEmailOrderByCreatedAtDesc(normalizedEmail).orElse(null);
                boolean otpVerifiedRecently = latestOtp != null
                                && latestOtp.isUsed()
                                && latestOtp.getCreatedAt().isAfter(
                                                java.time.LocalDateTime.now().minus(SIGNUP_OTP_WINDOW));
                if (!otpVerifiedRecently) {
                        throw new RuntimeException("Email not verified. Complete OTP verification before registering.");
                }

                // 3. Check if user already exists
                if (userRepository.findByEmailIgnoreCase(normalizedEmail).isPresent()) {
                        throw new RuntimeException("Email already registered.");
                }
                if (userRepository.findByUsernameIgnoreCase(request.getUsername()).isPresent()) {
                        throw new RuntimeException("Username already taken.");
                }

                // 4. Create User (verified — the OTP check above is the proof)
                User user = new User();
                user.setUsername(request.getUsername().trim());
                user.setEmail(normalizedEmail);
                user.setPassword(passwordEncoder.encode(request.getPassword()));
                user.setRole(com.ofps.model.Role.EMPLOYEE); // Default role
                user.setVerified(true);

                return userRepository.save(user);
        }

        public String fixEmployeeIds() {
                try {
                        java.util.List<com.ofps.model.Employee> employees = employeeRepository.findAll();
                        int fixedCount = 0;
                        StringBuilder log = new StringBuilder("ID Fix Report:\n");

                        for (com.ofps.model.Employee emp : employees) {
                                // Fix only a missing ID or a bare number; any other ID (OF-IT-CS-001, EMP-DEMO) is kept
                                if (emp.getEmployeeId() == null || emp.getEmployeeId().isEmpty()
                                                || emp.getEmployeeId().trim().matches("\\d+")) {
                                        String oldId = emp.getEmployeeId();
                                        String generatedId = "EMP" + String.format("%03d", emp.getId());
                                        emp.setEmployeeId(generatedId);
                                        employeeRepository.save(emp);
                                        fixedCount++;
                                        log.append("Fixed: ").append(emp.getName()).append(" (Old: ").append(oldId)
                                                        .append(" -> New: ").append(generatedId).append(")\n");
                                }
                        }

                        if (fixedCount == 0)
                                return "No IDs needed fixing. All look good.";
                        return "Fixed " + fixedCount + " employees.\n" + log.toString();
                } catch (Exception e) {
                        return "Error fixing IDs: " + e.getMessage();
                }
        }

        public String diagnoseEmployees() {
                try {
                        java.util.List<com.ofps.model.Employee> employees = employeeRepository.findAll();
                        StringBuilder report = new StringBuilder();
                        report.append("=== EMPLOYEE DIAGNOSTIC REPORT ===\n\n");
                        report.append("Total Employees: ").append(employees.size()).append("\n\n");

                        for (com.ofps.model.Employee emp : employees) {
                                report.append("---\n");
                                report.append("DB ID: ").append(emp.getId()).append("\n");
                                report.append("Employee ID: ")
                                                .append(emp.getEmployeeId() != null ? emp.getEmployeeId() : "NULL")
                                                .append("\n");
                                report.append("Name: ").append(emp.getName()).append("\n");
                                report.append("Email: ").append(emp.getEmail()).append("\n");
                                report.append("Status: ").append(emp.getStatus()).append("\n");
                                report.append("Salary: ").append(emp.getSalary()).append("\n");
                                report.append("\n");
                        }

                        return report.toString();
                } catch (Exception e) {
                        return "Error diagnosing employees: " + e.getMessage();
                }
        }
}
