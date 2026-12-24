-- users.role is becoming a strict @Enumerated(EnumType.STRING) Role enum
-- (ADMIN/HR/MANAGER/EMPLOYEE, always uppercase). Every current write path
-- already stores uppercase (SystemRoleResolver, DataSeeder), but the dual-case
-- ROLE_HR/ROLE_hr defensive checks scattered through @PreAuthorize existed
-- because SOME rows have not always been uppercase historically. Normalize
-- before the strict enum mapping takes effect — Enum.valueOf(...) throws on a
-- casing mismatch instead of silently tolerating it the way the old
-- string-concatenation authority build did.
UPDATE users SET role = UPPER(role) WHERE role IS NOT NULL AND role <> UPPER(role);
