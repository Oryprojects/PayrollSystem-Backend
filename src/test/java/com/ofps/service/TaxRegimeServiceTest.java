package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.TaxDeclaration;
import com.ofps.model.TaxRegimeHistory;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.repository.TaxRegimeHistoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The regime is a standing choice on the employee, not a per-financial-year one: a switch made on any date, in any
 * financial year, takes effect then, is stamped, and updates only the declaration of the year it is made in.
 */
class TaxRegimeServiceTest {

    private TaxRegimeService svc;
    private EmployeeRepository employeeRepository;
    private TaxDeclarationRepository declarations;
    private TaxRegimeHistoryRepository historyRepository;
    private Employee emp;

    @BeforeEach
    void setUp() {
        employeeRepository = mock(EmployeeRepository.class);
        declarations = mock(TaxDeclarationRepository.class);
        historyRepository = mock(TaxRegimeHistoryRepository.class);
        when(employeeRepository.save(any(Employee.class))).thenAnswer(i -> i.getArgument(0));
        when(declarations.save(any(TaxDeclaration.class))).thenAnswer(i -> i.getArgument(0));
        when(historyRepository.save(any(TaxRegimeHistory.class))).thenAnswer(i -> i.getArgument(0));
        when(declarations.findByEmployeeIdAndFinancialYear(any(), any())).thenReturn(Optional.empty());

        emp = new Employee();
        emp.setEmployeeId("EMP-1");
        emp.setTaxRegime("NEW_REGIME");
        when(employeeRepository.findByEmployeeId("EMP-1")).thenReturn(Optional.of(emp));

        svc = new TaxRegimeService();
        ReflectionTestUtils.setField(svc, "employeeRepository", employeeRepository);
        ReflectionTestUtils.setField(svc, "taxDeclarationRepository", declarations);
        ReflectionTestUtils.setField(svc, "historyRepository", historyRepository);
    }

    private org.springframework.context.ApplicationEventPublisher withPublisher() {
        org.springframework.context.ApplicationEventPublisher publisher = mock(org.springframework.context.ApplicationEventPublisher.class);
        ReflectionTestUtils.setField(svc, "events", publisher);
        return publisher;
    }

    @Test
    @DisplayName("a switch updates the employee, writes the declaration of that date's year and stamps one history row")
    void switchRegime_updatesEverythingAndStampsTheMoment() {
        LocalDateTime at = LocalDateTime.of(2026, 10, 8, 17, 44, 9);

        TaxRegimeHistory h = svc.switchRegime("EMP-1", "old_regime ", "hr.priya", TaxRegimeHistory.SOURCE_HR_OVERRIDE,
                "Claims HRA", "ok", 7L, at);

        assertThat(emp.getTaxRegime()).isEqualTo("OLD_REGIME");
        assertThat(h.getFromRegime()).isEqualTo("NEW_REGIME");
        assertThat(h.getToRegime()).isEqualTo("OLD_REGIME");
        assertThat(h.getChangedAt()).isEqualTo(at);
        assertThat(h.getChangedBy()).isEqualTo("hr.priya");
        assertThat(h.getSource()).isEqualTo("HR_OVERRIDE");
        assertThat(h.getReason()).isEqualTo("Claims HRA");
        assertThat(h.getNote()).isEqualTo("ok");
        assertThat(h.getRequestId()).isEqualTo(7L);

        ArgumentCaptor<TaxDeclaration> decl = ArgumentCaptor.forClass(TaxDeclaration.class);
        verify(declarations).save(decl.capture());
        assertThat(decl.getValue().getFinancialYear()).isEqualTo("2026-27");
        assertThat(decl.getValue().getRegime()).isEqualTo("OLD_REGIME");
    }

    @Test
    @DisplayName("works the same on either side of 1 April: the change lands in the financial year of its own date")
    void switchRegime_isNotTiedToAFinancialYear() {
        svc.switchRegime("EMP-1", "OLD_REGIME", "hr", TaxRegimeHistory.SOURCE_HR_OVERRIDE, "r", null, null,
                LocalDateTime.of(2027, 3, 31, 23, 59));
        verify(declarations).findByEmployeeIdAndFinancialYear("EMP-1", "2026-27");

        svc.switchRegime("EMP-1", "NEW_REGIME", "hr", TaxRegimeHistory.SOURCE_HR_OVERRIDE, "r", null, null,
                LocalDateTime.of(2027, 4, 1, 0, 1));
        verify(declarations).findByEmployeeIdAndFinancialYear("EMP-1", "2027-28");
        assertThat(emp.getTaxRegime()).isEqualTo("NEW_REGIME");   // both switches took effect
    }

    @Test
    void switchRegime_onlyTouchesTheDeclarationOfTheYearItIsMadeIn() {
        TaxDeclaration thisYear = new TaxDeclaration();
        thisYear.setRegime("NEW_REGIME");
        when(declarations.findByEmployeeIdAndFinancialYear("EMP-1", "2026-27")).thenReturn(Optional.of(thisYear));

        svc.switchRegime("EMP-1", "OLD_REGIME", "hr", TaxRegimeHistory.SOURCE_HR_OVERRIDE, "r", null, null,
                LocalDateTime.of(2026, 10, 8, 10, 0));

        assertThat(thisYear.getRegime()).isEqualTo("OLD_REGIME");
        verify(declarations, never()).findByEmployeeIdAndFinancialYear("EMP-1", "2025-26");
    }

    @Test
    @DisplayName("switching to the regime the employee is already on changes and records nothing")
    void switchRegime_sameRegime_isANoOp() {
        TaxRegimeHistory h = svc.switchRegime("EMP-1", "NEW_REGIME", "hr", TaxRegimeHistory.SOURCE_HR_OVERRIDE,
                "r", null, null, LocalDateTime.of(2026, 10, 8, 10, 0));

        assertThat(h).isNull();
        verify(employeeRepository, never()).save(any(Employee.class));
        verify(declarations, never()).save(any(TaxDeclaration.class));
        verify(historyRepository, never()).save(any(TaxRegimeHistory.class));
    }

    @Test
    void switchRegime_unknownEmployee_isRejected() {
        when(employeeRepository.findByEmployeeId("EMP-X")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> svc.switchRegime("EMP-X", "OLD_REGIME", "hr", TaxRegimeHistory.SOURCE_HR_OVERRIDE,
                "r", null, null, LocalDateTime.now()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Employee not found");
    }

    @Test
    void switchRegime_invalidRegime_isRejected() {
        assertThatThrownBy(() -> svc.switchRegime("EMP-1", "SOMETHING", "hr", TaxRegimeHistory.SOURCE_HR_OVERRIDE,
                "r", null, null, LocalDateTime.now()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("OLD_REGIME or NEW_REGIME");
        verify(historyRepository, never()).save(any(TaxRegimeHistory.class));
    }

    @Test
    @DisplayName("the employee form's \"Old\" / \"New\" spellings become the canonical regime (payroll only knows OLD_REGIME)")
    void normalize_acceptsTheFormSpellings() {
        assertThat(TaxRegimeService.normalize("Old")).isEqualTo("OLD_REGIME");
        assertThat(TaxRegimeService.normalize(" new ")).isEqualTo("NEW_REGIME");
        assertThat(TaxRegimeService.normalize("OLD_REGIME")).isEqualTo("OLD_REGIME");
        assertThatThrownBy(() -> TaxRegimeService.normalize("Middle")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> TaxRegimeService.normalize(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void currentRegime_isTheNewRegimeWhenNeverSet() {
        emp.setTaxRegime(null);
        assertThat(svc.currentRegime("EMP-1")).isEqualTo("NEW_REGIME");
        emp.setTaxRegime("OLD_REGIME");
        assertThat(svc.currentRegime("EMP-1")).isEqualTo("OLD_REGIME");
        assertThat(svc.currentRegime("EMP-UNKNOWN")).isEqualTo("NEW_REGIME");
    }

    // ── Salary follows the regime: payroll is told, and every screen reads one rule ─────────────────────────────

    @Test
    @DisplayName("a switch tells payroll: one event with who, when, and from/to - so a run still open can be recomputed")
    void switchRegime_publishesTheChangeForPayroll() {
        org.springframework.context.ApplicationEventPublisher publisher = withPublisher();
        LocalDateTime at = LocalDateTime.of(2026, 10, 8, 17, 44, 9);

        svc.switchRegime("EMP-1", "OLD_REGIME", "hr.priya", TaxRegimeHistory.SOURCE_HR_OVERRIDE, "Claims HRA", null, null, at);

        ArgumentCaptor<TaxRegimeChangedEvent> event = ArgumentCaptor.forClass(TaxRegimeChangedEvent.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isEqualTo(new TaxRegimeChangedEvent("EMP-1", "NEW_REGIME", "OLD_REGIME", at, "hr.priya"));
    }

    @Test
    @DisplayName("switching to the regime the employee is already on publishes nothing")
    void switchRegime_noOp_publishesNothing() {
        org.springframework.context.ApplicationEventPublisher publisher = withPublisher();

        svc.switchRegime("EMP-1", "NEW_REGIME", "hr", TaxRegimeHistory.SOURCE_HR_OVERRIDE, "r", null, null, LocalDateTime.now());

        verify(publisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("effectiveRegime is what payroll applies: Old only for OLD_REGIME; a legacy 'Old', blank or null is the New Regime")
    void effectiveRegime_isTheRulePayrollApplies() {
        assertThat(TaxRegimeService.effectiveRegime("OLD_REGIME")).isEqualTo("OLD_REGIME");
        assertThat(TaxRegimeService.effectiveRegime(" old_regime ")).isEqualTo("OLD_REGIME");
        assertThat(TaxRegimeService.effectiveRegime("NEW_REGIME")).isEqualTo("NEW_REGIME");
        assertThat(TaxRegimeService.effectiveRegime("Old")).isEqualTo("NEW_REGIME");   // not recognised: taxed as New today
        assertThat(TaxRegimeService.effectiveRegime("New")).isEqualTo("NEW_REGIME");
        assertThat(TaxRegimeService.effectiveRegime("")).isEqualTo("NEW_REGIME");
        assertThat(TaxRegimeService.effectiveRegime(null)).isEqualTo("NEW_REGIME");
    }

    @Test
    @DisplayName("isUnrecognised flags a value that is on file but is neither regime; null and blank are simply 'not set'")
    void isUnrecognised() {
        assertThat(TaxRegimeService.isUnrecognised("Old")).isTrue();
        assertThat(TaxRegimeService.isUnrecognised("New")).isTrue();
        assertThat(TaxRegimeService.isUnrecognised("Middle")).isTrue();
        assertThat(TaxRegimeService.isUnrecognised("OLD_REGIME")).isFalse();
        assertThat(TaxRegimeService.isUnrecognised(" new_regime ")).isFalse();
        assertThat(TaxRegimeService.isUnrecognised(null)).isFalse();
        assertThat(TaxRegimeService.isUnrecognised("  ")).isFalse();
    }

    @Test
    @DisplayName("an employee stored as a legacy 'Old' can switch to the Old Regime: they are taxed as New today, and the switch fixes the row")
    void legacyOld_canBeSwitchedToTheOldRegime() {
        emp.setTaxRegime("Old");

        TaxRegimeHistory h = svc.switchRegime("EMP-1", "OLD_REGIME", "hr", TaxRegimeHistory.SOURCE_REQUEST_APPROVED,
                "HRA proof", null, 5L, LocalDateTime.of(2026, 10, 8, 10, 0));

        assertThat(h.getFromRegime()).isEqualTo("NEW_REGIME");     // what payroll was applying
        assertThat(emp.getTaxRegime()).isEqualTo("OLD_REGIME");    // now stored in the form payroll reads
    }

    @Test
    void financialYearOf_splitsAtFirstApril() {
        assertThat(TaxRegimeService.financialYearOf(LocalDate.of(2026, 3, 31))).isEqualTo("2025-26");
        assertThat(TaxRegimeService.financialYearOf(LocalDate.of(2026, 4, 1))).isEqualTo("2026-27");
        assertThat(TaxRegimeService.financialYearOf(LocalDate.of(2027, 1, 15))).isEqualTo("2026-27");
        assertThat(TaxRegimeService.financialYearOf(LocalDate.of(2099, 12, 31))).isEqualTo("2099-00");
    }
}
