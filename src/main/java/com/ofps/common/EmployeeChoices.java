package com.ofps.common;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The choices the Add Employee form offers (AddEmployeeWizard.jsx; EditEmployeeModal.jsx has the same lists), kept in
 * one place for the server: the Add/Edit checks (EmployeeService), the bulk upload template's dropdowns
 * (EmployeeController) and the bulk upload itself (BulkUploadController), so the three cannot drift apart.
 */
public final class EmployeeChoices {

    private EmployeeChoices() {}

    /** Work State and the address State. "Other" is a deliberate escape hatch. */
    public static final List<String> STATES = List.of(
            "Andhra Pradesh", "Karnataka", "Tamil Nadu", "Telangana", "Maharashtra",
            "Kerala", "West Bengal", "Gujarat", "Delhi", "Haryana", "Punjab",
            "Rajasthan", "Uttar Pradesh", "Madhya Pradesh", "Odisha", "Other");

    public static final List<String> GENDERS = List.of("Male", "Female", "Other");
    public static final List<String> MARITAL_STATUSES = List.of("Single", "Married", "Divorced", "Widowed");
    public static final List<String> NATIONALITIES = List.of("Indian", "NRI", "Foreign National");
    public static final List<String> BLOOD_GROUPS = List.of("A+", "A-", "B+", "B-", "O+", "O-", "AB+", "AB-");
    public static final List<String> DEPARTMENTS = List.of(
            "Engineering", "Sales", "Marketing", "Human Resources", "Finance", "Operations",
            "Design", "Product", "Legal", "Support", "Management");
    public static final List<String> EMPLOYMENT_TYPES = EmployeeStatuses.EMPLOYMENT_TYPES;
    /** As the form offers them; stored as NEW_REGIME / OLD_REGIME (TaxRegimeService.normalize). */
    public static final List<String> TAX_REGIMES = List.of("New", "Old");
    public static final List<String> ACCOUNT_TYPES = List.of("Savings", "Current", "Salary");
    public static final List<String> RELATIONSHIPS = List.of("Spouse", "Father", "Mother", "Parent", "Sibling", "Child", "Friend", "Other");
    /** Statuses a sheet may set. The form sets none: it starts a new hire on Probation or Active. */
    public static final List<String> STATUSES = List.of(
            "Active", "Probation", "Notice Period", "On Leave", "Terminated", "Absconded", "Deceased");

    /**
     * The list's own spelling of a typed value ("andhra  pradesh" -> "Andhra Pradesh"), or null when it is not on the
     * list. Case and extra spaces are forgiven; a different spelling ("Tamilnadu", "AP") is not guessed at.
     */
    public static String canonical(List<String> choices, String typed) {
        if (typed == null) return null;
        String key = typed.trim().replaceAll("\\s+", " ");
        for (String choice : choices) {
            if (choice.equalsIgnoreCase(key)) return choice;
        }
        return null;
    }

    /** "1 month", "3 months"; 0 is "Not applicable" (a probation the person does not have). As the form writes them. */
    public static String monthsLabel(int months) {
        if (months == 0) return "Not applicable";
        return months + (months == 1 ? " month" : " months");
    }

    public static List<String> monthsLabels(List<Integer> months) {
        List<String> labels = new ArrayList<>();
        for (Integer m : months) labels.add(monthsLabel(m));
        return labels;
    }

    private static final Pattern MONTHS = Pattern.compile("^(\\d{1,2})(\\s*(months?|mos?|m))?$");

    /**
     * A length typed or picked in a sheet: "6 months", "6", "1 month", or "Not applicable" / "NA" / "0" for none. Null
     * when it is not one of {@code allowed} (EmploymentPeriods.PROBATION_MONTHS or INTERNSHIP_MONTHS).
     */
    public static Integer months(String typed, List<Integer> allowed) {
        if (typed == null) return null;
        String t = typed.trim().toLowerCase(Locale.ROOT);
        Integer months = null;
        if (t.equals("not applicable") || t.equals("na") || t.equals("n/a") || t.equals("none")) {
            months = 0;
        } else {
            Matcher m = MONTHS.matcher(t);
            if (m.matches()) months = Integer.valueOf(m.group(1));
        }
        return months != null && allowed.contains(months) ? months : null;
    }
}
