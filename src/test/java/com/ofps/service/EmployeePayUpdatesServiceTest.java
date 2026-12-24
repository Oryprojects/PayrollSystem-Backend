package com.ofps.service;

import com.ofps.dto.EmployeePayUpdateView;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
import com.ofps.model.CompensationRequest.Status;
import com.ofps.model.SalaryRevision;
import com.ofps.repository.CompensationRequestRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Pay Updates: the employee's salary changes and the one-off payments HR approved for them, newest first. */
class EmployeePayUpdatesServiceTest {

    private EmployeePayUpdatesService service;
    private SalaryRevisionService revisions;
    private CompensationRequestRepository requests;
    private CompensationStructure structure;

    @BeforeEach
    void setUp() {
        service = new EmployeePayUpdatesService();
        revisions = mock(SalaryRevisionService.class);
        requests = mock(CompensationRequestRepository.class);
        structure = mock(CompensationStructure.class);
        ReflectionTestUtils.setField(service, "salaryRevisions", revisions);
        ReflectionTestUtils.setField(service, "requests", requests);
        ReflectionTestUtils.setField(service, "structure", structure);
        // the NOV 2026 payslip (cycle opening 21 Oct, the month these raises and payments are for) is out
        ReflectionTestUtils.setField(service, "news", PayNewsFixture.of(PayNewsFixture.showing("EMP-1",
                PayNewsFixture.out("EMP-1", "November", 2026)), requests));
        when(structure.labelOf(any(), any())).thenAnswer(i -> "label of " + i.getArgument(0));
    }

    private SalaryRevision raise(long id, LocalDateTime at) {
        SalaryRevision r = new SalaryRevision();
        r.setId(id);
        r.setEmployeeId("EMP-1");
        r.setSource(SalaryRevision.SOURCE_INCREMENT);
        r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        r.setOldSalary(new BigDecimal("60000"));
        r.setNewSalary(new BigDecimal("75000"));
        r.setChangedAt(at);
        return r;
    }

    private CompensationRequest payment(long id, Kind kind, String amount, Status status, LocalDateTime decided) {
        CompensationRequest r = new CompensationRequest();
        r.setId(id);
        r.setEmployeeId("EMP-1");
        r.setKind(kind);
        r.setPayType(kind == Kind.BONUS ? "FESTIVAL_BONUS" : null);
        r.setAmount(amount == null ? null : new BigDecimal(amount));
        r.setEffectiveFrom(LocalDate.of(2026, 10, 21));
        r.setStatus(status);
        r.setReason("a private reason");
        r.setReviewedAt(decided);
        r.setCreatedAt(decided);
        return r;
    }

    @Test
    @DisplayName("salary changes and payments are one list, newest first")
    void oneListNewestFirst() {
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of(
                raise(2, LocalDateTime.of(2026, 10, 20, 10, 0)), raise(1, LocalDateTime.of(2026, 4, 1, 10, 0))));
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any())).thenReturn(List.of(
                payment(7, Kind.BONUS, "10000", Status.APPLIED, LocalDateTime.of(2026, 10, 25, 10, 0)),
                payment(8, Kind.ARREARS, "5000", Status.APPROVED, LocalDateTime.of(2026, 6, 1, 10, 0))));

        List<EmployeePayUpdateView> shown = service.forEmployee("EMP-1");

        assertThat(shown).extracting(EmployeePayUpdateView::id).containsExactly("REQ-7", "REV-2", "REQ-8", "REV-1");
    }

    @Test
    @DisplayName("only payments HR approved are asked for: approved and waiting, or already a line in a run")
    void onlyApprovedAndApplied() {
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of());
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any())).thenReturn(List.of());

        service.forEmployee("EMP-1");

        verify(requests).findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull("EMP-1",
                CompensationRequestRepository.ADJUSTMENT_KINDS, List.of(Status.APPROVED, Status.APPLIED));
    }

    @Test
    @DisplayName("a payment is named by its pay type; one of nothing is not an update")
    void titleAndZeroAmounts() {
        when(revisions.listForEmployee("EMP-1")).thenReturn(List.of());
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-1"), any(), any())).thenReturn(List.of(
                payment(7, Kind.BONUS, "10000", Status.APPROVED, LocalDateTime.of(2026, 10, 25, 10, 0)),
                payment(8, Kind.ARREARS, "0", Status.APPROVED, LocalDateTime.of(2026, 10, 24, 10, 0)),
                payment(9, Kind.BONUS, null, Status.APPROVED, LocalDateTime.of(2026, 10, 23, 10, 0))));

        List<EmployeePayUpdateView> shown = service.forEmployee("EMP-1");

        assertThat(shown).singleElement().satisfies(v -> {
            assertThat(v.id()).isEqualTo("REQ-7");
            assertThat(v.title()).isEqualTo("label of FESTIVAL_BONUS");
            assertThat(v.toString()).doesNotContain("private reason");
        });
    }

    @Test
    @DisplayName("an employee with nothing has an empty list")
    void empty() {
        when(revisions.listForEmployee("EMP-2")).thenReturn(List.of());
        when(requests.findByEmployeeIdAndKindInAndStatusInAndDeletedAtIsNull(eq("EMP-2"), any(), any())).thenReturn(List.of());

        assertThat(service.forEmployee("EMP-2")).isEmpty();
    }
}
