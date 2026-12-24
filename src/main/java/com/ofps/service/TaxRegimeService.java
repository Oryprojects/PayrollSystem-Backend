package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.TaxDeclaration;
import com.ofps.model.TaxRegimeHistory;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.TaxDeclarationRepository;
import com.ofps.repository.TaxRegimeHistoryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * The one place an employee's tax regime actually changes.
 *
 * <p>The regime is a standing choice on the employee ({@code employees.tax_regime}) - it is NOT tied to a financial
 * year. A switch, made whenever it is made, applies from the next payroll run - a run already computed but not yet
 * approved is recomputed for the employee at once ({@link TaxRegimePayrollSync}); months already paid are not touched.
 * Every switch is stamped in {@code tax_regime_history} with the moment it took effect, who made it and why, so the
 * current regime always comes with "since when" and the earlier ones with theirs.
 *
 * <p>Both ways in - HR approving an employee's request, and HR/Admin overriding from the profile - come through
 * {@link #switchRegime}, so they cannot record the change differently.
 */
@Service
public class TaxRegimeService {

    public static final String OLD_REGIME = "OLD_REGIME";
    public static final String NEW_REGIME = "NEW_REGIME";

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private TaxDeclarationRepository taxDeclarationRepository;
    @Autowired private TaxRegimeHistoryRepository historyRepository;
    // Tells payroll that the regime changed. Optional so the service can be built by hand in a unit test.
    @Autowired(required = false) private ApplicationEventPublisher events;

    /**
     * {@code OLD_REGIME} or {@code NEW_REGIME}. The employee form's "Old" / "New" spellings are accepted and turned
     * into the canonical values (payroll only recognises the canonical OLD_REGIME as the Old Regime); anything else
     * is rejected.
     */
    public static String normalize(String regime) {
        String r = regime == null ? "" : regime.trim().toUpperCase();
        if (OLD_REGIME.equals(r) || "OLD".equals(r)) return OLD_REGIME;
        if (NEW_REGIME.equals(r) || "NEW".equals(r)) return NEW_REGIME;
        throw new IllegalArgumentException("regime must be OLD_REGIME or NEW_REGIME");
    }

    /** The regime payroll uses for the employee: the one on the record, the New Regime when none was ever set. */
    public String currentRegime(String employeeId) {
        return employeeRepository.findByEmployeeId(employeeId)
                .map(e -> regimeOf(e.getTaxRegime()))
                .orElse(NEW_REGIME);
    }

    /** Every switch for the employee, newest first. */
    public List<TaxRegimeHistory> history(String employeeId) {
        return historyRepository.findByEmployeeIdOrderByChangedAtDescIdDesc(employeeId);
    }

    /**
     * Switch the employee to {@code newRegime} as of {@code at}: the employee record (which payroll reads), the
     * tax declaration of the financial year {@code at} falls in (so the declaration screen agrees), and one
     * history row stamped {@code at}. Earlier years' declarations are left as they were.
     *
     * @return the history row, or {@code null} when the employee is already on that regime (nothing to change,
     *         nothing recorded)
     */
    @Transactional
    public TaxRegimeHistory switchRegime(String employeeId, String newRegime, String actor, String source,
                                         String reason, String note, Long requestId, LocalDateTime at) {
        String to = normalize(newRegime);
        Employee emp = employeeRepository.findByEmployeeId(employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Employee not found: " + employeeId));
        String from = regimeOf(emp.getTaxRegime());
        if (from.equals(to)) return null;

        emp.setTaxRegime(to);
        employeeRepository.save(emp);

        String fy = financialYearOf(at.toLocalDate());
        TaxDeclaration decl = taxDeclarationRepository.findByEmployeeIdAndFinancialYear(employeeId, fy)
                .orElseGet(() -> {
                    TaxDeclaration d = new TaxDeclaration();
                    d.setEmployeeId(employeeId);
                    d.setFinancialYear(fy);
                    return d;
                });
        decl.setRegime(to);
        taxDeclarationRepository.save(decl);

        TaxRegimeHistory h = new TaxRegimeHistory();
        h.setEmployeeId(employeeId);
        h.setFromRegime(from);
        h.setToRegime(to);
        h.setChangedAt(at);
        h.setChangedBy(actor);
        h.setSource(source);
        h.setReason(reason);
        h.setNote(note);
        h.setRequestId(requestId);
        TaxRegimeHistory saved = historyRepository.save(h);
        // After the commit (see TaxRegimePayrollSync): a run still open for this employee must use the new regime too.
        if (events != null) events.publishEvent(new TaxRegimeChangedEvent(employeeId, from, to, at, actor));
        return saved;
    }

    /** "2026-27" for any date from 1-Apr-2026 to 31-Mar-2027. */
    public static String financialYearOf(LocalDate date) {
        int year = date.getYear();
        if (date.getMonthValue() >= 4) return year + "-" + String.valueOf(year + 1).substring(2);
        return (year - 1) + "-" + String.valueOf(year).substring(2);
    }

    /**
     * The regime payroll actually applies for a stored value: the Old Regime only for exactly OLD_REGIME, otherwise the
     * New Regime (also for null, blank and anything unrecognised such as a legacy "Old" typed on the employee form).
     * One definition for the pay run, the forecast and the screens, so they cannot disagree about a row.
     */
    public static String effectiveRegime(String stored) {
        return stored != null && OLD_REGIME.equals(stored.trim().toUpperCase()) ? OLD_REGIME : NEW_REGIME;
    }

    /** True when a value is on file but is neither OLD_REGIME nor NEW_REGIME - payroll applies the New Regime to it. */
    public static boolean isUnrecognised(String stored) {
        if (stored == null || stored.isBlank()) return false;
        String r = stored.trim().toUpperCase();
        return !OLD_REGIME.equals(r) && !NEW_REGIME.equals(r);
    }

    private static String regimeOf(String stored) {
        return effectiveRegime(stored);
    }
}
