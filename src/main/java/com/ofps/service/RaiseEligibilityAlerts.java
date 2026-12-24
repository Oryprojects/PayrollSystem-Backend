package com.ofps.service;

import com.ofps.common.EmployeeStatuses;
import com.ofps.model.Employee;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.repository.EmployeeRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Each morning tells a Reporting Manager, once per person, whose appraisal has fallen due: one in-app notification and one
 * e-mail listing them. Probations are told by {@link ProbationReviewService}.
 */
@Component
public class RaiseEligibilityAlerts {

    private static final Logger log = LoggerFactory.getLogger(RaiseEligibilityAlerts.class);

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private RaiseEligibility eligibility;
    @Autowired private ScheduledJobClaims claims;
    @Autowired private NotificationService notifications;
    @Autowired private EmailService emailService;

    @Scheduled(cron = "0 0 9 * * ?")
    public void daily() {
        LocalDate today = LocalDate.now();
        if (claims.claim("raise-alerts:" + today)) send(today);     // one of the server's instances does the day's run
    }

    /** Testable core. */
    public void send(LocalDate today) {
        RaiseEligibility.Policy policy = eligibility.policy();
        Map<String, List<String>> byManager = new LinkedHashMap<>();
        for (Employee e : employeeRepository.findAll()) {
            String manager = e.getReportingManager() == null ? "" : e.getReportingManager().trim().toLowerCase(Locale.ROOT);
            if (manager.isEmpty() || Boolean.TRUE.equals(e.getIsDeleted())
                    || !EmployeeStatuses.CURRENTLY_EMPLOYED.contains(e.getStatus())) {
                continue;
            }
            try {
                String line = lineFor(e, policy, today);
                if (line != null) byManager.computeIfAbsent(manager, k -> new ArrayList<>()).add(line);
            } catch (RuntimeException ex) {
                log.warn("[RaiseEligibilityAlerts] skipped {}: {}", e.getEmployeeId(), ex.toString());
            }
        }
        byManager.forEach(this::tell);
    }

    private String lineFor(Employee e, RaiseEligibility.Policy policy, LocalDate today) {
        String who = e.getName() + " (" + e.getEmployeeId() + ")";
        if (RaiseEligibility.onProbation(e)) return null;   // the probation review tells their manager itself
        RaiseEligibility.Result result = eligibility.of(e, policy, today);
        if (result.state() != RaiseEligibility.State.DUE
                || !claims.claim("appraisal-due:" + e.getEmployeeId() + ":" + today.getYear())) {
            return null;
        }
        return who + ": due for appraisal. " + result.reason();
    }

    private void tell(String managerEmail, List<String> lines) {
        String title = lines.size() == 1 ? "1 person on your team to review" : lines.size() + " people on your team to review";
        String list = String.join("\n", lines);
        String message = CompensationNotifier.fit(list);      // the e-mail carries the whole list
        try {
            notifications.notifyByEmail(managerEmail, Category.GENERAL, title, message, "PEOPLE_ALERT", null);
            emailService.sendPeopleAlert(managerEmail, "OryFolks Payroll: " + title,
                    "Hello,\n\n" + list + "\n\nOpen Compensation in OryFolks Payroll to propose a raise for anyone who is eligible.");
        } catch (RuntimeException ex) {
            log.warn("[RaiseEligibilityAlerts] could not tell {}: {}", managerEmail, ex.toString());
        }
    }
}
