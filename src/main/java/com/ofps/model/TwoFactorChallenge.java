package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/** Opaque, single-use, short-lived pending-login state issued after a correct
 *  password when the account has 2FA enabled. Deliberately NOT a JWT — mirrors
 *  OtpToken (email OTP) rather than adding a claim-based distinction to the
 *  shared JwtAuthenticationFilter. See AuthController's POST /2fa/verify-login. */
@Entity
@Table(name = "two_factor_challenges")
@Data
public class TwoFactorChallenge {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(nullable = false, unique = true)
    private String token;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(nullable = false)
    private boolean used = false;

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
    }
}
