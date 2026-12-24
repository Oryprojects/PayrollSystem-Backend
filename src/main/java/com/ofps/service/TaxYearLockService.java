package com.ofps.service;

import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollRunRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.Month;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides whether a financial year's statutory rates may still be edited.
 *
 * <p>A PAID payroll run is terminal and immutable, and it was computed against the rates
 * that were in force at the time. Editing those rates afterwards does not recompute
 * anything — it just makes the stored configuration stop describing the payslips that were
 * actually issued under it. The next reissued payslip, Form 16, or statutory report would
 * then be restated under rates nobody was ever paid against.
 *
 * <p>So once a year has a PAID run, its ladder freezes. The rate change belongs to the
 * next financial year, which is exactly what the carry-forward in
 * {@link IncomeTaxConfigService#effectiveYear} makes cheap to do.
 */
@Service
@RequiredArgsConstructor
public class TaxYearLockService {

    private final PayrollRunRepository payrollRunRepository;

    /**
     * The financial year a run belongs to.
     *
     * <p>Prefers the FSM date fields; {@code month}/{@code year} are marked legacy on
     * {@link PayrollRun} and are only consulted when a run predates them.
     */
    static String financialYearOf(PayrollRun run) {
        LocalDate d = run.getPayDate() != null ? run.getPayDate() : run.getCycleEnd();
        if (d != null) return IncomeTaxConfigService.financialYearOf(d);

        if (run.getYear() != null && run.getMonth() != null) {
            Month m = parseMonth(run.getMonth());
            if (m != null) {
                return IncomeTaxConfigService.financialYearOf(
                        LocalDate.of(run.getYear(), m, 1));
            }
        }
        return null;   // undatable run — cannot lock a year on it
    }

    /** Accepts "JAN", "JANUARY", "January" — the spellings the legacy field was written with. */
    private static Month parseMonth(String raw) {
        String s = raw.trim().toUpperCase();
        for (Month m : Month.values()) {
            if (m.name().equals(s) || m.name().startsWith(s) && s.length() >= 3) return m;
        }
        return null;
    }

    /** PAID runs grouped by the financial year they fall in. */
    private Map<String, List<PayrollRun>> paidRunsByYear() {
        Map<String, List<PayrollRun>> byYear = new LinkedHashMap<>();
        for (PayrollRun run : payrollRunRepository.findByStatus(PayrollRunStatus.PAID)) {
            String fy = financialYearOf(run);
            if (fy != null) byYear.computeIfAbsent(fy, k -> new java.util.ArrayList<>()).add(run);
        }
        return byYear;
    }

    public boolean isLocked(String financialYear) {
        return !paidRunsByYear().getOrDefault(financialYear, List.of()).isEmpty();
    }

    /**
     * Why a year is locked, phrased for an admin who is about to be told they cannot save.
     * Returns null when the year is editable.
     */
    public String lockReason(String financialYear) {
        List<PayrollRun> paid = paidRunsByYear().getOrDefault(financialYear, List.of());
        if (paid.isEmpty()) return null;

        String periods = paid.stream()
                .map(r -> r.getPeriodLabel() != null ? r.getPeriodLabel()
                        : (r.getMonth() + " " + r.getYear()))
                .distinct()
                .sorted()
                .limit(4)
                .reduce((a, b) -> a + ", " + b)
                .orElse("");
        String more = paid.size() > 4 ? " and " + (paid.size() - 4) + " more" : "";

        return "FY " + financialYear + " has already been paid — "
                + paid.size() + " payroll run" + (paid.size() == 1 ? "" : "s")
                + " went out under these rates (" + periods + more + "). "
                + "Changing them will not recompute those payslips, but anything regenerated "
                + "later — a reissued payslip, Form 16, a statutory report — will show the new "
                + "figures. If the change only applies going forward, put it on the next "
                + "financial year instead.";
    }

    /**
     * Gate a rate change on a year that may already have been paid. Call BEFORE any write.
     *
     * <p>A closed year is a <em>speed bump, not a wall</em>. The first build made it a wall —
     * any year with a paid run refused all edits — and that turned out to be wrong twice
     * over. Practically, it made the feature unusable: a Finance Act normally lands partway
     * through a year that is already part-paid, so the year an admin actually needs to change
     * is precisely the one that was frozen. And in principle, a rate revision that applies
     * within a running financial year is a legitimate, real operation; refusing it in the UI
     * does not prevent it, it just moves it to hand-written SQL, where there is no validation
     * and no audit trail.
     *
     * <p>So the guarantee here is narrower and more honest: a change to a paid year cannot
     * happen <em>by accident</em>, and never happens <em>unrecorded</em>. The caller must pass
     * an explicit acknowledgement, which the UI only sets after the admin confirms a dialog
     * naming the runs involved.
     *
     * @param acknowledged the caller has confirmed they understand the year is already paid
     */
    public void assertEditable(String financialYear, boolean acknowledged) {
        String reason = lockReason(financialYear);
        if (reason != null && !acknowledged) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, reason);
        }
    }
}
