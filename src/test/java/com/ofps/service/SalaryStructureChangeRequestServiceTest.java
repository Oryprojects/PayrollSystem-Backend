package com.ofps.service;

import com.ofps.model.SalaryStructureChangeRequest;
import com.ofps.repository.SalaryStructureChangeRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An Admin's salary-structure change request is decided once. Approving applies the new percentage to the component, so a second
 * approval of the same request (a double click, a second Admin on the same page) must find it already approved and be refused,
 * not apply the change again. Every decision therefore reads the request through the row-locking lookup.
 */
class SalaryStructureChangeRequestServiceTest {

    private SalaryStructureChangeRequestRepository repo;
    private SalaryComponentService components;
    private SalaryStructureChangeRequestService svc;

    private SalaryStructureChangeRequest request(String status) {
        SalaryStructureChangeRequest r = new SalaryStructureChangeRequest();
        r.setComponentCode("HRA");
        r.setRequestedPercentage(new BigDecimal("40"));
        r.setEffectiveFrom(LocalDate.of(2026, 12, 21));
        r.setStatus(status);
        return r;
    }

    @BeforeEach
    void setUp() {
        repo = mock(SalaryStructureChangeRequestRepository.class);
        components = mock(SalaryComponentService.class);
        when(repo.save(any(SalaryStructureChangeRequest.class))).thenAnswer(i -> i.getArgument(0));
        svc = new SalaryStructureChangeRequestService();
        ReflectionTestUtils.setField(svc, "repository", repo);
        ReflectionTestUtils.setField(svc, "salaryComponentService", components);
    }

    @Test
    void approve_appliesTheChangeOnce_andClosesTheRequest() {
        SalaryStructureChangeRequest r = request("PENDING");
        when(repo.lockById(1L)).thenReturn(Optional.of(r));

        SalaryStructureChangeRequest done = svc.approve(1L, "admin2", "ok");

        assertThat(done.getStatus()).isEqualTo("APPROVED");
        assertThat(done.getReviewedBy()).isEqualTo("admin2");
        verify(components, times(1)).applyApprovedPercentageChange(anyString(), any(), any(), anyString());
    }

    @Test
    void approve_aRequestAlreadyApproved_isRefused_andChangesNothing() {
        when(repo.lockById(1L)).thenReturn(Optional.of(request("APPROVED")));

        assertThatThrownBy(() -> svc.approve(1L, "admin2", "ok"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Only a pending request");

        verify(components, never()).applyApprovedPercentageChange(anyString(), any(), any(), anyString());
        verify(repo, never()).save(any());
    }

    @Test
    void everyDecisionTakesTheRowLock() {
        when(repo.lockById(1L)).thenReturn(Optional.of(request("REJECTED")));

        assertThatThrownBy(() -> svc.approve(1L, "admin2", "ok")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> svc.reject(1L, "admin2", "no")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> svc.cancel(1L, "admin1")).isInstanceOf(IllegalStateException.class);

        verify(repo, times(3)).lockById(1L);
        verify(repo, never()).findByIdAndDeletedAtIsNull(anyLong());
    }

    @Test
    void aRequestThatIsGone_isReportedAsNotFound() {
        when(repo.lockById(9L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> svc.reject(9L, "admin2", "no"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not found");
    }
}
