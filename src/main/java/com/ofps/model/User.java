package com.ofps.model;

import jakarta.persistence.*;
import lombok.Data;

@Entity
@Table(name = "users")
@Data
public class User {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false)
    private String username;

    @Column(unique = true, nullable = false)
    private String email;

    @Column(nullable = false)
    private String password;

    @Enumerated(EnumType.STRING)
    private Role role;

    private boolean isVerified = false;

    /** Admin-provisioned accounts get a temporary password; the first login must
     *  change it (fresher onboarding). Cleared on the first password change. */
    @Column(name = "must_change_password")
    private boolean mustChangePassword = false;

    @Column(name = "two_factor_enabled", nullable = false)
    private boolean twoFactorEnabled = false;

    /** AES-GCM encrypted + base64 (com.ofps.security.TwoFactorSecretCipher) — never plaintext. */
    @Column(name = "two_factor_secret")
    private String twoFactorSecret;
}
