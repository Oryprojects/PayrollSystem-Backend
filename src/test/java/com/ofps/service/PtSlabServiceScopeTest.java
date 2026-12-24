package com.ofps.service;

import com.ofps.common.ConfigScope;
import com.ofps.model.PtSlab;
import com.ofps.repository.PtSlabRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Inside a request or payroll computation the PT ladder is loaded once and matched in memory. That must give the
 * same answer as the repository query it replaces (min <= salary, max null or >= salary, highest min wins).
 */
class PtSlabServiceScopeTest {

    private static PtSlab slab(String min, String max, String pt) {
        PtSlab s = new PtSlab();
        s.setMinSalary(new BigDecimal(min));
        s.setMaxSalary(max == null ? null : new BigDecimal(max));
        s.setMonthlyPt(new BigDecimal(pt));
        s.setStateCode("AP");
        s.setFinancialYear("2026-27");
        s.setActive(true);
        return s;
    }

    private final List<PtSlab> ladder = List.of(
            slab("0", "15000", "0"), slab("15001", "20000", "150"), slab("20001", null, "200"));

    private PtSlabRepository repo() {
        PtSlabRepository repo = mock(PtSlabRepository.class);
        when(repo.findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc("AP", "2026-27", true)).thenReturn(ladder);
        when(repo.findMatchingSlab(eq("AP"), eq("2026-27"), org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            BigDecimal g = inv.getArgument(2);
            return ladder.stream()
                    .filter(s -> s.getMinSalary().compareTo(g) <= 0 && (s.getMaxSalary() == null || s.getMaxSalary().compareTo(g) >= 0))
                    .reduce((a, b) -> b);                       // ascending list: the last match has the highest min
        });
        when(repo.findDistinctFinancialYears("AP")).thenReturn(List.of("2026-27"));
        return repo;
    }

    @Test
    void inMemoryMatchGivesTheSameAmountAsTheRepositoryQuery() {
        PtSlabService svc = new PtSlabService(repo(), mock(TaxYearLockService.class), mock(TaxAuditService.class));
        for (String gross : List.of("0", "14999.99", "15000", "15001", "19999", "20000", "20001", "95000", "250000")) {
            BigDecimal g = new BigDecimal(gross);
            BigDecimal viaQuery = svc.computePtForSalary(g, "2026-27");
            BigDecimal inScope = ConfigScope.run(() -> svc.computePtForSalary(g, "2026-27"));
            assertThat(inScope).as("PT for gross " + gross).isEqualByComparingTo(viaQuery);
        }
    }

    @Test
    void theLadderIsReadOncePerScopeNotOncePerEmployee() {
        PtSlabRepository repo = repo();
        PtSlabService svc = new PtSlabService(repo, mock(TaxYearLockService.class), mock(TaxAuditService.class));

        ConfigScope.run(() -> {
            for (int i = 0; i < 13; i++) svc.computePtForSalary(new BigDecimal(60000 + i), "2026-27");
        });

        verify(repo, times(1)).findByStateCodeAndFinancialYearAndActiveOrderByMinSalaryAsc("AP", "2026-27", true);
        verify(repo, never()).findMatchingSlab(anyString(), anyString(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void outsideAScopeTheRepositoryQueryIsStillUsed() {
        PtSlabRepository repo = repo();
        PtSlabService svc = new PtSlabService(repo, mock(TaxYearLockService.class), mock(TaxAuditService.class));
        svc.computePtForSalary(new BigDecimal("30000"), "2026-27");
        verify(repo, atLeastOnce()).findMatchingSlab(eq("AP"), eq("2026-27"), org.mockito.ArgumentMatchers.any());
    }
}
