package com.ofps.service;

import java.util.ArrayList;
import java.util.List;

/**
 * The e-mails the system sends to a person, one entry each (owner, 2026-12-15). An Admin can reword every one in Settings, and
 * can fill it only with the placeholders listed here. The wording below is what goes out until somebody changes it, so adding or
 * rewording an entry changes what people receive.
 *
 * <p>{@code optional} marks a notice that did not exist before this list: it is off until an Admin switches it on, because
 * nobody was e-mailed on those events until then (a raise, a bonus and a probation outcome are told to the person by HR, so the
 * system does not do it unasked). The others were already sent and cannot be switched off here.
 *
 * <p>No placeholder carries a reason, a rating or a comment, and none carries a password except the welcome e-mail's own.
 */
public enum EmailScenario {

    WELCOME("Welcome & Portal Activation",
            "When an employee or an intern is added, and when HR resets and resends their sign-in.",
            "The new person, at their work address.", false,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Work_Email", "Their work e-mail address (the sign-in)"),
                    ph("Username", "Their user name"),
                    ph("Temporary_Password", "The one-time password they must change on first sign-in"),
                    ph("Login_URL", "The address of the payroll portal"),
                    ph("Company_Name", "The company name from Settings")),
            List.of("Temporary_Password"),
            "Welcome to OFPS — Your Login Credentials",
            "Dear {{Employee_Name}},\n\n"
                    + "Your OFPS (Ory Folks Payroll System) account has been created by the administrator.\n\n"
                    + "Temporary login credentials:\n"
                    + "  Email:    {{Work_Email}}\n"
                    + "  Username: {{Username}}\n"
                    + "  Password: {{Temporary_Password}}\n\n"
                    + "For security, you will be asked to set your own password on first login.\n"
                    + "Choose a strong password (8+ characters with uppercase, lowercase, digit and a special character).\n\n"
                    + "Login here: {{Login_URL}}\n\n"
                    + "If you did not expect this email, contact HR immediately.\n\n"
                    + "Best Regards,\nOFPS HR Team"),

    INTERN_CONVERSION("Internship Completion / Full-Time Conversion",
            "When HR approves an intern's move to a Full-Time role.",
            "The intern, at their work address.", true,
            List.of(ph("Employee_Name", "Their name"),
                    ph("New_Designation", "Their Full-Time role"),
                    ph("Effective_Month", "The pay month the move starts with, for example December 2026"),
                    ph("Probation_Period", "The probation that starts with the Full-Time role, for example 3 months, or none"),
                    ph("New_Annual_CTC", "Their new annual CTC, with the rupee sign. Leave it out unless you want the figure in the e-mail"),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of("Effective_Month"),
            "OryFolks: you are moving to a Full-Time role",
            "Hello {{Employee_Name}},\n\n"
                    + "Congratulations. Your internship is complete and you are moving to a Full-Time role as {{New_Designation}}, "
                    + "starting with your {{Effective_Month}} pay.\n\n"
                    + "Your probation in the Full-Time role: {{Probation_Period}}.\n\n"
                    + "HR will share the details of your new terms with you. If you have any questions, talk to HR.\n\n"
                    + "Best Regards,\nOryFolks HR Team"),

    PROBATION_CONFIRMED("Probation Confirmation (Full-Time Permanent Confirmation)",
            "When HR confirms a person after the probation review.",
            "The person, at their work address.", true,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Designation", "Their role"),
                    ph("Confirmation_Date", "The day the review was decided, for example 15 December 2026"),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of(),
            "OryFolks: your probation is complete",
            "Hello {{Employee_Name}},\n\n"
                    + "Your probation review is done and your employment is confirmed. Congratulations.\n\n"
                    + "Your role: {{Designation}}\n"
                    + "Confirmed on: {{Confirmation_Date}}\n\n"
                    + "If you have any questions, talk to HR.\n\n"
                    + "Best Regards,\nOryFolks HR Team"),

    PAYSLIP("Monthly Payslip / Stipend Released",
            "With every payslip or stipend slip HR sends: the whole month's dispatch, one person's, or a re-send.",
            "The person, at their work address, with the password-protected PDF attached.", false,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Pay_Month", "The month, for example November"),
                    ph("Pay_Year", "The year, for example 2026"),
                    ph("Password_Hint", "How to open the PDF, for example \"your PAN in UPPERCASE\""),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of("Pay_Month", "Password_Hint"),
            "Your Payslip for {{Pay_Month}} {{Pay_Year}} - OryFolks",
            "Dear {{Employee_Name}},\n\n"
                    + "Please find attached your payslip for {{Pay_Month}} {{Pay_Year}}.\n\n"
                    + "SECURITY NOTICE: The attached PDF is password-protected.\n"
                    + "To open it, use {{Password_Hint}}.\n\n"
                    + "This document was issued by the OryFolks Employee Self-Service Portal.\n\n"
                    + "If you did not request this, please contact HR immediately.\n\n"
                    + "Best Regards,\nOryFolks HR Team"),

    SALARY_REVISION("Salary Revision & Promotion",
            "When HR approves a raise (an intern's move to Full-Time has its own e-mail).",
            "The person the raise is for, at their work address.", true,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Old_Designation", "Their role before"),
                    ph("New_Designation", "Their role now"),
                    ph("Effective_Month", "The pay month the raise starts with, for example January 2027"),
                    ph("New_Annual_CTC", "Their new annual CTC, with the rupee sign. Leave it out unless you want the figure in the e-mail"),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of("Effective_Month"),
            "OryFolks: your salary has been revised",
            "Hello {{Employee_Name}},\n\n"
                    + "Your salary has been revised, starting with your {{Effective_Month}} pay.\n\n"
                    + "Your role: {{New_Designation}}\n\n"
                    + "HR will share the details with you. If you have any questions, talk to HR.\n\n"
                    + "Best Regards,\nOryFolks HR Team"),

    PAYOUT("Bonus, Arrears & Allowance Payout",
            "When HR approves a bonus, arrears or a performance allowance for a person.",
            "The person the payment is for, at their work address.", true,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Payout_Type", "bonus, arrears or performance allowance"),
                    ph("Pay_Month", "The pay month it is paid with, for example December 2026"),
                    ph("Amount", "The amount, with the rupee sign. Leave it out unless you want the figure in the e-mail"),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of("Payout_Type"),
            "OryFolks: a payment has been approved for you",
            "Hello {{Employee_Name}},\n\n"
                    + "A payment has been approved for you.\n\n"
                    + "Type: {{Payout_Type}}\n"
                    + "Paid with: your {{Pay_Month}} pay\n\n"
                    + "It will show on your payslip. If you have any questions, talk to HR.\n\n"
                    + "Best Regards,\nOryFolks HR Team"),

    BANK_CHANGED("Bank Account Updated Alert",
            "When an Admin changes where someone's salary is paid.",
            "The person whose account changed, at their work address.", false,
            List.of(ph("Employee_Name", "Their name"),
                    ph("New_Account_Details", "The new account as \"ending 1234 (IFSC ...)\". Never the whole number"),
                    ph("New_Account", "The last four digits, for example \"ending 1234\""),
                    ph("New_IFSC", "The new IFSC code"),
                    ph("New_Bank_Name", "The new bank name"),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of(),
            "OryFolks Payroll: your bank account details were updated",
            "Hello {{Employee_Name}},\n\n"
                    + "Your bank account details were updated by Admin.\n"
                    + "Your salary account is now {{New_Account_Details}}.\n\n"
                    + "If you did not ask for this change, tell HR at once, before the next salary day."),

    TERMINATION("Employment Termination / Separation",
            "When a single termination is confirmed, after HR or Admin has seen the preview. A bulk upload never sends it.",
            "The person, at their work address and at their personal one when it is on record.", false,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Last_Working_Day", "Their last working day, for example 31 December 2026"),
                    ph("Asset_Handover_Instructions", "The handover text below, or what HR typed on the preview"),
                    ph("FnF_Timeline", "The settlement timeline below, or what HR typed on the preview")),
            List.of("Employee_Name", "Last_Working_Day"),
            TerminationEmailTemplate.SUBJECT,
            TerminationEmailTemplate.BODY),

    FNF_SETTLEMENT("Full & Final (F&F) Settlement Statement",
            "When HR adds the settlement letter to a person's Documents from HR.",
            "The person, at their work address and at their personal one when it is on record.", true,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Last_Working_Day", "Their last working day, for example 31 December 2026"),
                    ph("Issue_Date", "The day HR added the statement"),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of(),
            "OryFolks: your full and final settlement statement",
            "Hello {{Employee_Name}},\n\n"
                    + "HR has added your full and final settlement statement to your profile.\n\n"
                    + "Last working day: {{Last_Working_Day}}\n\n"
                    + "Sign in at {{Login_URL}} and open Documents from HR to read it. "
                    + "If anything in it looks wrong, contact HR straight away.\n\n"
                    + "Best Regards,\nOryFolks HR Team"),

    PROBATION_EXTENDED("Probation Extended",
            "When HR extends a person's probation after the review.",
            "The person, at their work address.", true,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Extension_Period", "How long it was extended by, for example 2 months"),
                    ph("New_Probation_End_Date", "The new end of probation, for example 15 March 2027"),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of("New_Probation_End_Date"),
            "OryFolks: your probation has been extended",
            "Hello {{Employee_Name}},\n\n"
                    + "After your probation review, your probation has been extended by {{Extension_Period}}. "
                    + "It now ends on {{New_Probation_End_Date}}.\n\n"
                    + "Your probation will be reviewed again when it ends. If you have any questions, talk to HR.\n\n"
                    + "Best Regards,\nOryFolks HR Team"),

    DOCUMENT_ISSUED("Document from HR",
            "When HR adds Form 16, a relieving letter, an experience letter or another document to a person's profile.",
            "The person, at their work address (relieving and experience letters also at their personal one).", true,
            List.of(ph("Employee_Name", "Their name"),
                    ph("Document_Type", "Form 16, Relieving letter, Experience letter or Document"),
                    ph("Company_Name", "The company name from Settings"),
                    ph("Login_URL", "The address of the payroll portal")),
            List.of(),
            "OryFolks: a new document from HR",
            "Hello {{Employee_Name}},\n\n"
                    + "HR has added a document for you: {{Document_Type}}.\n\n"
                    + "Sign in at {{Login_URL}} and open Documents from HR on your profile to read it.\n\n"
                    + "Best Regards,\nOryFolks HR Team");

    /** One thing an Admin can type between double braces, with what it stands for. */
    public record Placeholder(String name, String hint) {
    }

    private static Placeholder ph(String name, String hint) {
        return new Placeholder(name, hint);
    }

    private final String label;
    private final String when;
    private final String who;
    private final boolean optional;
    private final List<Placeholder> placeholders;
    private final List<String> required;
    private final String subject;
    private final String body;

    EmailScenario(String label, String when, String who, boolean optional, List<Placeholder> placeholders,
                  List<String> required, String subject, String body) {
        this.label = label;
        this.when = when;
        this.who = who;
        this.optional = optional;
        this.placeholders = placeholders;
        this.required = required;
        this.subject = subject;
        this.body = body;
    }

    public String label() {
        return label;
    }

    /** When it is sent. */
    public String when() {
        return when;
    }

    /** Who gets it. */
    public String who() {
        return who;
    }

    /** True for a notice that is off until an Admin switches it on. */
    public boolean optional() {
        return optional;
    }

    public List<Placeholder> placeholders() {
        return placeholders;
    }

    public List<String> placeholderNames() {
        List<String> names = new ArrayList<>();
        placeholders.forEach(p -> names.add(p.name()));
        return names;
    }

    /** Placeholders the message must contain, because without them it fails at its job. */
    public List<String> required() {
        return required;
    }

    public String defaultSubject() {
        return subject;
    }

    public String defaultBody() {
        return body;
    }
}
