package com.ofps.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Arrays;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The encryption key is mandatory only while two-factor authentication is switched on
 * (TWO_FACTOR_ENABLED=true). While it is off, a missing or placeholder key must not stop the
 * server from starting — that was the production start-up failure this switch exists for.
 */
class TwoFactorSecretCipherTest {

    private static final String VALID_KEY = validKey();
    private static final String PLACEHOLDER = "CHANGE_ME_base64_32_byte_key";

    private static String validKey() {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) 7);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static TwoFactorSecretCipher cipher(boolean enabled, String key) {
        TwoFactorSecretCipher c = new TwoFactorSecretCipher();
        ReflectionTestUtils.setField(c, "enabled", enabled);
        ReflectionTestUtils.setField(c, "encodedKey", key);
        return c;
    }

    @Test
    @DisplayName("on + valid key: encrypts and decrypts")
    void onWithValidKeyRoundTrips() {
        TwoFactorSecretCipher c = cipher(true, VALID_KEY);
        c.init();
        String blob = c.encrypt("JBSWY3DPEHPK3PXP");
        assertThat(blob).isNotEqualTo("JBSWY3DPEHPK3PXP");
        assertThat(c.decrypt(blob)).isEqualTo("JBSWY3DPEHPK3PXP");
    }

    @Test
    @DisplayName("on + blank key: refuses to start, naming the setting")
    void onWithBlankKeyFailsFast() {
        assertThatThrownBy(() -> cipher(true, "").init())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TWO_FACTOR_ENCRYPTION_KEY");
    }

    @Test
    @DisplayName("on + placeholder key: refuses to start (Illegal base64 character)")
    void onWithPlaceholderKeyFailsFast() {
        assertThatThrownBy(() -> cipher(true, PLACEHOLDER).init())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("on + key of the wrong length: refuses to start")
    void onWithWrongLengthKeyFailsFast() {
        String sixteenBytes = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> cipher(true, sixteenBytes).init())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");
    }

    @Test
    @DisplayName("off + blank key: starts; encrypting says the feature is off")
    void offWithBlankKeyStarts() {
        TwoFactorSecretCipher c = cipher(false, "");
        c.init();
        assertThatThrownBy(() -> c.encrypt("x"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("switched off");
    }

    @Test
    @DisplayName("off + placeholder key: starts; decrypting says the feature is off")
    void offWithPlaceholderKeyStarts() {
        TwoFactorSecretCipher c = cipher(false, PLACEHOLDER);
        c.init();
        assertThatThrownBy(() -> c.decrypt("anything"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("switched off");
    }

    @Test
    @DisplayName("off + valid key: the key is still loaded, so switching back on needs no re-encryption")
    void offWithValidKeyStillLoadsIt() {
        TwoFactorSecretCipher c = cipher(false, VALID_KEY);
        c.init();
        assertThat(c.decrypt(c.encrypt("abc"))).isEqualTo("abc");
    }
}
