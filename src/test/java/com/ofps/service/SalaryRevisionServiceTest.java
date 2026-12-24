package com.ofps.service;

import com.ofps.model.SalaryRevision;
import com.ofps.repository.SalaryRevisionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SalaryRevisionServiceTest {

    @Mock private SalaryRevisionRepository repository;
    @InjectMocks private SalaryRevisionService service;

    @Test
    void noRowWrittenWhenNeitherSalaryNorCtcChanged() {
        service.record("EMP-001", bd(45000.0), bd(45000.0), bd(540000.0), bd(540000.0), "hr.jane", null);
        verify(repository, never()).save(any());
    }

    @Test
    void rowWrittenWhenSalaryChanges() {
        when(repository.save(any(SalaryRevision.class))).thenAnswer(i -> i.getArgument(0));
        ArgumentCaptor<SalaryRevision> captor = ArgumentCaptor.forClass(SalaryRevision.class);

        service.record("EMP-001", bd(45000.0), bd(50000.0), bd(540000.0), bd(540000.0), "hr.jane", "Annual increment");

        verify(repository).save(captor.capture());
        SalaryRevision saved = captor.getValue();
        assertThat(saved.getEmployeeId()).isEqualTo("EMP-001");
        assertThat(saved.getOldSalary()).isEqualByComparingTo(BigDecimal.valueOf(45000.0));
        assertThat(saved.getNewSalary()).isEqualByComparingTo(BigDecimal.valueOf(50000.0));
        assertThat(saved.getChangedBy()).isEqualTo("hr.jane");
        assertThat(saved.getReason()).isEqualTo("Annual increment");
    }

    @Test
    void rowWrittenWhenOnlyCtcChanges() {
        when(repository.save(any(SalaryRevision.class))).thenAnswer(i -> i.getArgument(0));
        service.record("EMP-001", bd(45000.0), bd(45000.0), bd(540000.0), bd(600000.0), "admin", null);
        verify(repository).save(any(SalaryRevision.class));
    }

    @Test
    void nullChangedByDefaultsToSystem() {
        when(repository.save(any(SalaryRevision.class))).thenAnswer(i -> i.getArgument(0));
        ArgumentCaptor<SalaryRevision> captor = ArgumentCaptor.forClass(SalaryRevision.class);

        service.record("EMP-001", null, bd(40000.0), null, null, null, null);

        verify(repository).save(captor.capture());
        assertThat(captor.getValue().getChangedBy()).isEqualTo("system");
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }

    @Test
    void listForEmployeeDelegatesToRepository() {
        service.listForEmployee("EMP-001");
        verify(repository).findByEmployeeIdOrderByChangedAtDesc("EMP-001");
    }
}
