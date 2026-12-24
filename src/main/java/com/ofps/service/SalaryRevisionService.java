package com.ofps.service;

import com.ofps.model.SalaryRevision;
import com.ofps.repository.SalaryRevisionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

@Service
public class SalaryRevisionService {

    @Autowired private SalaryRevisionRepository repository;

    /** No-op if neither salary nor CTC actually changed — avoids noise rows on
     *  unrelated profile edits (phone number, address, etc). */
    public void record(String employeeId, BigDecimal oldSalary, BigDecimal newSalary,
                        BigDecimal oldCtc, BigDecimal newCtc, String changedBy, String reason) {
        boolean salaryChanged = !moneyEquals(oldSalary, newSalary);
        boolean ctcChanged = !moneyEquals(oldCtc, newCtc);
        if (!salaryChanged && !ctcChanged) return;

        SalaryRevision rev = new SalaryRevision();
        rev.setEmployeeId(employeeId);
        rev.setOldSalary(oldSalary);
        rev.setNewSalary(newSalary);
        rev.setOldAnnualCtc(oldCtc);
        rev.setNewAnnualCtc(newCtc);
        rev.setChangedBy(changedBy != null ? changedBy : "system");
        rev.setReason(reason);
        rev.setCreatedBy(changedBy);
        rev.setUpdatedBy(changedBy);

        repository.save(rev);
    }

    /**
     * The log row for a wrongly typed figure put right before anything was paid on it. The rows that carried the wrong figure (the
     * edit screen, an upload, the company's re-working) are retired with it: nobody was ever paid on them.
     */
    public void recordCorrection(String employeeId, BigDecimal oldSalary, BigDecimal newSalary,
                                 BigDecimal oldCtc, BigDecimal newCtc, String changedBy, String reason) {
        for (SalaryRevision earlier : repository.findByEmployeeIdOrderByChangedAtDesc(employeeId)) {
            if (earlier.getDeletedAt() != null || !(SalaryRevision.SOURCE_PROFILE_EDIT.equals(earlier.getSource())
                    || SalaryRevision.SOURCE_STRUCTURE_RULE.equals(earlier.getSource()))) continue;
            earlier.setDeletedAt(java.time.LocalDateTime.now());
            earlier.setUpdatedBy(changedBy);
            repository.save(earlier);
        }
        SalaryRevision rev = new SalaryRevision();
        rev.setEmployeeId(employeeId);
        rev.setOldSalary(oldSalary);
        rev.setNewSalary(newSalary);
        rev.setOldAnnualCtc(oldCtc);
        rev.setNewAnnualCtc(newCtc);
        rev.setChangedBy(changedBy != null ? changedBy : "system");
        rev.setReason(reason);
        rev.setCreatedBy(changedBy);
        rev.setUpdatedBy(changedBy);
        rev.setSource(SalaryRevision.SOURCE_CORRECTION);
        repository.save(rev);
    }

    /**
     * The log row for an approved increment. Unlike {@link #record} it always writes (an increment is a change by definition) and
     * carries the first pay cycle the figure applies to and the request that caused it, so the employee's Salary Revisions page can
     * say "from NOV 2026" and a row can be traced back to who proposed and who approved it.
     */
    public SalaryRevision recordIncrement(String employeeId, BigDecimal oldSalary, BigDecimal newSalary,
                                          BigDecimal oldCtc, BigDecimal newCtc, String approvedBy, String reason,
                                          LocalDate effectiveFrom, Long requestId) {
        SalaryRevision rev = new SalaryRevision();
        rev.setEmployeeId(employeeId);
        rev.setOldSalary(oldSalary);
        rev.setNewSalary(newSalary);
        rev.setOldAnnualCtc(oldCtc);
        rev.setNewAnnualCtc(newCtc);
        rev.setChangedBy(approvedBy != null ? approvedBy : "system");
        rev.setReason(reason);
        rev.setCreatedBy(approvedBy);
        rev.setUpdatedBy(approvedBy);
        rev.setSource(SalaryRevision.SOURCE_INCREMENT);
        rev.setEffectiveFrom(effectiveFrom);
        rev.setRequestId(requestId);
        return repository.save(rev);
    }

    public List<SalaryRevision> listForEmployee(String employeeId) {
        return repository.findByEmployeeIdOrderByChangedAtDesc(employeeId);
    }

    /** BigDecimal.equals() is scale-sensitive (65000.0 != 65000.00) — compare by value instead. */
    private boolean moneyEquals(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) return Objects.equals(a, b);
        return a.compareTo(b) == 0;
    }
}
