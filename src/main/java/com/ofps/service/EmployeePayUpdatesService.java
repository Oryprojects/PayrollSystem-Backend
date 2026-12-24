package com.ofps.service;

import com.ofps.dto.EmployeePayUpdateView;
import com.ofps.dto.EmployeeSalaryRevisionView;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.repository.CompensationRequestRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What an employee sees on their Pay Updates page: the changes to their salary and the one-off amounts (bonus, performance
 * allowance, arrears) HR has approved for them, newest first. Read-only, and built from what already exists: the salary revision log
 * and the compensation requests. A one-off appears once HR has approved it, as a raise does, and says which pay month it is paid in;
 * a request still waiting for HR, rejected or cancelled is not the employee's to see.
 */
@Service
public class EmployeePayUpdatesService {

    /** The states of a one-off payment that is owed: approved and waiting for its month, or already a line in that month's run. */
    private static final List<Status> OWED = List.of(Status.APPROVED, Status.APPLIED);

    @Autowired private SalaryRevisionService salaryRevisions;
    @Autowired private CompensationRequestRepository requests;
    @Autowired private CompensationStructure structure;
    @Autowired private EmployeePayNews news;

    /**
     * The employee's own list. Since 2026-12-10 an item appears with the payslip that brings it, not when HR approves it (see
     * {@link EmployeePayNews}): HR's approval goes to whoever asked at once, the employee hears on payslip day.
     */
    public List<EmployeePayUpdateView> forEmployee(String employeeId) {
        List<EmployeePayUpdateView> out = new ArrayList<>();
        java.util.Set<java.time.LocalDate> released = news.releasedCycles(employeeId);
        List<com.ofps.model.SalaryRevision> revs = salaryRevisions.listForEmployee(employeeId);
        java.util.Map<Long, List<CompensationRequest>> arrears = news.arrearsByRaise(revs);
        revs.stream().filter(rev -> rev.shownToEmployee() && news.isOut(rev, arrears, released))
                .map(EmployeeSalaryRevisionView::of).map(EmployeePayUpdateView::of).forEach(out::add);
        for (CompensationRequest r : requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(
                employeeId, CompensationRequestRepository.ADJUSTMENT_KINDS, OWED)) {
            // an amount of nothing (a skipped month that owed none) is not an update
            if (r.getAmount() == null || r.getAmount().signum() <= 0) continue;
            if (!EmployeePayNews.isOut(r, released)) continue;      // told with the payslip that pays it
            out.add(EmployeePayUpdateView.ofPayment(r, structure.labelOf(CompensationStructure.codeOf(r), r.getKind())));
        }
        out.sort(Comparator.comparing(EmployeePayUpdateView::recordedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(EmployeePayUpdateView::id, Comparator.reverseOrder()));
        return out;
    }
}
