package com.ofps.service;

import com.ofps.model.Employee;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RaiseEligibilityTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 13);
    private static final RaiseEligibility.Policy DEFAULT = RaiseEligibility.Policy.DEFAULT;

    private Employee e;

    @BeforeEach
    void setUp() {
        e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setName("Asha");
        e.setStatus("Active");
        e.setJoinDate(LocalDate.of(2025, 1, 10));
        e.setReportingManager("manager@oryfolks.com");
    }

    private RaiseEligibility.State state(RaiseEligibility.Policy policy, LocalDate lastRaise, LocalDate today) {
        return RaiseEligibility.evaluate(e, policy, lastRaise, today).state();
    }

    @Test
    void anniversaryModel_dueAYearAfterTheLastRaise() {
        assertThat(state(DEFAULT, LocalDate.of(2025, 12, 21), TODAY)).isEqualTo(RaiseEligibility.State.ELIGIBLE);
        assertThat(state(DEFAULT, LocalDate.of(2025, 11, 21), TODAY)).isEqualTo(RaiseEligibility.State.DUE);
        assertThat(state(DEFAULT, null, TODAY)).isEqualTo(RaiseEligibility.State.DUE);       // no raise since joining
    }

    @Test
    void fixedCycle_dueOnlyInTheAppraisalMonth() {
        RaiseEligibility.Policy april = new RaiseEligibility.Policy(false, RaiseEligibility.FIXED_CYCLE, 4);
        assertThat(state(april, null, TODAY)).isEqualTo(RaiseEligibility.State.ELIGIBLE);
        assertThat(state(april, null, LocalDate.of(2027, 4, 2))).isEqualTo(RaiseEligibility.State.DUE);
    }

    @Test
    void justConfirmedIsDue_andProbationNoticeAndLeaveAreNot() {
        e.setProbationEndDate(TODAY.minusDays(5));
        assertThat(RaiseEligibility.evaluate(e, DEFAULT, null, TODAY).reason()).startsWith("Probation ended on 8 Dec 2026");

        e.setStatus("Probation");
        e.setProbationEndDate(LocalDate.of(2027, 3, 1));
        RaiseEligibility.Result onProbation = RaiseEligibility.evaluate(e, DEFAULT, null, TODAY);
        assertThat(onProbation.raise()).isFalse();
        assertThat(onProbation.extraPay()).isTrue();
        assertThat(onProbation.performancePay()).isFalse();
        assertThat(onProbation.reason()).contains("until 1 Mar 2027");
        e.setRaiseExceptionReason("Retention");
        assertThat(state(DEFAULT, null, TODAY)).isEqualTo(RaiseEligibility.State.EXCEPTION);

        e.setStatus("Notice Period");
        assertThat(RaiseEligibility.evaluate(e, DEFAULT, null, TODAY).extraPay()).isFalse();
        e.setStatus("On Leave");
        assertThat(state(DEFAULT, null, TODAY)).isEqualTo(RaiseEligibility.State.ON_LEAVE);
    }

    @Test
    void internGetsNoRaiseOrPerformancePay_evenWhereTheCompanyAllowsRaisesInProbation() {
        e.setEmploymentType("Intern");
        e.setDesignation("Software Intern");
        RaiseEligibility.Result intern = RaiseEligibility.evaluate(e,
                new RaiseEligibility.Policy(true, RaiseEligibility.ANNIVERSARY, 4), null, TODAY);
        assertThat(intern.state()).isEqualTo(RaiseEligibility.State.INTERN);
        assertThat(intern.raise()).isFalse();
        assertThat(intern.performancePay()).isFalse();
        assertThat(intern.extraPay()).isTrue();
    }

    @Test
    void morningAlerts_tellTheManagerOncePerPerson() {
        Employee far = new Employee();   // on probation: told by the probation review instead
        far.setEmployeeId("EMP-2");
        far.setName("Ravi");
        far.setStatus("Probation");
        far.setProbationEndDate(TODAY.plusDays(90));
        far.setReportingManager("manager@oryfolks.com");

        var employees = mock(com.ofps.repository.EmployeeRepository.class);
        when(employees.findAll()).thenReturn(List.of(e, far));
        var claims = mock(ScheduledJobClaims.class);
        when(claims.claim(anyString())).thenReturn(true, false);
        var notifications = mock(NotificationService.class);
        var mail = mock(EmailService.class);
        var rules = mock(RaiseEligibility.class);
        when(rules.policy()).thenReturn(DEFAULT);
        when(rules.of(e, DEFAULT, TODAY)).thenReturn(RaiseEligibility.evaluate(e, DEFAULT, null, TODAY));
        when(rules.of(e, DEFAULT, TODAY.plusDays(1))).thenReturn(RaiseEligibility.evaluate(e, DEFAULT, null, TODAY));

        RaiseEligibilityAlerts alerts = new RaiseEligibilityAlerts();
        ReflectionTestUtils.setField(alerts, "employeeRepository", employees);
        ReflectionTestUtils.setField(alerts, "eligibility", rules);
        ReflectionTestUtils.setField(alerts, "claims", claims);
        ReflectionTestUtils.setField(alerts, "notifications", notifications);
        ReflectionTestUtils.setField(alerts, "emailService", mail);

        alerts.send(TODAY);
        alerts.send(TODAY.plusDays(1));      // already claimed: nothing new

        verify(mail, times(1)).sendPeopleAlert(eq("manager@oryfolks.com"), contains("1 person"),
                argThat(text -> text.contains("Asha (EMP-1): due for appraisal.") && !text.contains("Ravi")));
        verify(notifications, times(1)).notifyByEmail(eq("manager@oryfolks.com"), any(), anyString(), anyString(),
                eq("PEOPLE_ALERT"), any());
    }
}
