package com.ofps.dto;

import lombok.Data;

@Data
public class AuthResponse {
    private String accessToken;
    private String tokenType = "Bearer";
    private String username;
    private String role;
    private String email;
    private Long id;
    private String employeeId;
    private String name;
    /** True for admin-provisioned accounts still on their temporary password —
     *  the frontend must prompt a password change right after this login. */
    private boolean mustChangePassword = false;

    /** True when the password check passed but the account has 2FA enabled —
     *  accessToken is null in this case; the frontend must collect a TOTP/backup
     *  code and call POST /auth/2fa/verify-login with challengeToken before any
     *  real session exists. See AuthService.authenticateUser. */
    private boolean twoFactorRequired = false;
    private String challengeToken;

    /** Someone who has left: their sign-in is read-only (payslips and issued documents). */
    private boolean leaver = false;

    public AuthResponse(String accessToken, String username, String role, String email, Long id, String employeeId, String name) {
        this.accessToken = accessToken;
        this.username = username;
        this.role = role;
        this.email = email;
        this.id = id;
        this.employeeId = employeeId;
        this.name = name;
    }
}
