package com.ofps.dto;

import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.SalaryRevision;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What an employee may read of their own Pay Updates. A one-off payment's request also holds the reason the manager gave HR, who
 * proposed it, who decided it and the note they left; none of that is the employee's to read.
 */
class EmployeePayUpdateViewTest {

    private CompensationRequest bonus() {
        CompensationRequest r = new CompensationRequest();
        r.setId(7L);
        r.setEmployeeId("EMP-P");
        r.setKind(Kind.BONUS);
        r.setPayType("FESTIVAL_BONUS");
        r.setAmount(new BigDecimal("10000.00"));
        r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        r.setStatus(Status.APPROVED);
        r.setReason("Covered the whole team during the audit; she keeps threatening to leave");
        r.setCreatedBy("manager.ravi");
        r.setReviewedBy("hr.priya");
        r.setReviewNote("Approved, but only because of the audit");
        r.setCreatedAt(LocalDateTime.of(2026, 10, 17, 9, 0));
        r.setReviewedAt(LocalDateTime.of(2026, 10, 18, 10, 0));
        return r;
    }

    @Test
    @DisplayName("a bonus carries its name, amount, pay month and that it is waiting for that month, and nothing of the reason or the people")
    void paymentHidesTheReasonAndThePeople() {
        EmployeePayUpdateView v = EmployeePayUpdateView.ofPayment(bonus(), "Festival bonus (Diwali)");

        assertThat(v.id()).isEqualTo("REQ-7");
        assertThat(v.kind()).isEqualTo("BONUS");
        assertThat(v.title()).isEqualTo("Festival bonus (Diwali)");
        assertThat(v.amount()).isEqualByComparingTo("10000");
        assertThat(v.payMonth()).isEqualTo("NOV 2026");
        assertThat(v.state()).isEqualTo("UPCOMING");
        assertThat(v.changedBy()).isNull();
        assertThat(v.toString()).doesNotContain("audit").doesNotContain("threatening")
                .doesNotContain("manager.ravi").doesNotContain("hr.priya").doesNotContain("only because");
    }

    @Test
    @DisplayName("one that has become a line in that month's run is in payroll")
    void appliedIsInPayroll() {
        CompensationRequest r = bonus();
        r.setStatus(Status.APPLIED);

        assertThat(EmployeePayUpdateView.ofPayment(r, "Festival bonus (Diwali)").state()).isEqualTo("IN_PAYROLL");
    }

    @Test
    @DisplayName("it is recorded when HR approved it, or when it was made if there is no decision time (arrears a raise made)")
    void recordedAt() {
        CompensationRequest r = bonus();
        assertThat(EmployeePayUpdateView.ofPayment(r, "x").recordedAt()).isEqualTo(LocalDateTime.of(2026, 10, 18, 10, 0));

        r.setReviewedAt(null);
        assertThat(EmployeePayUpdateView.ofPayment(r, "x").recordedAt()).isEqualTo(LocalDateTime.of(2026, 10, 17, 9, 0));
    }

    @Test
    @DisplayName("arrears a raise made are headed as what they are and say which months they are for")
    void arrearsFromARaise() {
        CompensationRequest r = bonus();
        r.setKind(Kind.ARREARS);
        r.setPayType("ARREARS_INCREMENT");
        r.setSource(CompensationRequest.SOURCE_INCREMENT);
        r.setRelatesFrom(LocalDate.of(2026, 9, 21));
        r.setRelatesTo(LocalDate.of(2026, 10, 21));

        EmployeePayUpdateView v = EmployeePayUpdateView.ofPayment(r, "Arrears: raise difference for past months");

        assertThat(v.kind()).isEqualTo("ARREARS");
        assertThat(v.title()).isEqualTo("Arrears from your salary increment");
        assertThat(v.detail()).isEqualTo("For OCT 2026 to NOV 2026");
    }

    @Test
    @DisplayName("arrears for one month say that month; arrears that do not say which months say nothing; a bonus has no months")
    void monthsFor() {
        CompensationRequest r = bonus();
        r.setKind(Kind.ARREARS);
        r.setSource(CompensationRequest.SOURCE_MANAGER);
        r.setRelatesFrom(LocalDate.of(2026, 9, 21));
        r.setRelatesTo(LocalDate.of(2026, 9, 21));
        assertThat(EmployeePayUpdateView.ofPayment(r, "Arrears: salary of a skipped month").detail()).isEqualTo("For OCT 2026");
        assertThat(EmployeePayUpdateView.ofPayment(r, "Arrears: salary of a skipped month").title()).isEqualTo("Arrears: salary of a skipped month");

        r.setRelatesFrom(null);
        r.setRelatesTo(null);
        assertThat(EmployeePayUpdateView.ofPayment(r, "x").detail()).isNull();

        assertThat(EmployeePayUpdateView.ofPayment(bonus(), "x").detail()).isNull();
    }

    @Test
    @DisplayName("a salary change keeps what the employee already reads of it, and has no amount or state")
    void salaryChange() {
        SalaryRevision rev = new SalaryRevision();
        rev.setId(5L);
        rev.setEmployeeId("EMP-P");
        rev.setOldSalary(new BigDecimal("60000"));
        rev.setNewSalary(new BigDecimal("75000"));
        rev.setOldAnnualCtc(new BigDecimal("720000"));
        rev.setNewAnnualCtc(new BigDecimal("900000"));
        rev.setSource(SalaryRevision.SOURCE_INCREMENT);
        rev.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        rev.setReason("Matching a competing offer");
        rev.setChangedBy("hr.priya");
        rev.setChangedAt(LocalDateTime.of(2026, 10, 19, 10, 0));

        EmployeePayUpdateView v = EmployeePayUpdateView.of(EmployeeSalaryRevisionView.of(rev));

        assertThat(v.id()).isEqualTo("REV-5");
        assertThat(v.kind()).isEqualTo("INCREMENT");
        assertThat(v.title()).isEqualTo("Salary increment");
        assertThat(v.payMonth()).isEqualTo("NOV 2026");
        assertThat(v.newAnnualCtc()).isEqualByComparingTo("900000");
        assertThat(v.changedBy()).isEqualTo("hr.priya");
        assertThat(v.amount()).isNull();
        assertThat(v.state()).isNull();
        assertThat(v.toString()).doesNotContain("competing offer");
    }
}
