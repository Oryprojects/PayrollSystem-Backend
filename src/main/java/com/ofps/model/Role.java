package com.ofps.model;

/**
 * The four system roles (CLAUDE.md §5). Stored on {@link User#role} as a plain
 * string via {@code @Enumerated(EnumType.STRING)} — the enum constant name IS
 * the stored value, always uppercase, which is what let
 * {@link com.ofps.security.CustomUserDetailsService} drop the "ROLE_" + raw
 * string concatenation that used to preserve whatever casing was in the DB
 * and forced every {@code @PreAuthorize} to defensively check both cases.
 */
public enum Role {
    ADMIN, HR, MANAGER, EMPLOYEE
}
