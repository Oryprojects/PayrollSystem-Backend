package com.ofps.service;

import com.ofps.model.TwoFactorBackupCode;
import com.ofps.model.User;
import com.ofps.repository.TwoFactorBackupCodeRepository;
import com.ofps.repository.TwoFactorChallengeRepository;
import com.ofps.repository.UserRepository;
import com.ofps.security.TwoFactorSecretCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Orchestration-level tests for TwoFactorService: enrollment must stay OFF
 * until a real code is proven (confirmSetup), backup codes must be issued
 * exactly once and invalidated on re-enable/regenerate, and login verification
 * must never trust a stale code. See CLAUDE.md §12 / the 2026-08-31 2FA rollout.
 */
@ExtendWith(MockitoExtension.class)
class TwoFactorServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private TwoFactorBackupCodeRepository backupCodeRepository;
    @Mock private TwoFactorChallengeRepository challengeRepository;
    @Mock private TotpService totpService;
    @Mock private TwoFactorSecretCipher cipher;
    @Mock private PasswordEncoder passwordEncoder;

    @InjectMocks private TwoFactorService twoFactorService;

    private User user;

    @BeforeEach
    void setUp() {
        user = new User();
        user.setId(1L);
        user.setUsername("jdoe");
        user.setEmail("jdoe@oryfolks.com");
        user.setPassword("$hashed-password");
    }

    // ── initiateSetup ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("initiateSetup stages an encrypted secret but does NOT enable 2FA yet")
    void initiateSetupStagesWithoutEnabling() {
        when(totpService.generateSecret()).thenReturn("PLAINSECRET");
        when(cipher.encrypt("PLAINSECRET")).thenReturn("encrypted-blob");
        when(totpService.buildOtpAuthUri("jdoe@oryfolks.com", "PLAINSECRET")).thenReturn("otpauth://totp/x");

        TwoFactorService.SetupResult result = twoFactorService.initiateSetup(user);

        assertThat(result.secret()).isEqualTo("PLAINSECRET");
        assertThat(result.otpauthUri()).isEqualTo("otpauth://totp/x");
        assertThat(user.getTwoFactorSecret()).isEqualTo("encrypted-blob");
        assertThat(user.isTwoFactorEnabled()).isFalse();
        verify(userRepository).save(user);
    }

    // ── confirmSetup ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("confirmSetup with a correct code enables 2FA and issues 10 fresh backup codes")
    void confirmSetupCorrectCodeEnables() {
        user.setTwoFactorSecret("encrypted-blob");
        when(cipher.decrypt("encrypted-blob")).thenReturn("PLAINSECRET");
        when(totpService.verifyCode("PLAINSECRET", "123456")).thenReturn(true);
        when(passwordEncoder.encode(anyString())).thenReturn("$hashed-code");

        List<String> codes = twoFactorService.confirmSetup(user, "123456");

        assertThat(user.isTwoFactorEnabled()).isTrue();
        assertThat(codes).hasSize(10);
        assertThat(codes).allMatch(c -> c.matches("[A-Z2-9]{4}-[A-Z2-9]{4}"));
        assertThat(codes).doesNotHaveDuplicates();

        verify(backupCodeRepository).deleteByUserId(1L); // re-enable safety: leftovers cleared first
        verify(backupCodeRepository, times(10)).save(any(TwoFactorBackupCode.class));
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("confirmSetup with a wrong code does NOT enable 2FA or touch backup codes")
    void confirmSetupWrongCodeDoesNotEnable() {
        user.setTwoFactorSecret("encrypted-blob");
        when(cipher.decrypt("encrypted-blob")).thenReturn("PLAINSECRET");
        when(totpService.verifyCode("PLAINSECRET", "000000")).thenReturn(false);

        assertThatThrownBy(() -> twoFactorService.confirmSetup(user, "000000"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid verification code");

        assertThat(user.isTwoFactorEnabled()).isFalse();
        verify(backupCodeRepository, never()).deleteByUserId(anyLong());
        verify(backupCodeRepository, never()).save(any());
    }

    @Test
    @DisplayName("confirmSetup with no staged secret refuses rather than NPE-ing")
    void confirmSetupWithNoStagedSecretThrows() {
        user.setTwoFactorSecret(null);

        assertThatThrownBy(() -> twoFactorService.confirmSetup(user, "123456"))
                .isInstanceOf(IllegalStateException.class);
    }

    // ── disable ───────────────────────────────────────────────────────────────

    @Test
    @DisplayName("disable with the correct password clears the secret and all backup codes")
    void disableWithCorrectPasswordClearsState() {
        user.setTwoFactorEnabled(true);
        user.setTwoFactorSecret("encrypted-blob");
        when(passwordEncoder.matches("correct-pw", "$hashed-password")).thenReturn(true);

        twoFactorService.disable(user, "correct-pw");

        assertThat(user.isTwoFactorEnabled()).isFalse();
        assertThat(user.getTwoFactorSecret()).isNull();
        verify(backupCodeRepository).deleteByUserId(1L);
        verify(userRepository).save(user);
    }

    @Test
    @DisplayName("disable with the wrong password changes nothing")
    void disableWithWrongPasswordChangesNothing() {
        user.setTwoFactorEnabled(true);
        user.setTwoFactorSecret("encrypted-blob");
        when(passwordEncoder.matches("wrong-pw", "$hashed-password")).thenReturn(false);

        assertThatThrownBy(() -> twoFactorService.disable(user, "wrong-pw"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Current password is incorrect");

        assertThat(user.isTwoFactorEnabled()).isTrue();
        assertThat(user.getTwoFactorSecret()).isEqualTo("encrypted-blob");
        verify(backupCodeRepository, never()).deleteByUserId(anyLong());
    }

    // ── regenerateBackupCodes ─────────────────────────────────────────────────

    @Test
    @DisplayName("regenerateBackupCodes deletes the old set and issues 10 new ones")
    void regenerateBackupCodesReplacesOldSet() {
        user.setTwoFactorEnabled(true);
        when(passwordEncoder.matches("correct-pw", "$hashed-password")).thenReturn(true);
        when(passwordEncoder.encode(anyString())).thenReturn("$hashed-code");

        List<String> codes = twoFactorService.regenerateBackupCodes(user, "correct-pw");

        assertThat(codes).hasSize(10);
        verify(backupCodeRepository).deleteByUserId(1L);
        verify(backupCodeRepository, times(10)).save(any(TwoFactorBackupCode.class));
    }

    @Test
    @DisplayName("regenerateBackupCodes refuses when 2FA isn't even enabled")
    void regenerateBackupCodesRefusesWhenNotEnabled() {
        user.setTwoFactorEnabled(false);
        when(passwordEncoder.matches("correct-pw", "$hashed-password")).thenReturn(true);

        assertThatThrownBy(() -> twoFactorService.regenerateBackupCodes(user, "correct-pw"))
                .isInstanceOf(IllegalStateException.class);

        verify(backupCodeRepository, never()).deleteByUserId(anyLong());
    }

    // ── verifyLoginCode ───────────────────────────────────────────────────────

    @Test
    @DisplayName("verifyLoginCode accepts a valid TOTP code without touching backup codes")
    void verifyLoginCodeAcceptsTotp() {
        user.setTwoFactorSecret("encrypted-blob");
        when(cipher.decrypt("encrypted-blob")).thenReturn("PLAINSECRET");
        when(totpService.verifyCode("PLAINSECRET", "123456")).thenReturn(true);

        assertThat(twoFactorService.verifyLoginCode(user, "123456")).isTrue();
        verify(backupCodeRepository, never()).findByUserIdAndUsedFalse(anyLong());
    }

    @Test
    @DisplayName("verifyLoginCode falls back to an unused backup code and consumes it")
    void verifyLoginCodeAcceptsAndConsumesBackupCode() {
        user.setTwoFactorSecret("encrypted-blob");
        when(cipher.decrypt("encrypted-blob")).thenReturn("PLAINSECRET");
        when(totpService.verifyCode("PLAINSECRET", "ABCD-2345")).thenReturn(false);

        TwoFactorBackupCode stored = new TwoFactorBackupCode();
        stored.setUser(user);
        stored.setCodeHash("$hashed-backup-code");
        when(backupCodeRepository.findByUserIdAndUsedFalse(1L)).thenReturn(List.of(stored));
        when(passwordEncoder.matches("ABCD-2345", "$hashed-backup-code")).thenReturn(true);

        assertThat(twoFactorService.verifyLoginCode(user, "ABCD-2345")).isTrue();

        ArgumentCaptor<TwoFactorBackupCode> saved = ArgumentCaptor.forClass(TwoFactorBackupCode.class);
        verify(backupCodeRepository).save(saved.capture());
        assertThat(saved.getValue().isUsed()).isTrue();
        assertThat(saved.getValue().getUsedAt()).isNotNull();
    }

    @Test
    @DisplayName("verifyLoginCode rejects a code that matches neither TOTP nor any unused backup code")
    void verifyLoginCodeRejectsUnknownCode() {
        user.setTwoFactorSecret("encrypted-blob");
        when(cipher.decrypt("encrypted-blob")).thenReturn("PLAINSECRET");
        when(totpService.verifyCode(eq("PLAINSECRET"), anyString())).thenReturn(false);
        when(backupCodeRepository.findByUserIdAndUsedFalse(1L)).thenReturn(List.of());

        assertThat(twoFactorService.verifyLoginCode(user, "000000")).isFalse();
        verify(backupCodeRepository, never()).save(any());
    }

    @Test
    @DisplayName("verifyLoginCode only ever queries UNUSED backup codes (already-spent ones can't be replayed)")
    void verifyLoginCodeOnlyQueriesUnusedCodes() {
        user.setTwoFactorSecret("encrypted-blob");
        when(cipher.decrypt("encrypted-blob")).thenReturn("PLAINSECRET");
        when(totpService.verifyCode(eq("PLAINSECRET"), anyString())).thenReturn(false);
        when(backupCodeRepository.findByUserIdAndUsedFalse(1L)).thenReturn(List.of());

        twoFactorService.verifyLoginCode(user, "ABCD-2345");

        verify(backupCodeRepository).findByUserIdAndUsedFalse(1L);
    }

    // ── resetByAdmin (an administrator recovering a locked-out user) ───────────

    @Test
    @DisplayName("resetByAdmin puts the account back to 'never enrolled': off, no secret, no backup codes, no pending logins")
    void resetByAdminErasesTheTwoFactorData() {
        user.setTwoFactorEnabled(true);
        user.setTwoFactorSecret("encrypted-blob");

        twoFactorService.resetByAdmin(user);

        assertThat(user.isTwoFactorEnabled()).isFalse();
        assertThat(user.getTwoFactorSecret()).isNull();
        verify(userRepository).save(user);
        verify(backupCodeRepository).deleteByUserId(1L);
        verify(challengeRepository).deleteByUserId(1L);
    }

    @Test
    @DisplayName("resetByAdmin touches ONLY the 2FA data — the password and identity are untouched")
    void resetByAdminLeavesEverythingElseAlone() {
        user.setTwoFactorEnabled(true);
        user.setTwoFactorSecret("encrypted-blob");
        user.setMustChangePassword(true);

        twoFactorService.resetByAdmin(user);

        assertThat(user.getPassword()).isEqualTo("$hashed-password");
        assertThat(user.getUsername()).isEqualTo("jdoe");
        assertThat(user.getEmail()).isEqualTo("jdoe@oryfolks.com");
        assertThat(user.isMustChangePassword()).isTrue();
        // and it never needs the (now meaningless) encryption key, nor issues anything new
        verify(cipher, never()).decrypt(anyString());
        verify(passwordEncoder, never()).encode(anyString());
    }

    @Test
    @DisplayName("resetByAdmin is harmless on an account that is already off")
    void resetByAdminIsIdempotent() {
        twoFactorService.resetByAdmin(user);
        twoFactorService.resetByAdmin(user);

        assertThat(user.isTwoFactorEnabled()).isFalse();
        assertThat(user.getTwoFactorSecret()).isNull();
        verify(backupCodeRepository, times(2)).deleteByUserId(1L);
    }
}
