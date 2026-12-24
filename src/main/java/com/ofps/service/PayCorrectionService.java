package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * A wrongly typed salary can be typed over by the Admin while nothing has been paid on it (owner, 2026-12-14). Once the person has
 * a payslip, sits in a signed-off pay run or has a raise on record, pay moves only through a raise in Compensation.
 */
@Service
public class PayCorrectionService {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private PayslipRepository payslipRepository;
    @Autowired private PayrollRecordRepository recordRepository;
    @Autowired private PayrollRunRepository runRepository;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private SalaryRevisionService revisions;
    @Autowired private AuditLogService auditLogService;
    @Autowired private ApplicationEventPublisher events;

    /** Why this person's pay can no longer be typed over, or null while it still can. */
    public String refusal(Employee employee) {
        String code = employee.getEmployeeId();
        if (code == null) return null;
        if (!payslipRepository.findByEmployeeId(code).isEmpty()) {
            return "They already have a payslip, so pay moves only through a raise in Compensation.";
        }
        for (PayrollRecord record : recordRepository.findByEmployeeId(code)) {
            PayrollRun run = record.getRunId() == null ? null : runRepository.findById(record.getRunId()).orElse(null);
            if (run != null && run.getStatus() != null && run.getStatus().ordinal() >= PayrollRunStatus.APPROVED.ordinal()) {
                return "Their pay is in the approved " + run.getPeriodLabel() + " pay run, so it can no longer be corrected here.";
            }
        }
        if (hasRaise(code, CompensationRequest.Status.APPROVED, CompensationRequest.Status.APPLIED)) {
            return "A raise is on record for them, so their pay can no longer be typed over.";
        }
        if (hasRaise(code, CompensationRequest.Status.PENDING)) {
            return "A raise is waiting for HR on their pay. Have it decided or withdrawn first.";
        }
        return null;
    }

    private boolean hasRaise(String code, CompensationRequest.Status... statuses) {
        return !requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(
                code, Set.of(CompensationRequest.Kind.INCREMENT), Set.of(statuses)).isEmpty();
    }

    /** For the edit screen: {@code allowed}, and why not when it is not. */
    public Map<String, Object> status(Long id) {
        Employee employee = employeeRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Employee not found."));
        String why = refusal(employee);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("allowed", why == null);
        out.put("reason", why);
        return out;
    }

    /** Writes down a correction that has just been saved, and has a run already calculated on the old figure worked out again. */
    public void corrected(Employee saved, BigDecimal oldSalary, BigDecimal oldCtc, String actor, String why) {
        revisions.recordCorrection(saved.getEmployeeId(), oldSalary, saved.getSalary(), oldCtc, saved.getAnnualCtc(), actor, why);
        auditLogService.log(actor, "PAY_CORRECTED", "EMPLOYEE", "Corrected the pay of " + saved.getName() + " ("
                + saved.getEmployeeId() + ") before any payslip: Monthly Gross " + oldSalary + " to " + saved.getSalary()
                + ", Annual CTC " + oldCtc + " to " + saved.getAnnualCtc() + ". Reason: " + why);
        events.publishEvent(new PayCorrectedEvent(saved.getEmployeeId(), actor));
    }
}
