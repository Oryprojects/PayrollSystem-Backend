package com.ofps.service;

import com.ofps.model.AuditLog;
import com.ofps.model.IncomeTaxConfig;
import com.ofps.model.IncomeTaxSlab;
import com.ofps.model.PtSlab;
import com.ofps.repository.AuditLogRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Records every change to a statutory rate, so "who raised the standard deduction, and
 * when" has an answer that does not depend on someone remembering.
 *
 * <p>Writes into the existing {@code audit_log} table under category {@code TAXES} rather
 * than introducing a fourth audit table — the repo already carries three
 * ({@code audit_log}, {@code payroll_audit_log}, {@code attendance_audit_log}) and CLAUDE.md
 * §5 calls that out as something to consolidate, not extend.
 *
 * <p>The details string is the before→after diff in plain language. A ladder edit is a
 * wholesale replace, so a bare "slabs updated" would be useless for the one question
 * anyone actually asks afterwards: what changed?
 */
@Service
@RequiredArgsConstructor
public class TaxAuditService {

    public static final String CATEGORY = "TAXES";

    private final AuditLogRepository auditLogRepository;

    public List<AuditLog> recentChanges() {
        return auditLogRepository.findTop50ByCategoryOrderByTimestampDesc(CATEGORY);
    }

    // ── Recording ─────────────────────────────────────────────────────────────

    /**
     * Prefix marking a change made to a financial year that had already been paid.
     *
     * <p>This is the record that replaces the old hard block (see
     * {@link TaxYearLockService#assertEditable}). Such a change is legitimate — rates do get
     * revised mid-year — but it is the one that can make stored configuration stop describing
     * payslips that were actually issued, so it has to be findable afterwards rather than
     * sitting in the log looking like any other edit.
     */
    private static String paidYearPrefix(boolean paidYear) {
        return paidYear ? "[PAID YEAR — confirmed by user] " : "";
    }

    public void recordIncomeTaxLadder(String regime, String fy,
                                      List<IncomeTaxSlab> before, List<IncomeTaxSlab> after,
                                      String actor, boolean paidYear) {
        write(actor, "INCOME_TAX_SLABS_UPDATED",
                paidYearPrefix(paidYear) + regime + " regime ladder, FY " + fy + " — "
                        + diff(before, after, PtFormat::incomeSlab));
    }

    public void recordPtLadder(String fy, List<PtSlab> before, List<PtSlab> after,
                               String actor, boolean paidYear) {
        write(actor, "PT_SLABS_UPDATED",
                paidYearPrefix(paidYear) + "Professional tax ladder (AP), FY " + fy + " — "
                        + diff(before, after, PtFormat::ptSlab));
    }

    public void recordIncomeTaxConfig(String regime, String fy,
                                      IncomeTaxConfig before, IncomeTaxConfig after,
                                      String actor, boolean paidYear) {
        List<String> changes = new ArrayList<>();
        addChange(changes, "standard deduction",
                before == null ? null : before.getStandardDeduction(), after.getStandardDeduction());
        addChange(changes, "§87A rebate",
                before == null ? null : before.getRebateMax(), after.getRebateMax());
        addChange(changes, "§87A ceiling",
                before == null ? null : before.getRebateCeiling(), after.getRebateCeiling());
        addChange(changes, "cess %",
                before == null ? null : before.getCessPercent(), after.getCessPercent());
        if (before == null || !nz(before.getRebateBasis()).equals(nz(after.getRebateBasis()))) {
            changes.add("rebate basis " + (before == null ? "set to " : nz(before.getRebateBasis()) + " → ")
                    + nz(after.getRebateBasis()));
        }
        if (before == null || !bool(before.getMarginalRelief()).equals(bool(after.getMarginalRelief()))) {
            changes.add("marginal relief " + (Boolean.TRUE.equals(after.getMarginalRelief()) ? "on" : "off"));
        }

        write(actor, "INCOME_TAX_RULES_UPDATED",
                paidYearPrefix(paidYear) + regime + " regime rules, FY " + fy + " — "
                        + (changes.isEmpty() ? "saved with no change" : String.join("; ", changes)));
    }

    public void recordDeductionLimits(String fy,
                                      List<com.ofps.model.IncomeTaxDeduction> before,
                                      List<com.ofps.model.IncomeTaxDeduction> after,
                                      String actor, boolean paidYear) {
        write(actor, "DEDUCTION_LIMITS_UPDATED",
                paidYearPrefix(paidYear) + "Old-Regime deduction limits, FY " + fy + " — "
                        + diff(before, after, PtFormat::deduction));
    }

    public void recordDefaultRegime(String regime, String fy, String actor, boolean paidYear) {
        write(actor, "DEFAULT_REGIME_CHANGED",
                paidYearPrefix(paidYear) + "Default regime for FY " + fy + " set to " + regime
                        + " — employees who already declared a regime keep theirs.");
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private void write(String actor, String action, String details) {
        AuditLog log = new AuditLog();
        log.setUsername(actor == null || actor.isBlank() ? "system" : actor);
        log.setAction(action);
        log.setCategory(CATEGORY);
        log.setDetails(details);
        auditLogRepository.save(log);
    }

    /**
     * A row-by-row before→after summary. Ladders are replaced wholesale and are short
     * (four to seven bands), so rendering both in full is more useful than trying to pair
     * rows up — the bands themselves move when a ladder is restructured.
     */
    private <T> String diff(List<T> before, List<T> after, Function<T, String> fmt) {
        String from = before == null || before.isEmpty() ? "(none)" : join(before, fmt);
        String to   = after  == null || after.isEmpty()  ? "(none)" : join(after, fmt);
        return from.equals(to) ? "saved with no change" : from + "  →  " + to;
    }

    private <T> String join(List<T> rows, Function<T, String> fmt) {
        return rows.stream().map(fmt).reduce((a, b) -> a + ", " + b).orElse("(none)");
    }

    private void addChange(List<String> into, String label, BigDecimal before, BigDecimal after) {
        if (before == null && after == null) return;
        if (before == null) { into.add(label + " set to " + plain(after)); return; }
        if (after == null || before.compareTo(after) != 0) {
            into.add(label + " " + plain(before) + " → " + plain(after));
        }
    }

    private static String nz(String s) { return s == null ? "" : s.trim().toUpperCase(); }
    private static Boolean bool(Boolean b) { return Boolean.TRUE.equals(b); }

    /** Trailing zeros off, so "75000.00" reads as "75000". */
    static String plain(BigDecimal v) {
        return v == null ? "—" : v.stripTrailingZeros().toPlainString();
    }

    /** Row formatters, kept together so both ladders read the same way in the log. */
    static final class PtFormat {
        static String incomeSlab(IncomeTaxSlab s) {
            return band(s.getMinIncome(), s.getMaxIncome()) + " @ " + plain(s.getRatePercent()) + "%";
        }
        static String ptSlab(PtSlab s) {
            return band(s.getMinSalary(), s.getMaxSalary()) + " → " + plain(s.getMonthlyPt());
        }
        static String deduction(com.ofps.model.IncomeTaxDeduction d) {
            // "no cap" and "zero" are different facts; spell the first one out.
            return d.getSection() + " "
                    + (d.getLimitAmount() == null ? "uncapped" : plain(d.getLimitAmount()));
        }
        private static String band(BigDecimal min, BigDecimal max) {
            return plain(min) + "–" + (max == null ? "above" : plain(max));
        }
    }
}
