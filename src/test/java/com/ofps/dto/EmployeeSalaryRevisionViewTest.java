package com.ofps.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ofps.model.SalaryRevision;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What an employee may read of their own salary history. The stored row also holds the reason a manager gave HR for a raise and
 * who proposed it; those must never reach the employee.
 */
class EmployeeSalaryRevisionViewTest {

    private SalaryRevision increment() {
        SalaryRevision r = new SalaryRevision();
        r.setId(5L);
        r.setEmployeeId("EMP-P");
        r.setOldSalary(new BigDecimal("60000"));
        r.setNewSalary(new BigDecimal("75000"));
        r.setOldAnnualCtc(new BigDecimal("720000"));
        r.setNewAnnualCtc(new BigDecimal("900000"));
        r.setSource(SalaryRevision.SOURCE_INCREMENT);
        r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        r.setRequestId(41L);
        r.setReason("Matching a competing offer; she is the only one who knows the billing system");
        r.setChangedBy("hr.priya");
        r.setCreatedBy("hr.priya");
        r.setChangedAt(LocalDateTime.of(2026, 10, 19, 10, 0));
        return r;
    }

    @Test
    @DisplayName("an approved raise is headed with what it is, never with the manager's reason")
    void incrementHidesTheReason() {
        EmployeeSalaryRevisionView v = EmployeeSalaryRevisionView.of(increment());

        assertThat(v.kind()).isEqualTo("INCREMENT");
        assertThat(v.title()).isEqualTo("Salary increment");
        assertThat(v.toString()).doesNotContain("competing offer").doesNotContain("billing system");
    }

    @Test
    @DisplayName("it says from which pay month the new figure applies")
    void effectiveMonth() {
        EmployeeSalaryRevisionView v = EmployeeSalaryRevisionView.of(increment());

        assertThat(v.effectiveFrom()).isEqualTo(LocalDate.of(2026, 10, 21));
        assertThat(v.effectiveMonth()).isEqualTo("NOV 2026");
        assertThat(v.oldAnnualCtc()).isEqualByComparingTo("720000");
        assertThat(v.newAnnualCtc()).isEqualByComparingTo("900000");
        assertThat(v.oldSalary()).isEqualByComparingTo("60000");
        assertThat(v.newSalary()).isEqualByComparingTo("75000");
        assertThat(v.changedBy()).isEqualTo("hr.priya");
    }

    @Test
    @DisplayName("what is sent has no request number, no proposer, and none of the row's bookkeeping")
    void onlyWhatTheEmployeeMaySee() throws Exception {
        ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());

        String out = json.writeValueAsString(EmployeeSalaryRevisionView.of(increment()));

        assertThat(out).doesNotContain("requestId").doesNotContain("source").doesNotContain("employeeId")
                .doesNotContain("createdBy").doesNotContain("updatedBy").doesNotContain("version").doesNotContain("deletedAt")
                .doesNotContain("competing offer");
    }

    @Test
    @DisplayName("a profile edit keeps the reason HR typed, and has no effective month (it took effect when it was made)")
    void profileEditKeepsItsReason() {
        SalaryRevision edit = new SalaryRevision();
        edit.setId(6L);
        edit.setOldAnnualCtc(new BigDecimal("600000"));
        edit.setNewAnnualCtc(new BigDecimal("720000"));
        edit.setReason("Annual revision");
        edit.setChangedBy("hr.priya");

        EmployeeSalaryRevisionView v = EmployeeSalaryRevisionView.of(edit);

        assertThat(v.kind()).isEqualTo("REVISION");
        assertThat(v.title()).isEqualTo("Annual revision");
        assertThat(v.effectiveFrom()).isNull();
        assertThat(v.effectiveMonth()).isNull();
    }

    @Test
    @DisplayName("a profile edit with no reason is simply a Salary Revision")
    void profileEditWithoutAReason() {
        SalaryRevision edit = new SalaryRevision();
        for (String blank : new String[]{null, "", "   "}) {
            edit.setReason(blank);
            assertThat(EmployeeSalaryRevisionView.of(edit).title()).isEqualTo("Salary Revision");
        }
    }

    private SalaryRevision reversal() {
        SalaryRevision r = new SalaryRevision();
        r.setId(7L);
        r.setEmployeeId("EMP-P");
        r.setOldSalary(new BigDecimal("75000"));
        r.setNewSalary(new BigDecimal("60000"));
        r.setOldAnnualCtc(new BigDecimal("900000"));
        r.setNewAnnualCtc(new BigDecimal("720000"));
        r.setSource(SalaryRevision.SOURCE_INCREMENT_REVERSAL);
        r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        r.setRequestId(41L);
        r.setReason("Reversed: approved against the wrong person; HR to talk to the manager");
        r.setChangedBy("hr.sam");
        return r;
    }

    @Test
    @DisplayName("a row left from when HR could take a raise back is an ordinary Salary Revision, never with the reason HR gave")
    void oldReversalRowIsAPlainRevisionWithoutTheReason() {
        EmployeeSalaryRevisionView v = EmployeeSalaryRevisionView.of(reversal());

        assertThat(v.kind()).isEqualTo("REVISION");
        assertThat(v.title()).isEqualTo("Salary Revision");
        assertThat(v.toString()).doesNotContain("wrong person").doesNotContain("talk to the manager");
    }

    @Test
    @DisplayName("and it still says from which pay month the earlier figure applies again, with the figures going back")
    void oldReversalRowKeepsItsFigures() {
        EmployeeSalaryRevisionView v = EmployeeSalaryRevisionView.of(reversal());

        assertThat(v.effectiveMonth()).isEqualTo("NOV 2026");
        assertThat(v.oldAnnualCtc()).isEqualByComparingTo("900000");
        assertThat(v.newAnnualCtc()).isEqualByComparingTo("720000");
    }
}
