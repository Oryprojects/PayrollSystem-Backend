package com.ofps.service;

import com.ofps.model.TwoFactorBackupCode;
import com.ofps.model.User;
import com.ofps.repository.TwoFactorBackupCodeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.security.TwoFactorSecretCipher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * Orchestrates per-user TOTP 2FA: enrollment, confirmation, login verification
 * (TOTP or a one-time backup code), disable, and backup-code regeneration.
 * See CLAUDE.md §12 and docs/REDESIGN.md (auth flow) — the actual token issuance
 * for a completed login stays in AuthController/AuthService; this service only
 * answers "is this code valid for this user".
 */
@Service
public class TwoFactorService {

    private static final int BACKUP_CODE_COUNT = 10;
    // Excludes easily-confused characters (0/O, 1/I) — these are hand-copied by a human.
    private static final String BACKUP_CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    @Autowired private UserRepository userRepository;
    @Autowired private TwoFactorBackupCodeRepository backupCodeRepository;
    @Autowired private com.ofps.repository.TwoFactorChallengeRepository challengeRepository;
    @Autowired private TotpService totpService;
    @Autowired private TwoFactorSecretCipher cipher;
    @Autowired private PasswordEncoder passwordEncoder;

    private final SecureRandom random = new SecureRandom();

    public record SetupResult(String secret, String otpauthUri) {}

    /** Step 1: generate a new secret and stage it on the user (NOT yet enabled —
     *  confirmSetup() must verify a code against it first). Overwrites any
     *  previously-staged, never-confirmed secret from an abandoned attempt. */
    @Transactional
    public SetupResult initiateSetup(User user) {
        String secret = totpService.generateSecret();
        user.setTwoFactorSecret(cipher.encrypt(secret));
        userRepository.save(user);
        return new SetupResult(secret, totpService.buildOtpAuthUri(user.getEmail(), secret));
    }

    /** Step 2: prove the user's authenticator app actually has the secret from
     *  step 1, then flip 2FA on and issue backup codes (shown once, here). */
    @Transactional
    public List<String> confirmSetup(User user, String code) {
        String secret = decryptSecretOrThrow(user);
        if (!totpService.verifyCode(secret, code)) {
            throw new IllegalArgumentException("Invalid verification code");
        }
        user.setTwoFactorEnabled(true);
        userRepository.save(user);

        // Re-enable safety: a prior enrollment's codes must not silently remain
        // valid alongside (or instead of) the new batch.
        backupCodeRepository.deleteByUserId(user.getId());
        return issueBackupCodes(user);
    }

    /** Requires the current password — disabling 2FA is a security-lowering
     *  action, not something a bare session token should be able to do alone. */
    @Transactional
    public void disable(User user, String currentPassword) {
        requireCorrectPassword(user, currentPassword);
        user.setTwoFactorEnabled(false);
        user.setTwoFactorSecret(null);
        userRepository.save(user);
        backupCodeRepository.deleteByUserId(user.getId());
    }

    /**
     * Administrator-initiated reset for someone who has lost BOTH their authenticator app and
     * their backup codes (the self-service {@link #disable} needs a password they may still have,
     * but it also needs them to be signed in, which 2FA prevents). Puts the account back to the
     * state of someone who never enrolled:
     * <ul>
     *   <li>2FA is switched off and the stored secret is erased;</li>
     *   <li>their backup codes are deleted;</li>
     *   <li>any half-finished 2FA login ("challenge") is deleted — otherwise it would try to read
     *       the secret that no longer exists.</li>
     * </ul>
     * They can then sign in with their password and enrol again from scratch. This touches only
     * the 2FA data of THIS user; it never changes their password or any employee/payroll record.
     * The caller is responsible for authorising the admin, and for the audit entry, the notice
     * e-mail and ending the user's existing sessions.
     */
    @Transactional
    public void resetByAdmin(User user) {
        user.setTwoFactorEnabled(false);
        user.setTwoFactorSecret(null);
        userRepository.save(user);
        backupCodeRepository.deleteByUserId(user.getId());
        challengeRepository.deleteByUserId(user.getId());
    }

    @Transactional
    public List<String> regenerateBackupCodes(User user, String currentPassword) {
        requireCorrectPassword(user, currentPassword);
        if (!user.isTwoFactorEnabled()) {
            throw new IllegalStateException("Two-factor authentication is not enabled");
        }
        backupCodeRepository.deleteByUserId(user.getId());
        return issueBackupCodes(user);
    }

    /** Login-time check: a valid TOTP code, or an unused backup code (which is
     *  then consumed). Only ever called on a user with 2FA enabled. */
    @Transactional
    public boolean verifyLoginCode(User user, String code) {
        if (code == null || code.isBlank()) return false;

        String secret = decryptSecretOrThrow(user);
        if (totpService.verifyCode(secret, code)) return true;

        // Not a TOTP hit — try backup codes. Hashes are one-way, so this is a
        // scan; restrict to unused rows and stop at the first match (Argon2id
        // is deliberately slow — don't pay that cost on already-spent codes).
        List<TwoFactorBackupCode> unused = backupCodeRepository.findByUserIdAndUsedFalse(user.getId());
        for (TwoFactorBackupCode backupCode : unused) {
            if (passwordEncoder.matches(code.trim(), backupCode.getCodeHash())) {
                backupCode.setUsed(true);
                backupCode.setUsedAt(LocalDateTime.now());
                backupCodeRepository.save(backupCode);
                return true;
            }
        }
        return false;
    }

    private List<String> issueBackupCodes(User user) {
        List<String> plaintextCodes = new ArrayList<>(BACKUP_CODE_COUNT);
        for (int i = 0; i < BACKUP_CODE_COUNT; i++) {
            String plain = generateBackupCode();
            plaintextCodes.add(plain);

            TwoFactorBackupCode entity = new TwoFactorBackupCode();
            entity.setUser(user);
            entity.setCodeHash(passwordEncoder.encode(plain));
            backupCodeRepository.save(entity);
        }
        return plaintextCodes;
    }

    private String generateBackupCode() {
        StringBuilder sb = new StringBuilder(9);
        for (int i = 0; i < 8; i++) {
            if (i == 4) sb.append('-');
            sb.append(BACKUP_CODE_ALPHABET.charAt(random.nextInt(BACKUP_CODE_ALPHABET.length())));
        }
        return sb.toString();
    }

    private String decryptSecretOrThrow(User user) {
        String encrypted = user.getTwoFactorSecret();
        if (encrypted == null) {
            throw new IllegalStateException("No two-factor secret on file for this account");
        }
        return cipher.decrypt(encrypted);
    }

    private void requireCorrectPassword(User user, String currentPassword) {
        if (currentPassword == null || !passwordEncoder.matches(currentPassword, user.getPassword())) {
            throw new IllegalArgumentException("Current password is incorrect");
        }
    }
}
