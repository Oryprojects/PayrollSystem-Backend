package com.ofps.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Hand-rolled RFC 6238 TOTP (no external library — see CLAUDE.md §8's "own the
 * contract" philosophy applied to crypto instead of an HRMS contract: this is a
 * small, auditable, dependency-free implementation). Pinned against the RFC's
 * own published test vectors so a subtle dynamic-truncation/counter-endianness
 * bug fails loudly here rather than silently always-failing (locks everyone out)
 * or always-passing (accepts any code) in production.
 */
class TotpServiceTest {

    private final TotpService totpService = new TotpService();

    // RFC 6238 Appendix B uses the ASCII secret "12345678901234567890" (20 bytes,
    // used directly as HMAC-SHA1 key bytes — NOT base32) and publishes 8-digit
    // truncated codes. This app uses 6 digits (CODE_DIGITS=6); since truncation is
    // `binary % 10^N`, the 6-digit code is exactly the last 6 digits of the
    // published 8-digit one (10^6 divides 10^8 evenly).
    private static final byte[] RFC_SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @ParameterizedTest(name = "T={0}s -> counter={1} -> {2}")
    @CsvSource({
        "59,          1,         287082",  // RFC 8-digit: 94287082
        "1111111109,  37037036,  081804",  // RFC 8-digit: 07081804
        "1111111111,  37037037,  050471",  // RFC 8-digit: 14050471
        "1234567890,  41152263,  005924",  // RFC 8-digit: 89005924
        "2000000000,  66666666,  279037",  // RFC 8-digit: 69279037
        "20000000000, 666666666, 353130",  // RFC 8-digit: 65353130
    })
    @DisplayName("matches RFC 6238 Appendix B published vectors (SHA1, last 6 digits)")
    void matchesRfc6238Vectors(long epochSeconds, long expectedCounter, String expectedCode) {
        long counter = epochSeconds / 30; // TIME_STEP_SECONDS
        assertThat(counter).isEqualTo(expectedCounter);
        assertThat(totpService.generateCode(RFC_SECRET, counter)).isEqualTo(expectedCode);
    }

    @Test
    @DisplayName("Base32 round-trips a random secret back to the same bytes")
    void base32RoundTrips() {
        String secret = totpService.generateSecret();
        assertThat(secret).matches("[A-Z2-7]+"); // RFC 4648 Base32 alphabet, no padding
        // decode(encode(x)) must equal the bytes generateCode was seeded with —
        // exercised indirectly below via verifyCode, which decodes internally.
        assertThat(TotpService.base32Decode(secret)).hasSize(20);
    }

    @Test
    @DisplayName("verifyCode accepts the code for the current time step")
    void verifyCodeAcceptsCurrentCode() {
        String secret = totpService.generateSecret();
        long counter = System.currentTimeMillis() / 1000L / 30L;
        String code = totpService.generateCode(TotpService.base32Decode(secret), counter);

        assertThat(totpService.verifyCode(secret, code)).isTrue();
    }

    @Test
    @DisplayName("verifyCode tolerates ±1 time step (clock drift) but not ±2")
    void verifyCodeToleratesOneStepDrift() {
        String secret = totpService.generateSecret();
        byte[] key = TotpService.base32Decode(secret);
        long counter = System.currentTimeMillis() / 1000L / 30L;

        assertThat(totpService.verifyCode(secret, totpService.generateCode(key, counter - 1))).isTrue();
        assertThat(totpService.verifyCode(secret, totpService.generateCode(key, counter + 1))).isTrue();
        assertThat(totpService.verifyCode(secret, totpService.generateCode(key, counter - 2))).isFalse();
        assertThat(totpService.verifyCode(secret, totpService.generateCode(key, counter + 2))).isFalse();
    }

    @Test
    @DisplayName("verifyCode rejects a wrong code")
    void verifyCodeRejectsWrongCode() {
        String secret = totpService.generateSecret();
        assertThat(totpService.verifyCode(secret, "000000")).isFalse();
    }

    @Test
    @DisplayName("verifyCode rejects malformed input without throwing")
    void verifyCodeRejectsMalformedInput() {
        String secret = totpService.generateSecret();
        assertThat(totpService.verifyCode(secret, null)).isFalse();
        assertThat(totpService.verifyCode(secret, "")).isFalse();
        assertThat(totpService.verifyCode(secret, "12345")).isFalse();   // too short
        assertThat(totpService.verifyCode(secret, "1234567")).isFalse(); // too long
        assertThat(totpService.verifyCode(secret, "abcdef")).isFalse();  // non-numeric
    }

    @Test
    @DisplayName("buildOtpAuthUri encodes issuer/label and carries the secret")
    void buildOtpAuthUriShapesCorrectly() {
        String uri = totpService.buildOtpAuthUri("jdoe@oryfolks.com", "ABCD2345");
        assertThat(uri).startsWith("otpauth://totp/OryFolks:jdoe%40oryfolks.com");
        assertThat(uri).contains("secret=ABCD2345");
        assertThat(uri).contains("issuer=OryFolks");
        assertThat(uri).contains("digits=6");
        assertThat(uri).contains("period=30");
    }
}
