package com.ofps.service;

import com.ofps.model.CompensationRequest;
import com.ofps.model.Employee;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.CompensationRequestRepository;
import com.ofps.repository.SalaryRevisionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The company's re-working of every Monthly Gross under the CTC rule takes effect from a pay month, like a raise: the pay run asks
 * the resolver for a month's gross, and a month before the re-working is paid on the gross in force then.
 */
class CompensationResolverReworkingTest {

    private static final LocalDate DEC = LocalDate.of(2026, 11, 21);
    private static final LocalDate JAN = LocalDate.of(2026, 12, 21);
    private static final LocalDate MAR = LocalDate.of(2027, 2, 21);

    private CompensationRequestRepository requests;
    private SalaryRevisionRepository revisions;
    private CompensationResolver resolver;
    private Employee siva;

    @BeforeEach
    void setUp() {
        requests = mock(CompensationRequestRepository.class);
        revisions = mock(SalaryRevisionRepository.class);
        resolver = new CompensationResolver(requests);
        resolver.setRevisions(revisions);
        when(requests.firstApprovedIncrementAfter(anyString(), any())).thenReturn(Optional.empty());
        when(revisions.findFirstByEmployeeIdAndSourceAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(anyString(), anyString(), any()))
                .thenReturn(Optional.empty());
        siva = new Employee();
        siva.setEmployeeId("EMP-1");
        siva.setSalary(new BigDecimal("92200"));          // re-worked: 11,40,000 / 12 less 1,800 PF and 1,000
        siva.setAnnualCtc(new BigDecimal("1140000"));
    }

    private void reworkedFrom(LocalDate from, String oldGross) {
        SalaryRevision r = new SalaryRevision();
        r.setSource(SalaryRevision.SOURCE_STRUCTURE_RULE);
        r.setEffectiveFrom(from);
        r.setOldSalary(new BigDecimal(oldGross));
        when(revisions.findFirstByEmployeeIdAndSourceAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(eq("EMP-1"),
                eq(SalaryRevision.SOURCE_STRUCTURE_RULE), any())).thenAnswer(i -> {
            LocalDate cycle = i.getArgument(2);
            return from.isAfter(cycle) ? Optional.of(r) : Optional.empty();
        });
    }

    private void raiseFrom(LocalDate from, String oldGross) {
        CompensationRequest raise = new CompensationRequest();
        raise.setKind(CompensationRequest.Kind.INCREMENT);
        raise.setEffectiveFrom(from);
        raise.setOldAnnualCtc(new BigDecimal("1140000"));
        raise.setOldMonthlyGross(new BigDecimal(oldGross));
        when(requests.firstApprovedIncrementAfter(eq("EMP-1"), any())).thenAnswer(i -> {
            LocalDate cycle = i.getArgument(1);
            return from.isAfter(cycle) ? Optional.of(raise) : Optional.empty();
        });
    }

    @Test
    @DisplayName("re-worked from JAN 2027 pay: DEC 2026 is still paid on 95,000, JAN on the 92,200 the record now holds")
    void aMonthBeforeTheReworkingKeepsItsGross() {
        reworkedFrom(JAN, "95000");

        assertThat(resolver.monthlyGrossFor(siva, DEC)).isEqualByComparingTo("95000");
        assertThat(resolver.monthlyGrossFor(siva, JAN)).isEqualByComparingTo("92200");
    }

    @Test
    @DisplayName("a raise after the re-working: before the re-working the old gross, between the two the raise's old gross")
    void aRaiseAfterTheReworking() {
        reworkedFrom(JAN, "95000");
        raiseFrom(MAR, "92200");
        siva.setSalary(new BigDecimal("97200"));          // the raise to 12,00,000 is on the record already

        assertThat(resolver.monthlyGrossFor(siva, DEC)).isEqualByComparingTo("95000");
        assertThat(resolver.monthlyGrossFor(siva, JAN)).isEqualByComparingTo("92200");
        assertThat(resolver.monthlyGrossFor(siva, MAR)).isEqualByComparingTo("97200");
    }

    @Test
    @DisplayName("a raise and the re-working starting in the same month: the month before keeps what was in force then")
    void bothInTheSameMonth() {
        reworkedFrom(JAN, "95000");
        raiseFrom(JAN, "97000");                          // the raise's old gross was already re-written to the rule's

        assertThat(resolver.monthlyGrossFor(siva, DEC)).isEqualByComparingTo("95000");
    }

    @Test
    @DisplayName("with no re-working on record, a raise from before raises kept their gross moves the gross in proportion")
    void anOldRaiseInProportion() {
        CompensationRequest raise = new CompensationRequest();
        raise.setKind(CompensationRequest.Kind.INCREMENT);
        raise.setEffectiveFrom(JAN);
        raise.setOldAnnualCtc(new BigDecimal("950000"));
        when(requests.firstApprovedIncrementAfter(eq("EMP-1"), eq(DEC))).thenReturn(Optional.of(raise));
        siva.setSalary(new BigDecimal("95000"));

        assertThat(resolver.monthlyGrossFor(siva, DEC)).isEqualByComparingTo("79166.67");   // 95,000 x 9,50,000 / 11,40,000
    }
}
