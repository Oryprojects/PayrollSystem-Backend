package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.Employee;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.PayrollRun;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.PayslipRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Owner's rule, 2026-12-10: an employee hears about a raise, bonus, performance allowance or arrears on payslip day, with the payslip
 * of the month that pays it, not when HR approves it. Until then their Pay Updates page, profile and tax page do not show it.
 */
class EmployeePayNewsTest {

    private static final LocalDate NOV = LocalDate.of(2026, 10, 21);   // NOV 2026 pay: 21 Oct - 20 Nov
    private static final LocalDate OCT = LocalDate.of(2026, 9, 21);
    private static final LocalDate DEC = LocalDate.of(2026, 11, 21);

    private CompensationRequestRepository requests;
    private SalaryRevisionService revisions;
    private NotificationService notifications;
    private CompensationStructure structure;
    private EmployeePayUpdatesService updates;
    private Employee priya;

    @BeforeEach
    void setUp() {
        requests = mock(CompensationRequestRepository.class);
        revisions = mock(SalaryRevisionService.class);
        notifications = mock(NotificationService.class);
        structure = mock(CompensationStructure.class);
        when(structure.labelOf(any(), any())).thenAnswer(i -> i.getArgument(1) == Kind.BONUS ? "Festival bonus" : "Arrears");
        when(requests.findBySourceRequestIdInAndDeletedAtIsNull(any())).thenReturn(List.of());
        when(requests.firstApprovedIncrementAfter(anyString(), any())).thenReturn(Optional.empty());

        priya = new Employee();
        priya.setEmployeeId("EMP-1");
        priya.setName("Priya");
        priya.setSalary(new BigDecimal("75000"));          // already the raised figure: HR approved the NOV raise
        priya.setAnnualCtc(new BigDecimal("900000"));
    }

    private EmployeePayNews news(PayslipRepository payslips) {
        EmployeePayNews n = PayNewsFixture.of(payslips, requests);
        ReflectionTestUtils.setField(n, "revisions", revisions);
        ReflectionTestUtils.setField(n, "notifications", notifications);
        ReflectionTestUtils.setField(n, "structure", structure);
        updates = new EmployeePayUpdatesService();
        ReflectionTestUtils.setField(updates, "salaryRevisions", revisions);
        ReflectionTestUtils.setField(updates, "requests", requests);
        ReflectionTestUtils.setField(updates, "structure", structure);
        ReflectionTestUtils.setField(updates, "news", n);
        return n;
    }

    private SalaryRevision raise(long requestId, LocalDate from) {
        SalaryRevision r = new SalaryRevision();
        r.setId(requestId);
        r.setRequestId(requestId);
        r.setEmployeeId("EMP-1");
        r.setSource(SalaryRevision.SOURCE_INCREMENT);
        r.setEffectiveFrom(from);
        r.setOldSalary(new BigDecimal("60000"));
        r.setNewSalary(new BigDecimal("75000"));
        r.setOldAnnualCtc(new BigDecimal("720000"));
        r.setNewAnnualCtc(new BigDecimal("900000"));
        r.setChangedAt(LocalDateTime.of(2026, 11, 2, 10, 0));
        return r;
    }

    private CompensationRequest payment(long id, Kind kind, String amount, LocalDate month, Long sourceRaise) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setEmployeeId("EMP-1");
        r.setKind(kind);
        r.setAmount(new BigDecimal(amount));
        r.setEffectiveFrom(month);
        r.setStatus(Status.APPROVED);
        r.setSourceRequestId(sourceRaise);
        r.setReviewedAt(LocalDateTime.of(2026, 11, 2, 10, 0));
        return r;
    }

    @Test
    @DisplayName("a raise HR approved for NOV pay is not on Pay Updates until the NOV payslip is out, then it is")
    void raiseWaitsForItsPayslip() {
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of(raise(5L, NOV)));
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any())).thenReturn(List.of());

        news(PayNewsFixture.showing("EMP-1", PayNewsFixture.out("EMP-1", "October", 2026)));
        assertThat(updates.forEmployee("EMP-1")).isEmpty();

        news(PayNewsFixture.showing("EMP-1", PayNewsFixture.out("EMP-1", "October", 2026), PayNewsFixture.out("EMP-1", "NOV", 2026)));
        assertThat(updates.forEmployee("EMP-1")).hasSize(1);
    }

    @Test
    @DisplayName("a bonus is news with the payslip that pays it")
    void paymentWaitsForItsPayslip() {
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of());
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any()))
                .thenReturn(List.of(payment(9L, Kind.BONUS, "20000", NOV, null)));

        news(PayNewsFixture.showing("EMP-1"));
        assertThat(updates.forEmployee("EMP-1")).isEmpty();
        news(PayNewsFixture.showing("EMP-1", PayNewsFixture.out("EMP-1", "November", 2026)));
        assertThat(updates.forEmployee("EMP-1")).hasSize(1);
    }

    @Test
    @DisplayName("a raise back-dated into months already paid is news with the payslip that pays its arrears")
    void backDatedRaiseIsNewsWithItsArrears() {
        SalaryRevision backDated = raise(5L, OCT);
        CompensationRequest arrears = payment(6L, Kind.ARREARS, "15000", DEC, 5L);
        when(requests.findBySourceRequestIdInAndDeletedAtIsNull(any())).thenReturn(List.of(arrears));
        EmployeePayNews n = news(PayNewsFixture.showing("EMP-1"));

        assertThat(n.newsCycle(backDated, n.arrearsByRaise(List.of(backDated)))).isEqualTo(DEC);
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of(backDated));
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any())).thenReturn(List.of(arrears));
        assertThat(n.newsLines("EMP-1", OCT)).as("the OCT payslip was out long ago: nothing new in it").isEmpty();
        assertThat(n.newsLines("EMP-1", DEC)).hasSize(2);
    }

    @Test
    @DisplayName("profile, dashboard and tax page show the gross the latest payslip was worked out on, not a raise still to come")
    void grossShownIsTheLatestPayslips() {
        CompensationRequest novRaise = new CompensationRequest();
        novRaise.setKind(Kind.INCREMENT);
        novRaise.setEffectiveFrom(NOV);
        novRaise.setOldAnnualCtc(new BigDecimal("720000"));
        novRaise.setOldMonthlyGross(new BigDecimal("60000"));
        when(requests.firstApprovedIncrementAfter(eq("EMP-1"), eq(OCT))).thenReturn(Optional.of(novRaise));

        assertThat(news(PayNewsFixture.showing("EMP-1", PayNewsFixture.out("EMP-1", "October", 2026))).monthlyGrossShown(priya))
                .isEqualByComparingTo("60000");
        assertThat(news(PayNewsFixture.showing("EMP-1", PayNewsFixture.out("EMP-1", "October", 2026),
                PayNewsFixture.out("EMP-1", "November", 2026))).monthlyGrossShown(priya)).isEqualByComparingTo("75000");
        assertThat(news(PayNewsFixture.showing("EMP-1")).monthlyGrossShown(priya)).as("no payslip yet: the record")
                .isEqualByComparingTo("75000");
    }

    @Test
    @DisplayName("the notice sent with the NOV payslip says what changed in it; a payslip with nothing new says nothing")
    void noticeWithThePayslip() {
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of(raise(5L, NOV)));
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any()))
                .thenReturn(List.of(payment(9L, Kind.BONUS, "20000", NOV, null)));
        EmployeePayNews n = news(PayNewsFixture.showing("EMP-1"));

        PayrollRun nov = new PayrollRun();
        nov.setCycleStart(NOV);
        n.announceWithPayslip(priya, nov);
        org.mockito.ArgumentCaptor<String> title = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<String> message = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(notifications).notify(eq("EMP-1"), eq(Category.PAYSLIP_GENERATED), title.capture(), message.capture(), eq("success"), any());
        assertThat(title.getValue()).isEqualTo("Your pay has changed from NOV 2026");
        assertThat(message.getValue()).contains("₹7,20,000 → ₹9,00,000").contains("Monthly Gross ₹75,000").contains("Festival bonus ₹20,000");

        PayrollRun dec = new PayrollRun();
        dec.setCycleStart(DEC);
        org.mockito.Mockito.clearInvocations(notifications);
        n.announceWithPayslip(priya, dec);
        verify(notifications, never()).notify(anyString(), any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("the company's re-working under the CTC rule is told with the payslip it starts in: the CTC stays, the gross is what is left")
    void theReworkingIsToldOnPayslipDay() {
        SalaryRevision rework = new SalaryRevision();
        rework.setId(30L);
        rework.setEmployeeId("EMP-1");
        rework.setSource(SalaryRevision.SOURCE_STRUCTURE_RULE);
        rework.setEffectiveFrom(DEC);
        rework.setOldSalary(new BigDecimal("75000"));
        rework.setNewSalary(new BigDecimal("72200"));
        rework.setOldAnnualCtc(new BigDecimal("900000"));
        rework.setNewAnnualCtc(new BigDecimal("900000"));
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of(rework));
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any())).thenReturn(List.of());
        EmployeePayNews n = news(PayNewsFixture.showing("EMP-1"));

        assertThat(n.newsLines("EMP-1", DEC)).containsExactly("Salary structure updated from DEC 2026 pay: your Annual CTC of ₹9,00,000 "
                + "now includes the company's own contributions (employer PF where it applies, and ₹1,000 health insurance), so your "
                + "Monthly Gross is ₹72,200 (was ₹75,000).");
        assertThat(n.newsLines("EMP-1", NOV)).isEmpty();
    }

    @Test
    @DisplayName("someone with no CTC on record: it is filled in from the gross, and the notice says the gross stays")
    void aFilledInCtcKeepsTheGross() {
        SalaryRevision rework = new SalaryRevision();
        rework.setId(31L);
        rework.setEmployeeId("EMP-1");
        rework.setSource(SalaryRevision.SOURCE_STRUCTURE_RULE);
        rework.setEffectiveFrom(DEC);
        rework.setOldSalary(new BigDecimal("42000"));
        rework.setNewSalary(new BigDecimal("42000.00"));
        rework.setNewAnnualCtc(new BigDecimal("537600"));
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of(rework));
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any())).thenReturn(List.of());
        EmployeePayNews n = news(PayNewsFixture.showing("EMP-1"));

        assertThat(n.newsLines("EMP-1", DEC)).containsExactly("Salary structure updated from DEC 2026 pay: your Annual CTC of ₹5,37,600 "
                + "now includes the company's own contributions (employer PF where it applies, and ₹1,000 health insurance); your "
                + "Monthly Gross stays ₹42,000.");
    }
}
