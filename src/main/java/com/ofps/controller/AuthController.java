package com.ofps.controller;

import com.ofps.dto.AuthResponse;
import com.ofps.dto.LoginRequest;
import com.ofps.security.AuthCookieFactory;
import com.ofps.security.LoginRateLimiter;
import com.ofps.security.RequestTokens;
import com.ofps.security.TokenRevocationService;
import com.ofps.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@PreAuthorize("permitAll()")
@com.ofps.security.LeaverMayUse
public class AuthController {

    @Autowired
    private AuthService authService;

    @Autowired
    private com.ofps.repository.OtpTokenRepository otpTokenRepository;

    @Autowired
    private com.ofps.service.EmailService emailService;

    @Autowired
    private com.ofps.repository.AllowedEmailRepository allowedEmailRepository;

    @Autowired
    private com.ofps.repository.UserRepository userRepository;

    @Autowired
    private com.ofps.security.JwtTokenProvider tokenProvider;

    // Initialised so a hand-built controller (the unit tests do `new AuthController()`) still works.
    @Autowired
    private LoginRateLimiter loginRateLimiter = new LoginRateLimiter();

    @Autowired
    private com.ofps.service.TwoFactorService twoFactorService;

    @Autowired
    private com.ofps.repository.TwoFactorChallengeRepository twoFactorChallengeRepository;

    // Initialised so the controller also works when built by hand (the unit tests do
    // `new AuthController()`); Spring replaces both with the shared singletons.
    @Autowired
    private AuthCookieFactory cookieFactory = new AuthCookieFactory();

    @Autowired
    private TokenRevocationService tokenRevocationService = new TokenRevocationService();

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AuthController.class);

    @PostMapping("/login")
    public ResponseEntity<?> authenticateUser(@jakarta.validation.Valid @RequestBody LoginRequest loginRequest,
                                              HttpServletRequest request,
                                              HttpServletResponse httpResponse) {
        // QA bug found 2026-08-21 (Final Phase security review): login previously had
        // NO throttling at all — an unthrottled password-guessing surface against every
        // account. 5 attempts / 15 min / (IP + username), per CLAUDE.md §12.
        String ip = com.ofps.util.ClientIpUtil.getClientIp(request);
        String usernameOrEmail = resolveUsername(loginRequest.getUsernameOrEmail());
        // The try is counted BEFORE the password is looked at, so guesses sent at the
        // same instant cannot all get through.
        LoginRateLimiter.Attempt attempt = loginRateLimiter.tryAttempt(ip, usernameOrEmail).orElse(null);
        if (attempt == null) {
            return tooManyAttempts();
        }

        AuthResponse auth;
        try {
            auth = authService.authenticateUser(loginRequest);
        } catch (AuthenticationException e) {
            // A wrong password or unknown user (UsernameNotFoundException is an
            // AuthenticationException too): the try stays counted.
            throw e;
        } catch (RuntimeException e) {
            loginRateLimiter.release(attempt);   // something broke; not a wrong guess
            throw e;
        }

        if (auth.isTwoFactorRequired()) {
            // Password verified but this account requires a second factor — no session
            // yet. Hand back this one try, but deliberately do NOT call recordSuccess:
            // that clears the whole (ip+username) counter, and doing so on a bare correct
            // password would hand out a fresh 5-attempt TOTP-guessing budget on every
            // resubmission, defeating the point of rate-limiting the 2FA step at all
            // (see /2fa/verify-login below, which has its own independent bucket).
            // No cookie either — accessToken is null until 2FA completes.
            loginRateLimiter.release(attempt);
            return ResponseEntity.ok(auth);
        }
        loginRateLimiter.recordSuccess(ip, usernameOrEmail);

        // ── httpOnly access_token cookie (30 min = the inactivity window) ────
        httpResponse.addHeader("Set-Cookie", cookieFactory.accessTokenCookie(auth.getAccessToken()));

        // NOTE: no refresh_token cookie — there is no server-side refresh flow, and
        // the previous cookie wrongly duplicated the ACCESS token under that name.

        // Token still returned in body so existing localStorage code keeps working
        return ResponseEntity.ok(auth);
    }

    /**
     * Completes a login that POST /login flagged as twoFactorRequired. Identity comes
     * SOLELY from the challengeToken row's user — never from Authentication/Principal.
     * This endpoint is permitAll() and JwtAuthenticationFilter runs on every request
     * including this one, so a stale Bearer token from a different account could
     * otherwise ride along via the frontend's automatic Authorization header and be
     * mistaken for the caller's identity. Do not add an Authentication parameter here.
     */
    @PostMapping("/2fa/verify-login")
    public ResponseEntity<?> verifyTwoFactorLogin(@RequestBody java.util.Map<String, String> request,
                                                   HttpServletRequest httpRequest,
                                                   HttpServletResponse httpResponse) {
        String challengeToken = request.get("challengeToken");
        String code = request.get("code");
        if (challengeToken == null || code == null) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "challengeToken and code are required"));
        }

        com.ofps.model.TwoFactorChallenge challenge = twoFactorChallengeRepository.findByToken(challengeToken).orElse(null);
        if (challenge == null || challenge.isUsed() || challenge.getExpiresAt().isBefore(java.time.LocalDateTime.now())) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(java.util.Map.of("message", "This login attempt has expired. Please sign in again."));
        }

        com.ofps.model.User user = challenge.getUser();
        String ip = com.ofps.util.ClientIpUtil.getClientIp(httpRequest);
        // Own rate-limit bucket ("2fa:" prefix) — deliberately distinct from the
        // password bucket above, so it can't be reset by resubmitting a correct password.
        String rateLimitKey = "2fa:" + user.getUsername();
        LoginRateLimiter.Attempt attempt = loginRateLimiter.tryAttempt(ip, rateLimitKey).orElse(null);
        if (attempt == null) {
            return tooManyAttempts();
        }

        boolean codeAccepted;
        try {
            codeAccepted = twoFactorService.verifyLoginCode(user, code);
        } catch (RuntimeException e) {
            loginRateLimiter.release(attempt);
            throw e;
        }
        if (!codeAccepted) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(java.util.Map.of("message", "Invalid code"));
        }
        loginRateLimiter.recordSuccess(ip, rateLimitKey);

        challenge.setUsed(true);
        twoFactorChallengeRepository.save(challenge);

        AuthResponse auth = authService.issueSession(user);
        httpResponse.addHeader("Set-Cookie", cookieFactory.accessTokenCookie(auth.getAccessToken()));
        return ResponseEntity.ok(auth);
    }

    private ResponseEntity<?> tooManyAttempts() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", "900")
                .body(java.util.Map.of("message", "Too many failed attempts. Try again in a few minutes."));
    }

    private String resolveUsername(String usernameOrEmail) {
        if (usernameOrEmail == null || usernameOrEmail.isBlank()) return "";
        String trimmed = usernameOrEmail.trim();
        if (userRepository == null) return trimmed.toLowerCase();
        try {
            return userRepository.findByUsernameIgnoreCase(trimmed)
                    .or(() -> userRepository.findByEmailIgnoreCase(trimmed))
                    .map(com.ofps.model.User::getUsername)
                    .orElse(trimmed)
                    .toLowerCase();
        } catch (Exception e) {
            return trimmed.toLowerCase();
        }
    }

    @ExceptionHandler({ AuthenticationException.class,
                        org.springframework.security.core.userdetails.UsernameNotFoundException.class })
    public ResponseEntity<?> handleAuthFailure(Exception ex) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(java.util.Map.of("message", "Invalid username or password"));
    }

    /**
     * Sliding-session refresh (SEC-001). While the user is ACTIVE the frontend calls
     * this periodically to re-issue a fresh 30-minute token; an IDLE user makes no
     * calls, so the token lapses and the next request 401s → login page. Requires a
     * currently-valid token — an expired session cannot resurrect itself here.
     */
    @PostMapping("/refresh-session")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<?> refreshSession(org.springframework.security.core.Authentication authentication,
                                            HttpServletResponse httpResponse) {
        if (authentication == null || authentication.getName() == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(java.util.Map.of("message", "Not authenticated"));
        }
        com.ofps.model.User user = accountNamed(authentication.getName()).orElse(null);
        if (user == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(java.util.Map.of("message", "User not found"));
        }
        return ResponseEntity.ok(java.util.Map.of("accessToken", issueFreshToken(user, httpResponse)));
    }

    private java.util.Optional<com.ofps.model.User> accountNamed(String principal) {
        return userRepository.findByUsernameIgnoreCase(principal)
                .or(() -> userRepository.findByEmailIgnoreCase(principal));
    }

    /** A new access token for someone whose identity is already established: set as the cookie, and returned for the Bearer header. */
    private String issueFreshToken(com.ofps.model.User user, HttpServletResponse httpResponse) {
        String role = user.getRole() != null ? user.getRole().name().toLowerCase() : "employee";
        org.springframework.security.core.Authentication current =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        boolean leaver = current != null && current.getAuthorities().stream()
                .anyMatch(a -> com.ofps.security.LeaverAccess.AUTHORITY.equals(a.getAuthority()));
        String jwt = leaver ? tokenProvider.generateToken(user.getUsername(), role, user.getEmail(), user.getId(), true)
                : tokenProvider.generateToken(user.getUsername(), role, user.getEmail(), user.getId());
        httpResponse.addHeader("Set-Cookie", cookieFactory.accessTokenCookie(jwt));
        return jwt;
    }

    /**
     * Ends the session for real: the token this request carries (the Bearer header, or the cookie when
     * there is no header) is revoked server-side until its natural expiry, and the cookies are expired.
     * Only that token: another tab of the same browser holds its own sign-in and stays signed in.
     * Clearing the cookie alone only asked the browser to forget — a copied token kept
     * working for the rest of its 30 minutes. Public on purpose (an expired session must
     * still be able to log out); an invalid or already-dead token is simply ignored.
     */
    @PostMapping("/logout")
    public ResponseEntity<?> logout(HttpServletRequest request, HttpServletResponse httpResponse) {
        for (String token : RequestTokens.candidates(request)) {
            io.jsonwebtoken.Claims claims = tokenProvider.parseClaimsOrNull(token);
            if (claims != null) {
                tokenRevocationService.revokeToken(claims.getId(), claims.getExpiration());
            }
        }
        // Expire both cookies server-side
        httpResponse.addHeader("Set-Cookie", cookieFactory.expiredAccessTokenCookie());
        httpResponse.addHeader("Set-Cookie", cookieFactory.expiredLegacyRefreshCookie());
        return ResponseEntity.ok(java.util.Map.of("message", "Logged out successfully"));
    }

    @GetMapping("/check-email")
    public ResponseEntity<Boolean> checkEmail(@RequestParam String email) {
        return ResponseEntity.ok(authService.isEmailWhitelisted(email));
    }

    @GetMapping("/ping")
    public ResponseEntity<String> ping() {
        return ResponseEntity.ok("pong");
    }

    @PostMapping("/signup")
    public ResponseEntity<?> registerUser(@RequestBody com.ofps.dto.RegisterRequest registerRequest) {
        try {
            authService.registerUser(registerRequest);
            return ResponseEntity.ok("User registered successfully");
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(e.getMessage());
        }
    }

    /** Codes one address can be issued in any 24 hours. */
    @org.springframework.beans.factory.annotation.Value("${app.security.otp-codes-per-day:10}")
    private int otpCodesPerDay = 10;

    private final Object[] otpIssueLocks =
            java.util.stream.IntStream.range(0, 32).mapToObj(i -> new Object()).toArray();

    /** The day's codes for an address are used up. */
    private static final class DailyCodeLimit extends IllegalStateException {
        DailyCodeLimit() {
            super("Too many codes have been requested for this address today. Please try again tomorrow.");
        }
    }

    // ── Shared: generate a 6-digit secure OTP, persist it, and email it ────────
    // Both callers are public endpoints, so how often a code can be asked for is limited here, per address: one a
    // minute, and otpCodesPerDay in any 24 hours. A locked code shortens neither. Each new code is five more guesses:
    // while a locked one could be replaced at once, "ask, guess five times, ask again" went on without end.
    // Both limits are read from the stored codes, so they hold across restarts and across instances. The lock only
    // stops two requests on ONE instance reading the same figures; two instances can overshoot by one code.
    private void createAndEmailOtp(String email) {
        createAndEmailOtp(email, email.trim());
    }

    /** The code belongs to the sign-in ({@code email}); {@code address} is where it is sent. */
    private void createAndEmailOtp(String email, String address) {
        String key = email.trim().toLowerCase(java.util.Locale.ROOT);
        java.security.SecureRandom random = new java.security.SecureRandom();
        String otp = String.format("%06d", random.nextInt(1000000));

        synchronized (otpIssueLocks[Math.floorMod(key.hashCode(), otpIssueLocks.length)]) {
            java.time.LocalDateTime now = java.time.LocalDateTime.now();
            otpTokenRepository.findTopByEmailOrderByCreatedAtDesc(key)
                    .filter(prev -> !prev.isUsed() && prev.getCreatedAt().isAfter(now.minusSeconds(60)))
                    .ifPresent(prev -> {
                        throw new IllegalStateException("Please wait a minute before requesting another code.");
                    });
            if (otpTokenRepository.countByEmailAndCreatedAtAfter(key, now.minusHours(24)) >= otpCodesPerDay) {
                log.warn("No more codes for {}: the limit of {} in 24 hours is reached", key, otpCodesPerDay);
                throw new DailyCodeLimit();
            }

            com.ofps.model.OtpToken token = new com.ofps.model.OtpToken();
            token.setEmail(key);
            token.setOtp(otp);
            token.setCreatedAt(now);
            token.setExpiresAt(now.plusMinutes(10));
            token.setUsed(false);
            otpTokenRepository.save(token);
        }

        emailService.sendOtpEmail(address, otp);
    }

    /** Max wrong guesses tolerated per OTP before it is locked (429). */
    private static final int MAX_OTP_ATTEMPTS = 5;

    /** Outcome of an OTP check: ok (error==null), a 400 error, or a 429 lock. */
    private record OtpCheck(String error, boolean locked) {
        static OtpCheck ok()              { return new OtpCheck(null, false); }
        static OtpCheck invalid(String m) { return new OtpCheck(m, false); }
        static OtpCheck locked(String m)  { return new OtpCheck(m, true); }
        boolean valid()                   { return error == null; }
    }

    /** What the password-reset endpoints say for ANY code they will not accept: wrong, expired, already
     *  used, a locked code, no code ever requested, or no such account. One answer for all of them. */
    private static final String RESET_CODE_INVALID = "Invalid or expired code. Check it, or request a new one.";
    private static final String RESET_LOCKED = "Too many attempts. Please wait a few minutes, then request a new code.";

    private static String resetKey(String email) {
        return "reset:" + email.trim().toLowerCase();
    }

    /**
     * Checks a reset code for /verify-reset-code and /reset-password. Returns null when the code is
     * good, otherwise the response to send.
     *
     * <p>The point of this method is that a stranger must not be able to tell which emails have
     * accounts, so everything they can observe is decided WITHOUT reference to whether the account
     * exists:
     * <ul>
     *   <li><b>The lockout.</b> The 5th failed check from one address for one email answers 429, as
     *       does every check after it — for any email, real or invented, because it is counted per
     *       (IP, email) in {@link LoginRateLimiter} and not on the code itself. It used to be a
     *       counter on the stored code, so the 429 only ever happened for real accounts and
     *       revealed them.</li>
     *   <li><b>One message.</b> Wrong, expired, used, no code requested and no such account all say
     *       the same thing. A code that has hit its own per-code limit (which still guards against
     *       guessing spread over many addresses) is refused silently, as an ordinary invalid code.</li>
     *   <li>An email with no account never reaches the stored codes, so a reset call cannot consume
     *       the signup code of someone who is mid-registration.</li>
     * </ul>
     * A fresh forgot-password request clears the caller's count for that email (for every email,
     * so that is not observable either), so a person who locked themselves out can get a new code
     * and try again. What caps guessing is on the codes themselves: five tries each, one new code a
     * minute and a limited number a day (see {@link #createAndEmailOtp}).
     */
    private ResponseEntity<?> checkResetCode(HttpServletRequest http, String email, String otp, boolean consume) {
        String ip = com.ofps.util.ClientIpUtil.getClientIp(http);
        String key = resetKey(email);
        LoginRateLimiter.Attempt attempt = loginRateLimiter.tryAttempt(ip, key).orElse(null);
        if (attempt == null) {
            return resetLocked();
        }
        boolean accepted;
        try {
            accepted = authService.userExistsByEmail(email.trim())
                    && validateOtp(email.trim(), otp, consume).valid();
        } catch (RuntimeException e) {
            loginRateLimiter.release(attempt);
            throw e;
        }
        if (!accepted) {
            // The failure that fills the count says so at once (API-BUG-04).
            if (loginRateLimiter.isLocked(ip, key)) {
                return resetLocked();
            }
            return ResponseEntity.badRequest()
                    .body(java.util.Map.of("message", RESET_CODE_INVALID, "success", false));
        }
        loginRateLimiter.release(attempt);   // a good code is not a guess
        return null;
    }

    private static ResponseEntity<?> resetLocked() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(java.util.Map.of("message", RESET_LOCKED, "success", false));
    }

    // ── Shared: validate the latest OTP for an email ──────────────────────────
    // consume=false only CHECKS (reset-code page → advance to new-password page);
    // consume=true marks it used (the one-shot grant). Brute-force protection:
    // every comparison first takes one of the code's MAX_OTP_ATTEMPTS tries in the
    // database; with none left the code is LOCKED (even the correct value is refused)
    // until a NEW OTP is issued (see createAndEmailOtp for how soon). A correct
    // guess clears the counter. Expiry + single-use behaviour are unchanged.
    private OtpCheck validateOtp(String email, String otp, boolean consume) {
        java.util.Optional<com.ofps.model.OtpToken> tokenOpt =
                otpTokenRepository.findTopByEmailOrderByCreatedAtDesc(email.trim().toLowerCase());
        if (tokenOpt.isEmpty())                         return OtpCheck.invalid("No OTP generated for this email");
        com.ofps.model.OtpToken token = tokenOpt.get();
        if (token.isUsed())                             return OtpCheck.invalid("OTP has already been used");
        if (token.getExpiresAt().isBefore(java.time.LocalDateTime.now())) return OtpCheck.invalid("OTP has expired");
        // Take one of the code's tries BEFORE looking at the guess. Reading the counter, comparing and writing it
        // back let guesses sent at the same moment all read the same figure: many were compared, few were counted.
        int failedBefore = token.getFailedAttempts();
        if (otpTokenRepository.takeAttempt(token.getId(), MAX_OTP_ATTEMPTS) == 0)
            return OtpCheck.locked("Too many attempts, request a new code");

        // Constant-time comparison: String.equals bails out at the first differing character, which
        // leaks how many leading digits of a guess were right.
        boolean matches = java.security.MessageDigest.isEqual(
                token.getOtp().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                otp.trim().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (!matches) {
            if (failedBefore + 1 >= MAX_OTP_ATTEMPTS)
                return OtpCheck.locked("Too many attempts, request a new code");
            return OtpCheck.invalid("Invalid OTP");
        }

        // Correct code — clear the counter (the try just taken included); consume if this is the one-shot grant.
        token.setFailedAttempts(0);
        if (consume) token.setUsed(true);
        otpTokenRepository.save(token);
        return OtpCheck.ok();
    }

    /** FIX 3 — server-side password policy mirroring the frontend checklist.
     *  Returns null if OK, else the first failing rule's message. */
    private static String passwordRuleError(String pw) {
        // ONE policy for signup, reset and change-password (AuthService owns it). This copy
        // used to drift: it had no lowercase rule, so a reset accepted "PASSWORD1!" which
        // change-password and the form's checklist both refuse.
        try {
            AuthService.validatePasswordStrength(pw);
            return null;
        } catch (RuntimeException e) {
            return e.getMessage();
        }
    }

    /** Signup OTPs are only for addresses HR has whitelisted. The browser checks this first, but the
     *  endpoints are public — without a server-side check anyone could make this system email a
     *  verification code to ANY address. */
    private static final String NOT_WHITELISTED_MESSAGE = "This email is not authorized to register. Please contact HR.";

    private ResponseEntity<?> notWhitelistedResponse() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(java.util.Map.of("message", NOT_WHITELISTED_MESSAGE, "success", false));
    }

    /** Map an OtpCheck failure onto the right HTTP status (429 lock vs 400 invalid). */
    private static ResponseEntity<?> otpErrorResponse(OtpCheck check) {
        HttpStatus status = check.locked() ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status)
                .body(java.util.Map.of("message", check.error(), "success", false));
    }

    @PostMapping("/send-otp")
    public ResponseEntity<?> sendOtp(@RequestBody java.util.Map<String, String> request) {
        String email = request.get("email");
        if (email == null || email.trim().isEmpty()) {
            return ResponseEntity.badRequest().body("Email is required");
        }
        if (!authService.isEmailWhitelisted(email.trim())) {
            return notWhitelistedResponse();
        }

        try {
            createAndEmailOtp(email);
            return ResponseEntity.ok(java.util.Map.of("message", "OTP sent successfully", "success", true));
        } catch (DailyCodeLimit e) {          // nothing was sent, and waiting a minute will not help
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(java.util.Map.of("message", e.getMessage(), "success", false, "reason", "daily-limit"));
        } catch (IllegalStateException e) {   // rate-limited
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(java.util.Map.of("message", e.getMessage(), "success", false));
        } catch (Exception e) {
            return ResponseEntity.internalServerError().body("Error sending OTP: " + e.getMessage());
        }
    }

    // ── Forgot password: email an OTP if (and only if) the account exists ──────
    // Response is identical either way so the endpoint can't be used to enumerate accounts.
    @PostMapping("/forgot-password")
    public ResponseEntity<?> forgotPassword(@RequestBody java.util.Map<String, String> request,
                                            HttpServletRequest httpRequest) {
        String email = request.get("email");
        if (email == null || email.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "Email is required", "success", false));
        }
        // Asking for a new code gives THIS caller a fresh attempt count for this email (see
        // checkResetCode). Done for every email, real or not, so it cannot be observed.
        loginRateLimiter.recordSuccess(com.ofps.util.ClientIpUtil.getClientIp(httpRequest), resetKey(email));
        try {
            if (authService.userExistsByEmail(email.trim())) {
                try {
                    createAndEmailOtp(email.trim(), authService.codeAddressFor(email.trim()));
                } catch (IllegalStateException limited) {
                    // A code went out under a minute ago, or the day's codes are used up. Send nothing
                    // and answer EXACTLY like any other request. This used to be a 429 — but only for
                    // registered emails (an unknown email never reaches a limit), so asking twice told a
                    // stranger which addresses have accounts. The reset screen says that codes are
                    // limited, to everyone alike.
                } catch (org.springframework.mail.MailException mailEx) {
                    // FIX 2 — never leak email existence via an SMTP failure. The OTP
                    // row is already persisted (created before the send); swallow the
                    // mail error, log for ops, and fall through to the SAME generic 200
                    // that an unknown email returns. Known-fail / unknown / success are
                    // now indistinguishable to the client.
                    System.err.println("[AuthController] forgot-password mail send failed for "
                            + email.trim() + ": " + mailEx.getMessage());
                }
            }
            return ResponseEntity.ok(java.util.Map.of(
                    "message", "If this email is registered, a reset code has been sent.",
                    "success", true));
        } catch (Exception e) {
            // Log the detail for ops; never put exception text (SQL, hostnames, ...) in the response.
            System.err.println("[AuthController] forgot-password failed for " + email.trim() + ": " + e);
            return ResponseEntity.internalServerError().body(java.util.Map.of(
                    "message", "We could not process this request right now. Please try again shortly.",
                    "success", false));
        }
    }

    // ── Verify a reset code WITHOUT consuming it ───────────────────────────────
    // Used by the standalone code-entry page; the OTP is only consumed by
    // /reset-password when the new password is actually set.
    @PostMapping("/verify-reset-code")
    public ResponseEntity<?> verifyResetCode(@RequestBody java.util.Map<String, String> request,
                                             HttpServletRequest httpRequest) {
        String email = request.get("email");
        String otp = request.get("otp");
        if (email == null || email.trim().isEmpty() || otp == null || otp.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(java.util.Map.of(
                    "message", "Email and OTP are required", "success", false));
        }
        ResponseEntity<?> refused = checkResetCode(httpRequest, email, otp, false);  // check only — not consumed
        if (refused != null) {
            return refused;
        }
        return ResponseEntity.ok(java.util.Map.of("message", "Code verified", "success", true));
    }

    // ── Reset password: consumes a valid OTP and sets the new password ─────────
    @PostMapping("/reset-password")
    public ResponseEntity<?> resetPassword(@RequestBody java.util.Map<String, String> request,
                                           HttpServletRequest httpRequest) {
        String email = request.get("email");
        String otp = request.get("otp");
        String newPassword = request.get("newPassword");

        // Blank values count as missing (merged from main); the message is this branch's.
        if (email == null || email.trim().isEmpty() || otp == null || otp.trim().isEmpty()
                || newPassword == null) {
            return ResponseEntity.badRequest().body(java.util.Map.of(
                    "message", "email, otp and newPassword are required", "success", false));
        }
        // FIX 3 - full password policy (8+ chars, uppercase, number, symbol),
        // checked BEFORE the OTP so a weak password doesn't burn the code. A weak password also
        // tells a guesser nothing about the code, so it is not counted as a failed guess.
        String pwError = passwordRuleError(newPassword);
        if (pwError != null) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", pwError, "success", false));
        }
        ResponseEntity<?> refused = checkResetCode(httpRequest, email, otp, true);   // consume - one-shot grant
        if (refused != null) {
            return refused;
        }

        try {
            authService.resetPassword(email.trim(), newPassword);
            loginRateLimiter.recordSuccess(com.ofps.util.ClientIpUtil.getClientIp(httpRequest), resetKey(email));
            return ResponseEntity.ok(java.util.Map.of(
                    "message", "Password reset successfully. You can now sign in.", "success", true));
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", e.getMessage(), "success", false));
        }
    }

    @PostMapping("/verify-otp")
    public ResponseEntity<?> verifyOtp(@RequestBody java.util.Map<String, String> request) {
        String email = request.get("email");
        String otp = request.get("otp");

        if (email == null || email.trim().isEmpty() || otp == null || otp.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "Email and OTP are required", "success", false));
        }
        if (!authService.isEmailWhitelisted(email.trim())) {
            return notWhitelistedResponse();
        }

        OtpCheck check = validateOtp(email.trim(), otp, true);
        if (!check.valid()) {
            return otpErrorResponse(check);   // 429 if locked, else 400
        }

        return ResponseEntity.ok(java.util.Map.of("message", "OTP Verified Successfully", "success", true));
    }

    // ── Whitelist Management Endpoints ─────────────────────────────────────────

    @GetMapping("/whitelist")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<java.util.List<String>> getWhitelist() {
        java.util.List<String> emails = allowedEmailRepository.findAll()
                .stream()
                .map(com.ofps.model.AllowedEmail::getEmail)
                .collect(java.util.stream.Collectors.toList());
        return ResponseEntity.ok(emails);
    }

    @PostMapping("/whitelist")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> addToWhitelist(@RequestBody java.util.Map<String, String> request) {
        String email = request.get("email");
        if (email == null || email.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "Email is required"));
        }
        email = email.trim().toLowerCase();
        if (allowedEmailRepository.findByEmailIgnoreCase(email).isPresent()) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "Email already whitelisted"));
        }
        com.ofps.model.AllowedEmail allowed = new com.ofps.model.AllowedEmail();
        allowed.setEmail(email);
        allowedEmailRepository.save(allowed);
        return ResponseEntity.ok(java.util.Map.of("message", "Email added to whitelist"));
    }

    @DeleteMapping("/whitelist")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> removeFromWhitelist(@RequestParam String email) {
        java.util.Optional<com.ofps.model.AllowedEmail> existing = allowedEmailRepository.findByEmailIgnoreCase(email);
        if (existing.isEmpty()) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "Email not found in whitelist"));
        }
        allowedEmailRepository.delete(existing.get());
        return ResponseEntity.ok(java.util.Map.of("message", "Email removed from whitelist"));
    }

    @PostMapping("/change-password")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<?> changePassword(@RequestBody java.util.Map<String, String> request,
                                            org.springframework.security.core.Authentication auth,
                                            HttpServletResponse httpResponse) {
        String currentPassword = request.get("currentPassword");
        String newPassword = request.get("newPassword");

        if (currentPassword == null || newPassword == null) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "currentPassword and newPassword are required"));
        }
        // Full strength policy is enforced in AuthService.validatePasswordStrength;
        // this is only a fast pre-filter.
        if (newPassword.length() < 8) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "New password must be at least 8 characters"));
        }
        try {
            // Identity comes from the authenticated principal — a client-supplied
            // email is ignored (it allowed probing other accounts' passwords).
            authService.changePasswordForPrincipal(auth.getName(), currentPassword, newPassword);
        } catch (RuntimeException e) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", e.getMessage()));
        }
        // The change ended every sign-in this account had, this one included. The person who just chose the
        // password stays signed in here on a new token; everyone else has to sign in with the new password.
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("message", "Password changed successfully");
        try {
            accountNamed(auth.getName()).ifPresent(user -> body.put("accessToken", issueFreshToken(user, httpResponse)));
        } catch (RuntimeException e) {
            // The password IS changed, so the request must not report a failure. They will be asked to sign in again.
            log.warn("[AuthController] password changed, but no new token could be issued: {}", e.toString());
        }
        return ResponseEntity.ok(body);
    }

    @PostMapping("/whitelist/bulk")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<?> addBulkToWhitelist(@RequestBody java.util.Map<String, java.util.List<String>> request) {
        java.util.List<String> emails = request.get("emails");
        if (emails == null || emails.isEmpty()) {
            return ResponseEntity.badRequest().body(java.util.Map.of("message", "No emails provided"));
        }

        java.util.List<String> added = new java.util.ArrayList<>();
        java.util.List<String> duplicate = new java.util.ArrayList<>();

        for (String email : emails) {
            String cleanEmail = email.trim().toLowerCase();
            if (cleanEmail.isEmpty()) continue;
            
            if (allowedEmailRepository.findByEmailIgnoreCase(cleanEmail).isPresent()) {
                duplicate.add(cleanEmail);
            } else {
                com.ofps.model.AllowedEmail allowed = new com.ofps.model.AllowedEmail();
                allowed.setEmail(cleanEmail);
                allowedEmailRepository.save(allowed);
                added.add(cleanEmail);
            }
        }

        return ResponseEntity.ok(java.util.Map.of(
            "added", added.size(),
            "duplicate", duplicate.size(),
            "message", "Bulk insert successful"
        ));
    }
}
