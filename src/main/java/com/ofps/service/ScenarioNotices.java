package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.EmailOutbox.MailType;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The e-mails to a person about their own pay, role and documents (owner, 2026-12-15): a raise, an intern's move to Full-Time, a
 * bonus, arrears or allowance, a probation outcome, and a document from HR. Each is worded in Settings → E-mails
 * ({@link EmailScenario}) and is off until an Admin switches it on, because until then HR told the person itself.
 *
 * <p>Each goes only after the decision is saved, and one that cannot be sent never undoes it. The listeners run outside any
 * transaction so that the outbox row they write is committed.
 */
@Component
public class ScenarioNotices {

    private static final Logger log = LoggerFactory.getLogger(ScenarioNotices.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    @Autowired private AutomatedEmails automated;
    @Autowired private EmailService emailService;
    @Autowired private EmployeeRepository employees;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onCompensation(CompensationNotice notice) {
        if (notice.type() != CompensationNotice.Type.APPROVED) return;
        try {
            compensationApproved(notice.request());
        } catch (RuntimeException ex) {
            log.warn("[ScenarioNotices] could not tell about compensation request #{}: {}", notice.request().getId(), ex.toString());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onProbation(ProbationOutcomeEvent event) {
        try {
            EmailScenario scenario = event.outcome() == ProbationOutcomeEvent.Outcome.CONFIRMED
                    ? EmailScenario.PROBATION_CONFIRMED : EmailScenario.PROBATION_EXTENDED;
            if (!automated.isOn(scenario)) return;
            Employee e = employees.findByEmployeeId(event.employeeId()).orElse(null);
            if (e == null || blank(e.getEmail())) return;
            AutomatedEmails.Rendered mail = automated.compose(scenario, automated.values(
                    "Employee_Name", e.getName(), "Designation", e.getDesignation(),
                    "Confirmation_Date", day(event.decidedOn()),
                    "Extension_Period", months(event.extendMonths()),
                    "New_Probation_End_Date", day(event.newProbationEnd())));
            emailService.sendScenarioMail(MailType.PROBATION_OUTCOME, e.getEmail(), mail.subject(), mail.body());
        } catch (RuntimeException ex) {
            log.warn("[ScenarioNotices] could not tell {} about the probation decision: {}", event.employeeId(), ex.toString());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void onDocument(DocumentIssuedEvent event) {
        try {
            boolean settlement = "SETTLEMENT_LETTER".equals(event.documentType());
            EmailScenario scenario = settlement ? EmailScenario.FNF_SETTLEMENT : EmailScenario.DOCUMENT_ISSUED;
            if (!automated.isOn(scenario)) return;
            Employee e = employees.findByEmployeeId(event.employeeId()).orElse(null);
            if (e == null) return;
            // what is handed over at the end of employment may reach a person whose work mailbox is already closed
            boolean leaver = settlement || "RELIEVING_LETTER".equals(event.documentType())
                    || "EXPERIENCE_LETTER".equals(event.documentType());
            List<String> to = leaver ? TerminationNotice.recipients(e.getEmail(), e.getPersonalEmail())
                    : blank(e.getEmail()) ? List.<String>of() : List.of(e.getEmail().trim());
            if (to.isEmpty()) return;
            AutomatedEmails.Rendered mail = automated.compose(scenario, automated.values(
                    "Employee_Name", e.getName(),
                    "Last_Working_Day", e.getLastWorkingDay() == null ? "to be confirmed by HR" : day(e.getLastWorkingDay()),
                    "Issue_Date", day(LocalDate.now()), "Document_Type", documentLabel(event.documentType())));
            MailType type = settlement ? MailType.FNF_STATEMENT : MailType.DOCUMENT_ISSUED;
            for (String address : to) emailService.sendScenarioMail(type, address, mail.subject(), mail.body());
        } catch (RuntimeException ex) {
            log.warn("[ScenarioNotices] could not tell {} about a document: {}", event.employeeId(), ex.toString());
        }
    }

    private void compensationApproved(CompensationRequest r) {
        EmailScenario scenario = r.getKind() != CompensationRequest.Kind.INCREMENT ? EmailScenario.PAYOUT
                : r.isConversion() ? EmailScenario.INTERN_CONVERSION : EmailScenario.SALARY_REVISION;
        if (!automated.isOn(scenario)) return;
        Employee e = employees.findByEmployeeId(r.getEmployeeId()).orElse(null);
        if (e == null || blank(e.getEmail())) return;
        String month = payMonth(r.getEffectiveFrom());
        AutomatedEmails.Rendered mail;
        MailType type;
        if (scenario == EmailScenario.PAYOUT) {
            type = MailType.PAYOUT_NOTICE;
            mail = automated.compose(scenario, automated.values(
                    "Employee_Name", e.getName(), "Payout_Type", r.getKind().label().toLowerCase(Locale.ENGLISH),
                    "Pay_Month", month, "Amount", rupees(r.getAmount())));
        } else {
            type = scenario == EmailScenario.INTERN_CONVERSION ? MailType.INTERN_CONVERSION : MailType.SALARY_REVISION;
            String newRole = !blank(r.getNewDesignation()) ? r.getNewDesignation() : e.getDesignation();
            String oldRole = !blank(r.getOldDesignation()) ? r.getOldDesignation() : e.getDesignation();
            mail = automated.compose(scenario, automated.values(
                    "Employee_Name", e.getName(), "Old_Designation", oldRole, "New_Designation", newRole,
                    "Effective_Month", month, "New_Annual_CTC", rupees(r.getNewAnnualCtc()),
                    "Probation_Period", r.getProbationMonths() == null || r.getProbationMonths() == 0
                            ? "none" : months(r.getProbationMonths())));
        }
        emailService.sendScenarioMail(type, e.getEmail().trim(), mail.subject(), mail.body());
    }

    private static String payMonth(LocalDate cycleStart) {
        return cycleStart == null ? "" : MONTH.format(PayPeriodCalculator.payMonthOfCycleStart(cycleStart));
    }

    private static String day(LocalDate date) {
        return date == null ? "" : DAY.format(date);
    }

    private static String months(Integer n) {
        return n == null ? "" : n + (n == 1 ? " month" : " months");
    }

    private static String rupees(BigDecimal amount) {
        return amount == null ? "" : "₹" + com.ofps.common.Money.inr(amount);
    }

    private static String documentLabel(String type) {
        if (type == null) return "Document";
        return switch (type) {
            case "FORM_16" -> "Form 16";
            case "SETTLEMENT_LETTER" -> "Settlement letter";
            case "RELIEVING_LETTER" -> "Relieving letter";
            case "EXPERIENCE_LETTER" -> "Experience letter";
            default -> "Document";
        };
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
