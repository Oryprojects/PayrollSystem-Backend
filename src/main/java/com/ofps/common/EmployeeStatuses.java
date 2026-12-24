package com.ofps.common;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Employee.status is free text (see the Status dropdown in EditEmployeeModal.jsx:
 * Active, Probation, Notice Period, On Leave, Terminated, Absconded, Deceased),
 * not an enum. Every attendance-sync entry point used to filter strictly on the
 * literal "Active" status, which silently excluded Probation/Notice-Period/On-Leave
 * employees from the active headcount even though they are still employed and
 * still expected to appear in attendance uploads (QA bug RUN-009 — a probationary
 * employee missing from an uploaded sheet was never flagged, because the
 * completeness guard only ever compared against "Active" employees).
 */
public final class EmployeeStatuses {
    private EmployeeStatuses() {}

    public static final List<String> CURRENTLY_EMPLOYED =
            List.of("Active", "Probation", "Notice Period", "On Leave");

    /** Statuses that mean the person has LEFT. Somebody in one of these no longer has a login
     *  (see {@code CustomUserDetailsService}). Deliberately explicit rather than "anything not in
     *  {@link #CURRENTLY_EMPLOYED}", so an unrecognised or missing status can never lock anyone out. */
    public static final List<String> EXITED = List.of("Terminated", "Absconded", "Deceased");

    /** True when {@code status} is one of {@link #EXITED}, ignoring case and surrounding spaces. */
    public static boolean isExited(String status) {
        if (status == null) return false;
        String s = status.trim();
        for (String exited : EXITED) if (exited.equalsIgnoreCase(s)) return true;
        return false;
    }

    /** Employment types: how someone is engaged. NOT a status — an Intern is still Active. */
    public static final List<String> EMPLOYMENT_TYPES =
            List.of("Full-Time", "Part-Time", "Contract", "Intern", "Consultant");

    /**
     * The canonical employment type when {@code raw} is one (case-insensitive, "Full Time" accepted), else null.
     * A bulk-upload sheet's Status column sometimes carries "Intern" instead of "Active"; stored as the status it
     * dropped the employee out of every attendance template and payroll run (not in {@link #CURRENTLY_EMPLOYED}).
     */
    public static String employmentTypeOf(String raw) {
        if (raw == null) return null;
        String norm = raw.trim().replace(' ', '-');
        for (String t : EMPLOYMENT_TYPES) if (t.equalsIgnoreCase(norm)) return t;
        return null;
    }

    /** A designation that names an intern ("Intern", "Software Intern", "Summer Internship"); "Internal Auditor" does not. */
    private static final Pattern INTERN_TITLE = Pattern.compile("\\bintern(ship)?s?\\b", Pattern.CASE_INSENSITIVE);

    /**
     * Whether payroll treats someone as an intern (BuG-003: PF only for an intern who is PF-eligible).
     *
     * <p>An employment type that names a particular engagement decides it: Intern is one, Part-Time / Contract /
     * Consultant are not. "Full-Time", or no type at all, is what the Add Employee form and the seeder fill in without
     * anyone choosing it, so there the designation decides: the employee seeded as "Intern" was stored as Full-Time and
     * was charged PF like everyone else, though nothing on her record said she was anything but an intern.
     */
    public static boolean isIntern(String employmentType, String designation) {
        String type = employmentTypeOf(employmentType);
        if ("Intern".equals(type)) return true;
        boolean unspecified = employmentType == null || employmentType.isBlank() || "Full-Time".equals(type);
        return unspecified && designation != null && INTERN_TITLE.matcher(designation).find();
    }
}
