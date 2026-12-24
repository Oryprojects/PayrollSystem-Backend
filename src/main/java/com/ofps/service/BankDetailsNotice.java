package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.NotificationPreference.Category;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * An Admin's direct change to where someone's salary is paid saves at once, with no second approver, so it is written to the
 * audit log and the person is told (owner, 2026-12-13): a change they did not ask for should be noticed before pay day.
 */
@Service
public class BankDetailsNotice {

    private static final Logger log = LoggerFactory.getLogger(BankDetailsNotice.class);

    /** The bank details as they were, to compare after saving. */
    public record Bank(String account, String ifsc, String bankName) {
        public static Bank of(Employee e) {
            return new Bank(clean(e.getBankAccountNumber()), clean(e.getIfscCode()).toUpperCase(java.util.Locale.ROOT),
                    clean(e.getBankName()));
        }

        private static String clean(String value) {
            return value == null ? "" : value.trim();
        }
    }

    @Autowired private AuditLogService auditLogService;
    @Autowired private NotificationService notifications;
    @Autowired private EmailService emailService;
    @Autowired private AutomatedEmails automated;

    /** Says nothing when the details are as they were. A notice that cannot be sent does not undo the saved change. */
    public void changed(Bank before, Employee saved, String actor) {
        Bank after = Bank.of(saved);
        if (before == null || Objects.equals(before, after)) return;
        List<String> what = new ArrayList<>();
        if (!before.account().equals(after.account())) what.add("account " + masked(before.account()) + " to " + masked(after.account()));
        if (!before.ifsc().equals(after.ifsc())) what.add("IFSC " + shown(before.ifsc()) + " to " + shown(after.ifsc()));
        if (!before.bankName().equals(after.bankName())) what.add("bank " + shown(before.bankName()) + " to " + shown(after.bankName()));
        auditLogService.log(actor, "BANK_DETAILS_CHANGED", "EMPLOYEE", "Bank details of " + saved.getName() + " ("
                + saved.getEmployeeId() + ") changed: " + String.join(", ", what));

        String email = saved.getEmail();
        if (email == null || email.isBlank()) return;
        String details = masked(after.account()) + (after.ifsc().isEmpty() ? "" : " (IFSC " + after.ifsc() + ")");
        try {
            notifications.notifyByEmail(email, Category.GENERAL, "Your bank account details were updated by Admin",
                    "Your salary account is now " + details + ". If you did not ask for this, tell HR at once.", "BANK_DETAILS", null);
            AutomatedEmails.Rendered mail = automated.compose(EmailScenario.BANK_CHANGED, automated.values(
                    "Employee_Name", saved.getName(), "New_Account_Details", details, "New_Account", masked(after.account()),
                    "New_IFSC", after.ifsc(), "New_Bank_Name", after.bankName()));
            emailService.sendBankDetailsChanged(email, mail.subject(), mail.body());
        } catch (RuntimeException ex) {
            log.warn("[BankDetailsNotice] could not tell {}: {}", saved.getEmployeeId(), ex.toString());
        }
    }

    private static String shown(String value) {
        return value.isEmpty() ? "(none)" : value;
    }

    /** Never the whole number: the last four digits are enough to recognise an account. */
    public static String masked(String account) {
        if (account.isEmpty()) return "(none)";
        return "ending " + account.substring(Math.max(0, account.length() - 4));
    }
}
