package com.ofps.common;

import java.util.regex.Pattern;

/**
 * What the Employee Export Report prints for the fields that have a fixed shape (BuG-002, BUG-006).
 *
 * <p>A value is printed exactly as it is stored when it has the shape the Add/Edit Employee forms accept for that
 * field, and as a dash when it does not. A value that is not shaped like its column belongs to another field (the old
 * misaligned bulk upload that left IFSC codes under Emergency Contact, an account number under PAN), so printing it
 * would put a value in a column it does not belong to; a dash says "nothing valid recorded here" instead. Nothing that
 * was entered correctly is altered or hidden, the bank account number included: it used to be masked to XXXXXXX1234,
 * which made the report show a different value from the one that was submitted.
 *
 * <p>The shapes are the ones in {@code employeeValidation.js} and {@code EmployeeService}, kept in one place here so the
 * export and the forms cannot drift apart.
 */
public final class EmployeeExportFormat {

    /** What a cell shows when there is nothing valid to show. */
    public static final String BLANK = "-";

    private static final Pattern MOBILE        = Pattern.compile("^[6-9][0-9]{9}$");
    private static final Pattern PAN           = Pattern.compile("^[A-Z]{5}[0-9]{4}[A-Z]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern TWELVE_DIGITS = Pattern.compile("^[0-9]{12}$");            // Aadhaar and UAN
    private static final Pattern ACCOUNT       = Pattern.compile("^[0-9]{9,18}$");
    private static final Pattern IFSC          = Pattern.compile("^[A-Z]{4}0[A-Z0-9]{6}$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PF_NUMBER     = Pattern.compile("^[A-Za-z0-9/-]+$");       // deliberately lenient, as in the form
    private static final Pattern HAS_LETTER    = Pattern.compile(".*[A-Za-z].*");
    private static final Pattern HAS_DIGIT     = Pattern.compile(".*[0-9].*");
    private static final Pattern WORDS         = Pattern.compile("^[A-Za-z ]+$");

    private EmployeeExportFormat() {}

    /** Free text as stored, or a dash when it is empty. */
    public static String text(String v) {
        return isBlank(v) ? BLANK : v.trim();
    }

    public static String aadhaar(String v)  { return shaped(v, TWELVE_DIGITS, true); }
    public static String uan(String v)      { return shaped(v, TWELVE_DIGITS, true); }
    public static String account(String v)  { return shaped(v, ACCOUNT, true); }
    public static String pan(String v)      { return shaped(v, PAN, false); }
    public static String ifsc(String v)     { return shaped(v, IFSC, false); }
    public static String pfNumber(String v) { return shaped(v, PF_NUMBER, false); }

    /** A bank name has letters in it; digits alone are an account number or a phone that slipped a column. */
    public static String bankName(String v) {
        return isBlank(v) || !HAS_LETTER.matcher(v).matches() ? BLANK : v.trim();
    }

    /** "Savings", "Current": words only. Anything with digits belongs to the IFSC or account number beside it. */
    public static String accountType(String v) {
        return isBlank(v) || !WORDS.matcher(v.trim()).matches() ? BLANK : v.trim();
    }

    /**
     * The Emergency Contact cell: "Name (phone)", the phone alone, the name alone, or a dash.
     *
     * <p>The phone is the stored emergency phone, or the legacy single {@code emergencyContact} value when that is not
     * there; either one must be a 10-digit mobile number. The legacy value used to hold IFSC codes after the old
     * misaligned bulk upload, and an IFSC can never be a mobile number, so it drops out here. A name has letters and no
     * digits.
     */
    public static String emergencyContact(String name, String phone, String legacy) {
        String number = mobile(phone);
        if (number == null) number = mobile(legacy);
        String who = isBlank(name) || !HAS_LETTER.matcher(name).matches() || HAS_DIGIT.matcher(name).matches()
                ? null : name.trim();
        if (who != null && number != null) return who + " (" + number + ")";
        if (number != null) return number;
        if (who != null) return who;
        return BLANK;
    }

    private static String mobile(String v) {
        if (v == null) return null;
        String s = v.replaceAll("\\s+", "");
        return MOBILE.matcher(s).matches() ? s : null;
    }

    private static String shaped(String v, Pattern shape, boolean dropSpaces) {
        if (isBlank(v)) return BLANK;
        String s = dropSpaces ? v.replaceAll("\\s+", "") : v.trim();
        return shape.matcher(s).matches() ? s : BLANK;
    }

    private static boolean isBlank(String v) {
        return v == null || v.isBlank();
    }
}
