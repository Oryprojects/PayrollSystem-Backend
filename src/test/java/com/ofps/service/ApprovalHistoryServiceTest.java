package com.ofps.service;

import com.ofps.model.ApprovalHistory;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The approval ledger's own rules.
 *
 * <p>Every approve/reject endpoint in OFPS funnels through
 * {@link ApprovalHistoryService#record}, so these are the guarantees the whole feature
 * rests on: a rejection cannot be recorded without a reason, an approval's reason is kept
 * when given, and a decision stays readable afterwards regardless of what happens to the
 * entity it was about.
 */
class ApprovalHistoryServiceTest {

    private ApprovalLedgerFixture ledger;
    private ApprovalHistoryService svc;

    @BeforeEach
    void setUp() {
        ledger = new ApprovalLedgerFixture();
        svc    = ledger.service();
    }

    // ── The rule the table exists to enforce ─────────────────────────────────

    @Test
    @DisplayName("a rejection without a reason is refused — blank, whitespace and null alike")
    void rejectionRequiresReason() {
        for (String noReason : new String[] { null, "", "   ", "\t\n" }) {
            assertThatThrownBy(() -> svc.record(Domain.INVESTMENT_PROOF, "1", "Salary Advance",
                    Decision.REJECTED, noReason, "detail", "admin", "ADMIN"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("rejection reason is required");
        }
        assertThat(ledger.rows())
                .as("a refused rejection must not leave a half-written row behind")
                .isEmpty();
    }

    @Test
    @DisplayName("taking back an approval needs a reason too — blank, whitespace and null alike — and a refusal leaves no row")
    void reversalRequiresReason() {
        for (String noReason : new String[] { null, "", "   ", "\t\n" }) {
            assertThatThrownBy(() -> svc.record(Domain.COMPENSATION_REQUEST, "1", "Increment",
                    Decision.REVOKED, noReason, "detail", "hr.sam", "HR"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("A reason is required");
        }
        assertThat(ledger.rows()).isEmpty();
    }

    @Test
    @DisplayName("a reversal with a reason is kept, trimmed, and reads 'Revoked' in the feed")
    void reversalIsRecorded() {
        svc.record(Domain.COMPENSATION_REQUEST, "1", "Increment", Decision.REVOKED, "  Wrong person  ", "d", "hr.sam", "HR");

        assertThat(svc.feed(List.of(Domain.COMPENSATION_REQUEST), null, 10)).singleElement().satisfies(m -> {
            assertThat(m.get("decision")).isEqualTo("Revoked");
            assertThat(m.get("reason")).isEqualTo("Wrong person");
            assertThat(m.get("decidedBy")).isEqualTo("hr.sam");
        });
    }

    @Test
    @DisplayName("an approval needs no reason, but keeps one when given")
    void approvalReasonIsOptionalButRecorded() {
        svc.record(Domain.INVESTMENT_PROOF, "1", "Salary Advance",
                Decision.APPROVED, null, "₹50,000", "admin", "ADMIN");
        svc.record(Domain.INVESTMENT_PROOF, "2", "Salary Advance",
                Decision.APPROVED, "Verified against the payslip", "₹20,000", "admin", "ADMIN");

        assertThat(ledger.rows()).hasSize(2);
        assertThat(ledger.rows().get(0).getReason()).isNull();
        assertThat(ledger.rows().get(1).getReason()).isEqualTo("Verified against the payslip");
    }

    @Test
    @DisplayName("reasons are trimmed, and a whitespace-only approval note is stored as null")
    void reasonIsNormalised() {
        svc.record(Domain.INVESTMENT_PROOF, "1", "L", Decision.APPROVED, "   ", "d", "admin", "ADMIN");
        svc.record(Domain.INVESTMENT_PROOF, "2", "L", Decision.REJECTED, "  EMI too high  ", "d", "admin", "ADMIN");

        assertThat(ledger.rows().get(0).getReason()).isNull();
        assertThat(ledger.rows().get(1).getReason()).isEqualTo("EMI too high");
    }

    // ── Attribution ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("an unattributed decision is labelled, not dropped — decided_by is NOT NULL")
    void missingActorIsLabelled() {
        svc.record(Domain.PROFILE_UPDATE, "1", "Phone",
                Decision.APPROVED, null, "d", null, "ADMIN");
        svc.record(Domain.PROFILE_UPDATE, "2", "Phone",
                Decision.APPROVED, null, "d", "  ", "ADMIN");

        assertThat(ledger.rows()).allSatisfy(h ->
                assertThat(h.getDecidedBy()).isEqualTo("unknown"));
    }

    @Test
    @DisplayName("over-long labels are truncated rather than blowing up the insert")
    void overlongFieldsAreTruncated() {
        String huge = "x".repeat(500);
        svc.record(Domain.INVESTMENT_PROOF, "1", huge, huge, huge,
                Decision.APPROVED, null, huge, huge, "ADMIN");

        ApprovalHistory h = ledger.rows().get(0);
        assertThat(h.getEntityLabel()).hasSize(255);        // VARCHAR(255)
        assertThat(h.getSubjectEmployeeId()).hasSize(50);   // VARCHAR(50)
        assertThat(h.getSubjectName()).hasSize(150);        // VARCHAR(150)
        assertThat(h.getDecidedBy()).hasSize(150);          // VARCHAR(150)
        assertThat(h.getDetail())
                .as("detail is TEXT — it must NOT be truncated")
                .hasSize(500);
    }

    // ── Reading it back ──────────────────────────────────────────────────────

    @Test
    @DisplayName("feed returns newest first and filters by domain")
    void feedIsNewestFirstAndDomainScoped() {
        svc.record(Domain.INVESTMENT_PROOF, "1", "L", Decision.APPROVED, null, "first", "admin", "ADMIN");
        svc.record(Domain.PROFILE_UPDATE, "2", "P", Decision.APPROVED, null, "second", "admin", "ADMIN");
        svc.record(Domain.INVESTMENT_PROOF, "3", "L", Decision.REJECTED, "no", "third", "admin", "ADMIN");

        List<Map<String, Object>> loans = svc.feed(List.of(Domain.INVESTMENT_PROOF), null, 100);
        assertThat(loans).hasSize(2);
        assertThat(loans.get(0).get("detail")).isEqualTo("third");
        assertThat(loans.get(1).get("detail")).isEqualTo("first");
    }

    @Test
    @DisplayName("feed narrows to one actor, case-insensitively")
    void feedFiltersByActor() {
        svc.record(Domain.INVESTMENT_PROOF, "1", "L", Decision.APPROVED, null, "mine", "Admin.Raj", "ADMIN");
        svc.record(Domain.INVESTMENT_PROOF, "2", "L", Decision.APPROVED, null, "theirs", "someone.else", "ADMIN");

        assertThat(svc.feed(List.of(Domain.INVESTMENT_PROOF), "admin.raj", 100))
                .singleElement()
                .satisfies(m -> assertThat(m.get("detail")).isEqualTo("mine"));
    }

    @Test
    @DisplayName("an empty domain list returns nothing rather than everything")
    void emptyDomainsReturnsNothing() {
        svc.record(Domain.INVESTMENT_PROOF, "1", "L", Decision.APPROVED, null, "d", "admin", "ADMIN");

        assertThat(svc.feed(List.of(), null, 100)).isEmpty();
        assertThat(svc.feed(null, null, 100)).isEmpty();
    }

    @Test
    @DisplayName("limit is capped and a non-positive limit falls back to the default")
    void limitIsClamped() {
        for (int i = 0; i < 5; i++) {
            svc.record(Domain.INVESTMENT_PROOF, String.valueOf(i), "L",
                    Decision.APPROVED, null, "d", "admin", "ADMIN");
        }
        assertThat(svc.feed(List.of(Domain.INVESTMENT_PROOF), null, 2)).hasSize(2);
        assertThat(svc.feed(List.of(Domain.INVESTMENT_PROOF), null, 0)).hasSize(5);   // default 100
        assertThat(svc.feed(List.of(Domain.INVESTMENT_PROOF), null, -1)).hasSize(5);
    }

    @Test
    @DisplayName("decision is rendered title-case for the badge the panels draw")
    void decisionIsTitleCased() {
        svc.record(Domain.INVESTMENT_PROOF, "1", "L", Decision.APPROVED, null, "d", "admin", "ADMIN");
        svc.record(Domain.INVESTMENT_PROOF, "2", "L", Decision.REJECTED, "no", "d", "admin", "ADMIN");
        svc.record(Domain.PAYROLL_DEPARTMENT, "3", "JUL 2026", Decision.RESET, null, "d", "hr", "HR");

        assertThat(svc.feed(List.of(Domain.values()), null, 100))
                .extracting(m -> m.get("decision"))
                .containsExactly("Reset", "Rejected", "Approved");
    }

    // ── Why this is a ledger and not a column ────────────────────────────────

    @Test
    @DisplayName("the full trail for one request survives being decided more than once")
    void trailKeepsEverySuccessiveDecision() {
        // A department rejected, reset, then approved. On the live row this is ONE record
        // that ends up saying "APPROVED" with a null rejection reason — the objection and
        // the reset are both gone. The trail keeps all three.
        svc.record(Domain.PAYROLL_DEPARTMENT, "run-1", "JUL 2026",
                Decision.REJECTED, "LOP wrong for Sales", "Department: Sales", "manager.raj", "MANAGER");
        svc.record(Domain.PAYROLL_DEPARTMENT, "run-1", "JUL 2026",
                Decision.RESET, "Re-synced from HRMS", "Department: Sales", "hr.priya", "HR");
        svc.record(Domain.PAYROLL_DEPARTMENT, "run-1", "JUL 2026",
                Decision.APPROVED, null, "Department: Sales", "manager.raj", "MANAGER");

        List<Map<String, Object>> trail = svc.trailFor(Domain.PAYROLL_DEPARTMENT, "run-1");

        assertThat(trail).hasSize(3);
        assertThat(trail).extracting(m -> m.get("decision"))
                .containsExactly("Approved", "Reset", "Rejected");
        assertThat(trail.get(2).get("reason"))
                .as("the original objection is still readable after the reset cleared it")
                .isEqualTo("LOP wrong for Sales");
        assertThat(trail.get(1).get("decidedBy")).isEqualTo("hr.priya");
    }

    @Test
    @DisplayName("an employee can read every decision made about their own requests")
    void employeeTrailIsScopedToTheSubject() {
        svc.record(Domain.INVESTMENT_PROOF, "1", "Salary Advance", "EMP-001", "Arjun Sharma",
                Decision.REJECTED, "EMI exceeds policy", "₹90,000", "admin", "ADMIN");
        svc.record(Domain.PROFILE_UPDATE, "2", "Phone", "EMP-001", "Arjun Sharma",
                Decision.APPROVED, null, "Phone change", "admin", "ADMIN");
        svc.record(Domain.INVESTMENT_PROOF, "3", "Salary Advance", "EMP-002", "Priya N",
                Decision.APPROVED, null, "₹10,000", "admin", "ADMIN");

        List<Map<String, Object>> mine = svc.trailForEmployee("EMP-001");

        assertThat(mine).hasSize(2);
        assertThat(mine).extracting(m -> m.get("employeeName")).containsOnly("Arjun Sharma");
        assertThat(mine.get(1).get("reason"))
                .as("the employee sees WHY it was turned down, not just that it was")
                .isEqualTo("EMI exceeds policy");
    }
}
