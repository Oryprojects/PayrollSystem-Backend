package com.ofps.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AES-GCM encryption at rest for TOTP secrets (users.two_factor_secret). A leaked
 * secret is equivalent to a permanently-compromised second factor — unlike a
 * password, it can't be "just" re-hashed on next login, so this must be
 * reversible (not hashed like passwords/backup codes) and must not sit in the
 * DB in plaintext.
 *
 * <p>Key: {@code app.twofa.encryption-key} / {@code TWO_FACTOR_ENCRYPTION_KEY} env
 * var — NO hardcoded fallback. It is required (and checked at startup) only while
 * two-factor authentication is switched on ({@code TWO_FACTOR_ENABLED=true});
 * while it is off the server starts without it. Must be a
 * base64-encoded 32-byte value, e.g. `openssl rand -base64 32`. Decoded directly
 * rather than padded/truncated like JwtTokenProvider's HMAC-key trick — that's
 * fine for HMAC but not for an AES key.
 */
@Component
public class TwoFactorSecretCipher {

    private static final String TRANSFORM = "AES/GCM/NoPadding";
    private static final int GCM_TAG_BITS = 128;
    private static final int IV_BYTES = 12;

    private static final Logger log = LoggerFactory.getLogger(TwoFactorSecretCipher.class);

    /** Master switch (TWO_FACTOR_ENABLED). Initialised to true so a hand-built cipher (unit tests)
     *  keeps the strict behaviour; Spring replaces it with the configured value, default false. */
    @Value("${app.twofa.enabled:false}")
    private boolean enabled = true;

    @Value("${app.twofa.encryption-key:}")
    private String encodedKey;

    private SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    /**
     * Two-factor ON: the key must be present and valid, or the server refuses to start (a wrong key
     * would silently lock every enrolled account out). Two-factor OFF: the key is not needed, so a
     * missing or placeholder value must NOT stop the server from starting — a usable key is still
     * loaded if there is one. The key's value is never logged.
     */
    @PostConstruct
    public void init() {
        if (enabled) {
            this.key = decodeKey(encodedKey);
            return;
        }
        try {
            this.key = decodeKey(encodedKey);
        } catch (RuntimeException e) {
            this.key = null;
            log.warn("Two-factor authentication is switched off (TWO_FACTOR_ENABLED is not true); "
                    + "TWO_FACTOR_ENCRYPTION_KEY is not set to a usable value and is being ignored.");
        }
    }

    private static SecretKeySpec decodeKey(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            throw new IllegalStateException(
                "app.twofa.encryption-key (TWO_FACTOR_ENCRYPTION_KEY) is required when two-factor "
                    + "authentication is enabled. Generate one with: openssl rand -base64 32");
        }
        byte[] keyBytes = Base64.getDecoder().decode(encoded.trim());
        if (keyBytes.length != 32) {
            throw new IllegalStateException(
                "app.twofa.encryption-key must decode to exactly 32 bytes (256-bit AES key); got "
                    + keyBytes.length + ". Generate one with: openssl rand -base64 32");
        }
        return new SecretKeySpec(keyBytes, "AES");
    }

    private SecretKeySpec requireKey() {
        if (key == null) {
            throw new IllegalStateException(
                "Two-factor authentication is switched off on this server (TWO_FACTOR_ENABLED is not true)");
        }
        return key;
    }

    /** Encrypts plaintext with a fresh random IV, returns base64(iv || ciphertext+tag). */
    public String encrypt(String plaintext) {
        SecretKeySpec key = requireKey();
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

            byte[] combined = new byte[IV_BYTES + ciphertext.length];
            System.arraycopy(iv, 0, combined, 0, IV_BYTES);
            System.arraycopy(ciphertext, 0, combined, IV_BYTES, ciphertext.length);
            return Base64.getEncoder().encodeToString(combined);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to encrypt 2FA secret", e);
        }
    }

    /** Reverses encrypt(...): expects base64(iv || ciphertext+tag). */
    public String decrypt(String blob) {
        SecretKeySpec key = requireKey();
        try {
            byte[] combined = Base64.getDecoder().decode(blob);
            byte[] iv = new byte[IV_BYTES];
            byte[] ciphertext = new byte[combined.length - IV_BYTES];
            System.arraycopy(combined, 0, iv, 0, IV_BYTES);
            System.arraycopy(combined, IV_BYTES, ciphertext, 0, ciphertext.length);

            Cipher cipher = Cipher.getInstance(TRANSFORM);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(GCM_TAG_BITS, iv));
            byte[] plaintext = cipher.doFinal(ciphertext);
            return new String(plaintext, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to decrypt 2FA secret", e);
        }
    }
}
