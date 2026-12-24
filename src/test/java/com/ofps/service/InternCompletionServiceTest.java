package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.EmployeeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The move to Full-Time that happens by itself when an internship ends. The default cycle runs 21st to 20th. */
class InternCompletionServiceTest {

    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final CompensationRequestRepository requests = mock(CompensationRequestRepository.class);
    private final SalaryIncrementService increments = mock(SalaryIncrementService.class);
    private final PayableCycles payable = mock(PayableCycles.class);
    private final Map<LocalDate, PayrollRun> runs = new LinkedHashMap<>();
    private final InternCompletionService service = new InternCompletionService();
    private Employee intern;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "employeeRepository", employees);
        ReflectionTestUtils.setField(service, "requests", requests);
        ReflectionTestUtils.setField(service, "incrementService", increments);
        ReflectionTestUtils.setField(service, "payableCycles", payable);
        when(payable.runsByCycleStart()).thenReturn(runs);
        when(requests.saveAndFlush(any(CompensationRequest.class))).thenAnswer(i -> i.getArgument(0));

        intern = new Employee();
        intern.setEmployeeId("EMP-I");
        intern.setName("Intern");
        intern.setStatus("Probation");
        intern.setEmploymentType("Intern");
        intern.setDesignation("Intern");
        intern.setSalary(new BigDecimal("8000.00"));
        intern.setAnnualCtc(new BigDecimal("96000.00"));
        intern.setJoinDate(LocalDate.of(2026, 2, 24));
        intern.setInternshipEndDate(LocalDate.of(2026, 5, 24));
        intern.setProbationMonths(6);
        intern.setProbationEndDate(LocalDate.of(2026, 8, 24));
        intern.setFullTimeDesignation("Software Engineer");
        intern.setFullTimeMonthlyGross(new BigDecimal("20000.00"));
        when(employees.findAll()).thenReturn(java.util.List.of(intern));
    }

    private CompensationRequest moved() {
        ArgumentCaptor<CompensationRequest> request = ArgumentCaptor.forClass(CompensationRequest.class);
        verify(increments).apply(request.capture(), eq("system"));
        return request.getValue();
    }

    @Test
    @DisplayName("once the first cycle after the internship starts, the intern moves on the role and pay entered at joining")
    void movesFromTheFirstCycleAfterTheInternship() {
        assertThat(service.completeDue(LocalDate.of(2026, 6, 21))).containsExactly("EMP-I");

        CompensationRequest r = moved();
        assertThat(r.getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 6, 21));   // the internship's last day falls in the cycle before
        assertThat(r.getStatus()).isEqualTo(CompensationRequest.Status.APPROVED);
        assertThat(r.getPayType()).isEqualTo("INTERN_CONVERSION");
        assertThat(r.getNewDesignation()).isEqualTo("Software Engineer");
        assertThat(r.getOldMonthlyGross()).isEqualByComparingTo("8000");
        assertThat(r.getNewMonthlyGross()).isEqualByComparingTo("20000");
        assertThat(r.getNewAnnualCtc()).isEqualByComparingTo("263520");   // 12 x (gross + employer PF + 1,000)
    }

    @Test
    @DisplayName("nothing happens before that cycle starts")
    void waitsForTheCycle() {
        assertThat(service.completeDue(LocalDate.of(2026, 6, 20))).isEmpty();
        verify(increments, never()).apply(any(CompensationRequest.class), any());
    }

    @Test
    @DisplayName("an internship ending on the eve of a cycle moves from that cycle")
    void endingOnACycleEve() {
        assertThat(InternCompletionService.firstCycleAfter(LocalDate.of(2026, 5, 20))).isEqualTo(LocalDate.of(2026, 5, 21));
        assertThat(InternCompletionService.firstCycleAfter(LocalDate.of(2026, 5, 21))).isEqualTo(LocalDate.of(2026, 6, 21));
    }

    @Test
    @DisplayName("months already signed off on the intern's pay stay paid as they were")
    void startsAfterASignedOffMonth() {
        PayrollRun paid = new PayrollRun();
        paid.setCycleStart(LocalDate.of(2026, 6, 21));
        paid.setStatus(PayrollRunStatus.PAID);
        runs.put(paid.getCycleStart(), paid);

        service.completeDue(LocalDate.of(2026, 7, 21));

        assertThat(moved().getEffectiveFrom()).isEqualTo(LocalDate.of(2026, 7, 21));
    }

    @Test
    @DisplayName("an intern with no role and pay entered, or with a proposal waiting for HR, is left to people")
    void leftAlone() {
        when(requests.pendingIncrementFor("EMP-I")).thenReturn(Optional.of(new CompensationRequest()));
        assertThat(service.completeDue(LocalDate.of(2026, 12, 1))).isEmpty();

        when(requests.pendingIncrementFor("EMP-I")).thenReturn(Optional.empty());
        intern.setFullTimeMonthlyGross(null);
        assertThat(service.completeDue(LocalDate.of(2026, 12, 1))).isEmpty();
    }

    @Test
    @DisplayName("someone who has left is not moved")
    void notALeaver() {
        intern.setStatus("Inactive");

        assertThat(service.completeDue(LocalDate.of(2026, 12, 1))).isEmpty();
    }
}
