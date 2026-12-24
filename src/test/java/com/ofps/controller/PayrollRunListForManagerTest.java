package com.ofps.controller;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollApprovalRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** API-BUG-07: a manager lists the pay months, but not what the whole company is paid in them. */
class PayrollRunListForManagerTest {

    private PayrollRunController controller;
    private PayrollRun stored;

    @BeforeEach
    void setUp() {
        stored = new PayrollRun();
        stored.setPeriodLabel("OCT 2026");
        stored.setMonth("October");
        stored.setYear(2026);
        stored.setStatus(PayrollRunStatus.PAID);
        stored.setTotalEmployees(17);
        stored.setTotalGrossPay(new BigDecimal("1118833.00"));
        stored.setTotalDeductions(new BigDecimal("100413.00"));
        stored.setTotalNetPay(new BigDecimal("1018420.00"));

        PayrollRunRepository runs = mock(PayrollRunRepository.class);
        when(runs.findAllOrderByYearDesc()).thenReturn(List.of(stored));
        when(runs.findAll()).thenReturn(List.of(stored));

        controller = new PayrollRunController();
        ReflectionTestUtils.setField(controller, "payrollRunRepository", runs);
        ReflectionTestUtils.setField(controller, "payrollApprovalRepository", mock(PayrollApprovalRepository.class));
        ReflectionTestUtils.setField(controller, "authorizationService",
                new AuthorizationService(null, null, null, null));
    }

    private static Authentication signedInAs(String role) {
        return new UsernamePasswordAuthenticationToken("someone", "x", List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private PayrollRun listedFor(String role) {
        return controller.listRuns(null, signedInAs(role)).getBody().getData().get(0);
    }

    @Test
    @DisplayName("a manager gets the month and its status, without the company's headcount or money")
    void aManagerSeesNoCompanyTotals() {
        PayrollRun seen = listedFor("MANAGER");

        assertThat(seen.getPeriodLabel()).isEqualTo("OCT 2026");
        assertThat(seen.getStatus()).isEqualTo(PayrollRunStatus.PAID);
        assertThat(seen.getTotalEmployees()).isNull();
        assertThat(seen.getTotalGrossPay()).isNull();
        assertThat(seen.getTotalDeductions()).isNull();
        assertThat(seen.getTotalNetPay()).isNull();
        assertThat(stored.getTotalNetPay()).as("the stored run is not changed").isEqualByComparingTo("1018420.00");
    }

    @Test
    @DisplayName("HR and Admin still get the totals")
    void hrAndAdminKeepTheTotals() {
        for (String role : List.of("HR", "ADMIN")) {
            assertThat(listedFor(role).getTotalNetPay()).as(role).isEqualByComparingTo("1018420.00");
            assertThat(listedFor(role).getTotalEmployees()).as(role).isEqualTo(17);
        }
    }
}
