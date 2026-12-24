package com.ofps.common;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.ofps.common.EmployeeTemplate.Field.*;

/**
 * The bulk upload template's columns: the Add Employee form's fields, in the form's order, under the form's step names and
 * with the form's labels ("*" where the form requires the field). EmployeeController builds the template from this list and
 * BulkUploadController reads an uploaded sheet by it, so the two cannot drift apart again (they did in 2026-08 and again
 * when Work State, Annual CTC and the other form fields were missing from the template, 2026-12-08).
 *
 * <p>Two columns are not typed on the form: Employee ID (made from the initials for a new joiner, so left blank; typed only
 * to find someone who exists) and Status (the form starts a new hire on Probation or Active; a sheet of existing staff may need Notice Period and so on).
 */
public final class EmployeeTemplate {

    private EmployeeTemplate() {}

    public enum Field {
        EMPLOYEE_ID, FIRST_NAME, LAST_NAME, EMAIL, PHONE, DATE_OF_BIRTH, GENDER, MARITAL_STATUS, NATIONALITY, BLOOD_GROUP,
        STREET_ADDRESS, CITY, STATE, PINCODE,
        DEPARTMENT, DESIGNATION, EMPLOYMENT_TYPE, DATE_OF_JOINING, INTERNSHIP_DURATION, PROBATION_PERIOD, STATUS,
        WORK_STATE, WORK_LOCATION, REPORTING_MANAGER, PF_NUMBER, UAN,
        MONTHLY_GROSS, ANNUAL_CTC, TAX_REGIME, VARIABLE_PAY,
        AADHAAR, PAN, BANK_NAME, ACCOUNT_NUMBER, IFSC, ACCOUNT_TYPE, ESI_NUMBER,
        CONTACT_NAME, CONTACT_PHONE, RELATIONSHIP
    }

    /** The Add Employee form's steps, as the template's coloured bands. */
    public static final String PERSONAL = "PERSONAL INFO";
    public static final String PROFESSIONAL = "PROFESSIONAL";
    public static final String SALARY = "SALARY";
    public static final String BANK = "BANK & ID";
    public static final String EMERGENCY = "EMERGENCY";

    /**
     * One column. {@code choices}: the dropdown, null for a typed value (the Reporting Manager's list is read from the
     * database when the template is made). {@code keys}: the headings an uploaded sheet may use for it, as {@link #key}
     * writes them, the template's own first; older templates and the Employee Export used the others.
     */
    public record Column(Field field, String heading, String section, int width, List<String> choices, List<String> keys) {
        public boolean required() { return heading.contains("*"); }
        /** The heading without the "*" and the hint in brackets: "Date of Joining". */
        public String label() { return heading.replaceAll("\\(.*?\\)", "").replace("*", "").trim(); }
    }

    private static Column c(Field f, String heading, String section, int width, List<String> choices, String... keys) {
        return new Column(f, heading, section, width, choices, List.of(keys));
    }

    public static final List<Column> COLUMNS = List.of(
        c(EMPLOYEE_ID, "Employee ID (blank = new joiner)", PERSONAL, 4600, null, "employee id", "emp id", "emp code",
                "employee code"),
        c(FIRST_NAME, "First Name *", PERSONAL, 4600, null, "first name"),
        c(LAST_NAME, "Last Name * (surname)", PERSONAL, 4600, null, "last name", "surname"),
        c(EMAIL, "Email *", PERSONAL, 7000, null, "email", "email id"),
        c(PHONE, "Phone * (10 digits)", PERSONAL, 3800, null, "phone", "mobile", "phone number"),
        c(DATE_OF_BIRTH, "Date of Birth * (DD/MM/YYYY)", PERSONAL, 4200, null, "date of birth", "dob"),
        c(GENDER, "Gender *", PERSONAL, 2800, EmployeeChoices.GENDERS, "gender"),
        c(MARITAL_STATUS, "Marital Status", PERSONAL, 3400, EmployeeChoices.MARITAL_STATUSES, "marital status"),
        c(NATIONALITY, "Nationality *", PERSONAL, 4000, EmployeeChoices.NATIONALITIES, "nationality"),
        c(BLOOD_GROUP, "Blood Group", PERSONAL, 3000, EmployeeChoices.BLOOD_GROUPS, "blood group"),
        // "Address" is what older templates and the export call the whole address
        c(STREET_ADDRESS, "Street Address *", PERSONAL, 7500, null, "street address", "address"),
        c(CITY, "City *", PERSONAL, 3800, null, "city"),
        c(STATE, "State *", PERSONAL, 4200, EmployeeChoices.STATES, "state"),
        c(PINCODE, "Pincode * (6 digits)", PERSONAL, 3000, null, "pincode", "pin code", "pin"),

        c(DEPARTMENT, "Department *", PROFESSIONAL, 4500, EmployeeChoices.DEPARTMENTS, "department"),
        c(DESIGNATION, "Designation *", PROFESSIONAL, 5500, null, "designation", "role"),
        c(EMPLOYMENT_TYPE, "Employment Type *", PROFESSIONAL, 4200, EmployeeChoices.EMPLOYMENT_TYPES, "employment type"),
        c(DATE_OF_JOINING, "Date of Joining * (DD/MM/YYYY)", PROFESSIONAL, 4400, null,
                "date of joining", "join date", "joining date", "doj"),
        c(INTERNSHIP_DURATION, "Internship Duration (interns only)", PROFESSIONAL, 4400,
                EmployeeChoices.monthsLabels(EmploymentPeriods.INTERNSHIP_MONTHS), "internship duration", "internship"),
        c(PROBATION_PERIOD, "Probation Period", PROFESSIONAL, 4200,
                EmployeeChoices.monthsLabels(EmploymentPeriods.PROBATION_MONTHS), "probation period", "probation"),
        c(STATUS, "Status", PROFESSIONAL, 3600, EmployeeChoices.STATUSES, "status", "employee status"),
        c(WORK_STATE, "Work State *", PROFESSIONAL, 4400, EmployeeChoices.STATES, "work state"),
        c(WORK_LOCATION, "Work Location *", PROFESSIONAL, 4500, null, "work location", "location"),
        c(REPORTING_MANAGER, "Reporting Manager *", PROFESSIONAL, 6500, null, "reporting manager", "manager"),
        c(PF_NUMBER, "PF Number", PROFESSIONAL, 4500, null, "pf number"),
        c(UAN, "UAN (12 digits)", PROFESSIONAL, 4200, null, "uan", "uan number"),

        c(MONTHLY_GROSS, "Monthly Gross Salary *", SALARY, 4800, null, "monthly gross salary", "monthly gross", "salary"),
        c(ANNUAL_CTC, "Annual CTC * (fills itself)", SALARY, 4800, null, "annual ctc", "ctc"),
        c(TAX_REGIME, "Tax Regime *", SALARY, 3200, EmployeeChoices.TAX_REGIMES, "tax regime", "regime"),
        c(VARIABLE_PAY, "Variable Pay %", SALARY, 3400, null, "variable pay", "variable pay pct"),

        c(AADHAAR, "Aadhaar Number * (12 digits)", BANK, 4800, null, "aadhaar number", "aadhar number", "aadhaar", "aadhar"),
        c(PAN, "PAN Number * (ABCDE1234F)", BANK, 4400, null, "pan number", "pan"),
        c(BANK_NAME, "Bank Name *", BANK, 4500, null, "bank name"),
        c(ACCOUNT_NUMBER, "Bank Account Number * (9-18 digits)", BANK, 5600, null,
                "bank account number", "account number", "account no"),
        c(IFSC, "IFSC Code * (HDFC0001234)", BANK, 4400, null, "ifsc code", "ifsc"),
        c(ACCOUNT_TYPE, "Account Type", BANK, 3400, EmployeeChoices.ACCOUNT_TYPES, "account type"),
        c(ESI_NUMBER, "ESI Number (10 digits)", BANK, 4200, null, "esi number", "esi"),

        c(CONTACT_NAME, "Contact Name *", EMERGENCY, 5200, null, "contact name", "emergency contact name",
                "emergency contact person name", "emergency person name", "contact person name", "emergency name",
                "emergency contact person"),
        c(CONTACT_PHONE, "Contact Phone * (10 digits)", EMERGENCY, 4400, null, "contact phone", "emergency contact phone",
                "emergency phone", "emergency mobile", "emergency contact"),
        c(RELATIONSHIP, "Relationship *", EMERGENCY, 3400, EmployeeChoices.RELATIONSHIPS, "relationship",
                "emergency contact relationship")
    );

    private static final Map<Field, Integer> INDEX = new HashMap<>();
    static {
        for (int i = 0; i < COLUMNS.size(); i++) INDEX.put(COLUMNS.get(i).field(), i);
    }

    /** The column's position in the template, counting from 0. */
    public static int indexOf(Field field) {
        return INDEX.get(field);
    }

    public static Column column(Field field) {
        return COLUMNS.get(indexOf(field));
    }

    public static List<String> headings() {
        List<String> out = new ArrayList<>();
        for (Column col : COLUMNS) out.add(col.heading());
        return out;
    }

    /** A heading as the upload compares it: "Date of Joining * (DD/MM/YYYY)" -> "date of joining". */
    public static String key(String raw) {
        if (raw == null) return "";
        return raw.replaceAll("\\(.*?\\)", "").replaceAll("[^A-Za-z0-9 ]", " ")
                .replaceAll("\\s+", " ").trim().toLowerCase();
    }

    /** "A" for 0, "Z" for 25, "AA" for 26. */
    public static String letter(int index) {
        StringBuilder s = new StringBuilder();
        for (int n = index + 1; n > 0; n = (n - 1) / 26) s.insert(0, (char) ('A' + (n - 1) % 26));
        return s.toString();
    }

    /** The template's sections in order, each with its first and last column. */
    public static List<int[]> sectionSpans() {
        List<int[]> spans = new ArrayList<>();
        for (int i = 0; i < COLUMNS.size(); i++) {
            if (i == 0 || !COLUMNS.get(i).section().equals(COLUMNS.get(i - 1).section())) spans.add(new int[] {i, i});
            else spans.get(spans.size() - 1)[1] = i;
        }
        return spans;
    }

}
