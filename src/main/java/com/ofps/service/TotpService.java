package com.ofps.service;

import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * RFC 6238 TOTP (HMAC-SHA1, 6 digits, 30s step) implemented directly via
 * javax.crypto.Mac — no external TOTP/QR-code library. Base32 (RFC 4648) is
 * hand-rolled too since java.util.Base64 doesn't cover it and authenticator
 * apps (Google Authenticator, Authy, etc.) expect Base32 secrets.
 */
@Service
public class TotpService {

    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final int SECRET_BYTES = 20;   // 160 bits — standard TOTP secret size
    private static final int TIME_STEP_SECONDS = 30;
    private static final int CODE_DIGITS = 6;
    private static final int DRIFT_STEPS = 1;     // tolerate ±1 step (±30s) of clock drift

    private final SecureRandom random = new SecureRandom();

    public String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        random.nextBytes(bytes);
        return base32Encode(bytes);
    }

    /** otpauth:// URI for QR-code enrollment. Issuer/label are URL-encoded per the
     *  Google Authenticator Key URI Format spec (spaces as %20, not '+'). */
    public String buildOtpAuthUri(String email, String base32Secret) {
        String issuer = "OryFolks";
        String label = urlEncode(issuer) + ":" + urlEncode(email);
        return "otpauth://totp/" + label
            + "?secret=" + base32Secret
            + "&issuer=" + urlEncode(issuer)
            + "&digits=" + CODE_DIGITS
            + "&period=" + TIME_STEP_SECONDS
            + "&algorithm=SHA1";
    }

    private static String urlEncode(String s) {
        return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** True if `code` matches the current time-step or one of the ±1 adjacent
     *  steps (clock drift tolerance), for the given Base32 secret. */
    public boolean verifyCode(String base32Secret, String code) {
        if (code == null || !code.matches("\\d{" + CODE_DIGITS + "}")) return false;
        byte[] key = base32Decode(base32Secret);
        long currentStep = System.currentTimeMillis() / 1000L / TIME_STEP_SECONDS;
        for (int drift = -DRIFT_STEPS; drift <= DRIFT_STEPS; drift++) {
            if (generateCode(key, currentStep + drift).equals(code)) return true;
        }
        return false;
    }

    /** RFC 4226 HOTP core, applied to a TOTP time-step counter. Package-private
     *  (not private) so TotpServiceTest can pin it against RFC 6238 Appendix B's
     *  published vectors, which are counter-based, not wall-clock-based. */
    String generateCode(byte[] key, long counter) {
        byte[] counterBytes = new byte[8];
        for (int i = 7; i >= 0; i--) {
            counterBytes[i] = (byte) (counter & 0xff);
            counter >>= 8;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(counterBytes);

            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24)
                | ((hash[offset + 1] & 0xff) << 16)
                | ((hash[offset + 2] & 0xff) << 8)
                | (hash[offset + 3] & 0xff);

            int otp = binary % (int) Math.pow(10, CODE_DIGITS);
            return String.format(Locale.ROOT, "%0" + CODE_DIGITS + "d", otp);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to compute TOTP code", e);
        }
    }

    private static String base32Encode(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int bits = 0, value = 0;
        for (byte b : data) {
            value = (value << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                sb.append(BASE32_ALPHABET.charAt((value >>> (bits - 5)) & 0x1f));
                bits -= 5;
            }
        }
        if (bits > 0) {
            sb.append(BASE32_ALPHABET.charAt((value << (5 - bits)) & 0x1f));
        }
        return sb.toString();
    }

    /** Package-private for the same reason as generateCode above. */
    static byte[] base32Decode(String encoded) {
        String clean = encoded.trim().toUpperCase(Locale.ROOT).replace("=", "").replace(" ", "");
        int bits = 0, value = 0;
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (char c : clean.toCharArray()) {
            int idx = BASE32_ALPHABET.indexOf(c);
            if (idx < 0) continue; // ignore stray separators a user might paste
            value = (value << 5) | idx;
            bits += 5;
            if (bits >= 8) {
                out.write((value >>> (bits - 8)) & 0xff);
                bits -= 8;
            }
        }
        return out.toByteArray();
    }
}
