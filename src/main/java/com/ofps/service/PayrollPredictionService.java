package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.time.format.TextStyle;
import java.util.*;

/**
 * Explainable next-month payroll forecast.
 *
 * <p>Design goal (per product ask): a skeptic must be able to open the forecast
 * and see EXACTLY how the number was produced. Three guarantees back that up:
 * <ol>
 *   <li><b>Engine parity</b> — every employee's forecast line is computed by
 *       {@link PayrollService#computeCoreFromCtc}, the SAME statutory engine
 *       (CTC cascade, PF cap, AP PT slabs, regime-aware TDS, configured LOP
 *       divisor) that processes the live payroll run. This is not a separate
 *       estimate that can drift from the real math.</li>
 *   <li><b>Exact reconciliation</b> — the response carries a driver waterfall
 *       (baseline run → new joiners → exits → per-person changes → forecast)
 *       whose parts sum to the forecast to the rupee, by construction.</li>
 *   <li><b>Honest confidence</b> — a score derived from observable facts
 *       (processed-run history, attendance depth, data completeness), each
 *       stated as a reason alongside the score.</li>
 * </ol>
 */
@Service
public class PayrollPredictionService {

    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private AttendanceRecordRepository attendanceRecordRepository;
    @Autowired private PayrollRunRepository payrollRunRepository;
    @Autowired private PayslipRepository payslipRepository;
    @Autowired private PayrollService payrollService;
    @Autowired private CompensationResolver compensationResolver;
    @Autowired private PayPeriodCalculator payPeriodCalculator;

    public Map<String, Object> predictPayroll(String month, int year) {
        // One configuration read per setting for the whole forecast, not one per employee (279 statements for
        // 12 people before): see ConfigScope.
        return com.ofps.common.ConfigScope.run(() -> forecast(month, year));
    }

    private Map<String, Object> forecast(String month, int year) {
        Month m = Month.valueOf(month.toUpperCase());
        YearMonth targetYm = YearMonth.of(year, m.getValue());
        int daysInMonth = targetYm.lengthOfMonth();

        List<Employee> onMaster = employeeRepository.findByStatus("Active").stream()
                .filter(e -> e.getIsDeleted() == null || !e.getIsDeleted())
                .sorted(Comparator.comparing(e -> e.getEmployeeId() != null ? e.getEmployeeId() : ""))
                .toList();

        // Whoever joins or leaves part-way through the target cycle is forecast for the days they will be on the
        // payroll (the same cut the real run makes); whoever joins after it ends or left before it began is not
        // on this payroll at all.
        Map<String, Integer> partialDaysById = new HashMap<>();
        List<Employee> active = new ArrayList<>();
        for (Employee e : onMaster) {
            Integer days = payrollService.employedDaysInCycle(e, m.getValue(), year);
            if (days != null && days <= 0) continue;
            if (days != null && e.getEmployeeId() != null) partialDaysById.put(e.getEmployeeId(), days);
            active.add(e);
        }

        // ── Per-employee forecast through the REAL payroll engine ────────────
        double totGross = 0, totPf = 0, totEsi = 0, totPt = 0, totTds = 0, totLop = 0, totNet = 0;
        int employeesWithAttendanceHistory = 0, skippedNoCtc = 0, oldRegimeCount = 0, newRegimeCount = 0;

        List<Map<String, Object>> perEmployee = new ArrayList<>();
        Map<String, Double> predictedNetById = new LinkedHashMap<>();
        Map<String, Double> predictedLopAmtById = new HashMap<>();

        List<Map<String, Object>> probation = new ArrayList<>();
        List<Map<String, Object>> highLopRisk = new ArrayList<>();

        // The last three months' attendance for EVERYONE in one query (was one query per employee).
        YearMonth historyFrom = targetYm.minusMonths(3);
        Map<String, List<AttendanceRecord>> historyByEmployee = attendanceRecordRepository
                .findByDateRange(historyFrom.atDay(1), targetYm.minusMonths(1).atEndOfMonth()).stream()
                .filter(r -> r.getEmployeeId() != null)
                .collect(java.util.stream.Collectors.groupingBy(AttendanceRecord::getEmployeeId));

        payrollService.preloadTaxDeclarations(
                active.stream().map(Employee::getEmployeeId).filter(java.util.Objects::nonNull).toList(), m.getValue(), year);

        // The CTC that applies to the forecast cycle, not simply today's: a raise approved for a later cycle must not lift this one.
        LocalDate forecastCycleStart = payPeriodCalculator.getPayPeriodStart(m.getValue(), year);
        for (Employee emp : active) {
            BigDecimal monthlyCtc = compensationResolver.monthlyGrossFor(emp, forecastCycleStart);   // as the run pays
            if (monthlyCtc.signum() <= 0) { skippedNoCtc++; continue; }

            // LOP risk model: average of the last 3 months' EXPLICIT loss-of-pay
            // days. Mirrors the pay-cut contract exactly: only 'LOP' codes and
            // half-days reduce pay — 'Absent' is allocated PAID LEAVE and must not
            // be predicted as a deduction the real run would never make.
            List<AttendanceRecord> history = historyByEmployee.getOrDefault(emp.getEmployeeId(), List.of());
            int lopDaysSeen = 0, halfDays = 0;
            for (AttendanceRecord r : history) {
                String s = r.getStatus() != null ? r.getStatus().toLowerCase() : "";
                if (s.contains("lop") || s.contains("loss")) lopDaysSeen++;
                else if (s.contains("half")) halfDays++;
            }
            if (!history.isEmpty()) employeesWithAttendanceHistory++;
            double avgLop = (lopDaysSeen + halfDays / 2.0) / 3.0;
            int predictedLopDays = (int) Math.round(avgLop);

            // THE payroll engine — identical math to a real run.
            PayrollService.CoreComputation core = payrollService.computeCoreFromCtc(
                    emp, monthlyCtc, BigDecimal.valueOf(predictedLopDays), partialDaysById.get(emp.getEmployeeId()),
                    daysInMonth, m.getValue(), year);

            double gross = Money.dbl(core.grossEarnings);
            double statDed = Money.dbl(core.statutoryDeductions);
            double net = gross - statDed;

            totGross += gross;
            totPf  += Money.dbl(core.pf);
            totEsi += Money.dbl(core.esi);
            totPt  += Money.dbl(core.professionalTax);
            totTds += Money.dbl(core.tds);
            totLop += Money.dbl(core.lop);
            totNet += net;

            predictedNetById.put(emp.getEmployeeId(), net);
            predictedLopAmtById.put(emp.getEmployeeId(), Money.dbl(core.lop));

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("employeeId", emp.getEmployeeId());
            row.put("employeeName", emp.getName());
            row.put("department", emp.getDepartment());
            // Regime shown so the table's TDS is self-explanatory — an old-regime
            // mid-earner legitimately pays TDS while a new-regime higher earner
            // pays ₹0 (§87A rebate); without the tag that reads as an error.
            boolean oldRegime = TaxRegimeService.OLD_REGIME.equals(TaxRegimeService.effectiveRegime(emp.getTaxRegime()));
            if (oldRegime) oldRegimeCount++; else newRegimeCount++;
            row.put("taxRegime", oldRegime ? "OLD" : "NEW");
            row.put("monthlyGross", Math.round(gross));
            row.put("predictedLopDays", predictedLopDays);
            row.put("pf", Math.round(Money.dbl(core.pf)));
            row.put("esi", Math.round(Money.dbl(core.esi)));
            row.put("pt", Math.round(Money.dbl(core.professionalTax)));
            row.put("tds", Math.round(Money.dbl(core.tds)));
            row.put("lopAmount", Math.round(Money.dbl(core.lop)));
            row.put("predictedNet", Math.round(net));
            perEmployee.add(row);

            // Informational signals for the dashboard tiles
            if (emp.getJoinDate() != null
                    && YearMonth.from(emp.getJoinDate().plusMonths(6)).equals(targetYm)) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("employeeId", emp.getEmployeeId());
                pm.put("employeeName", emp.getName());
                pm.put("joinDate", emp.getJoinDate().toString());
                pm.put("probationEndsIn", targetYm.toString());
                probation.add(pm);
            }
            if (avgLop >= 2.0) {
                Map<String, Object> hm = new LinkedHashMap<>();
                hm.put("employeeId", emp.getEmployeeId());
                hm.put("employeeName", emp.getName());
                hm.put("avgLopDays", String.format("%.1f", avgLop));
                hm.put("avgLopDeduction", Math.round(Money.dbl(core.lop)));
                highLopRisk.add(hm);
            }
        }

        // ── Baseline: the LATEST PROCESSED run before the target month ───────
        // (Comparing strictly against target-1 gave "vs ₹0" whenever that month
        // had no run yet — the forecast then read as "higher by its own total".)
        List<PayrollRun> processedRuns = new ArrayList<>();
        for (PayrollRun r : payrollRunRepository.findAll()) {
            if (r.getStatus() == null || r.getStatus().ordinal() < PayrollRunStatus.COMPUTED.ordinal()) continue;
            YearMonth ym = runYearMonth(r);
            if (ym == null || !ym.isBefore(targetYm)) continue;
            processedRuns.add(r);
        }
        processedRuns.sort(Comparator.comparing(this::runYearMonth));
        PayrollRun baselineRun = processedRuns.isEmpty() ? null : processedRuns.get(processedRuns.size() - 1);

        // ── Trend: past processed runs + this forecast (for the sparkline) ───
        List<Map<String, Object>> trend = new ArrayList<>();
        int fromIdx = Math.max(0, processedRuns.size() - 6);
        for (PayrollRun r : processedRuns.subList(fromIdx, processedRuns.size())) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("label", shortLabel(runYearMonth(r)));
            t.put("netPay", Math.round(Money.dbl(r.getTotalNetPay())));
            t.put("type", "ACTUAL");
            trend.add(t);
        }
        Map<String, Object> forecastPoint = new LinkedHashMap<>();
        forecastPoint.put("label", shortLabel(targetYm));
        forecastPoint.put("netPay", Math.round(totNet));
        forecastPoint.put("type", "FORECAST");
        trend.add(forecastPoint);

        // ── Driver waterfall vs baseline — reconciles to the rupee ───────────
        Map<String, Object> drivers = null;
        if (baselineRun != null) {
            double baselineNet = Money.dbl(baselineRun.getTotalNetPay());
            Map<String, Payslip> basePayslips = new HashMap<>();
            for (Payslip p : payslipRepository.findByMonthAndYear(
                    baselineRun.getMonth(), baselineRun.getYear())) {
                basePayslips.put(p.getEmployeeId(), p);
            }

            double joiners = 0, exits = 0, existingDelta = 0;
            List<String> joinerNames = new ArrayList<>(), exitNames = new ArrayList<>();
            List<Map<String, Object>> movers = new ArrayList<>();

            for (Map.Entry<String, Double> en : predictedNetById.entrySet()) {
                Payslip base = basePayslips.get(en.getKey());
                if (base == null) {
                    joiners += en.getValue();
                    joinerNames.add(nameOf(active, en.getKey()));
                } else {
                    double delta = en.getValue() - Money.dbl(base.getNetSalary());
                    existingDelta += delta;
                    if (Math.abs(delta) >= 1) {
                        Map<String, Object> mv = new LinkedHashMap<>();
                        mv.put("employeeName", nameOf(active, en.getKey()));
                        mv.put("delta", Math.round(delta));
                        mv.put("reason", moverReason(
                                predictedLopAmtById.getOrDefault(en.getKey(), 0.0), Money.dbl(base.getLop())));
                        movers.add(mv);
                    }
                }
            }
            for (Map.Entry<String, Payslip> en : basePayslips.entrySet()) {
                if (!predictedNetById.containsKey(en.getKey())) {
                    exits += Money.dbl(en.getValue().getNetSalary());
                    exitNames.add(en.getValue().getEmployeeName());
                }
            }
            movers.sort((a, b) -> Long.compare(
                    Math.abs(((Number) b.get("delta")).longValue()),
                    Math.abs(((Number) a.get("delta")).longValue())));
            if (movers.size() > 5) movers = new ArrayList<>(movers.subList(0, 5));

            // Residual computed on the DISPLAYED (rounded) figures, so the rows a
            // reader sees always sum EXACTLY to the shown forecast — "reconciles
            // to the rupee" must hold for the numbers on screen, not just the
            // unrounded internals. It also absorbs baseline one-time items
            // (bonuses, arrears) and any stored-total drift.
            long rBaseline = Math.round(baselineNet);
            long rJoiners  = Math.round(joiners);
            long rExits    = -Math.round(exits);
            long rExisting = Math.round(existingDelta);
            long rForecast = Math.round(totNet);
            long residual  = rForecast - (rBaseline + rJoiners + rExits + rExisting);

            drivers = new LinkedHashMap<>();
            drivers.put("baselineLabel", baselineRun.getMonth() + " " + baselineRun.getYear());
            drivers.put("baselineNet", rBaseline);
            drivers.put("newJoiners", Map.of(
                    "amount", rJoiners, "count", joinerNames.size(), "names", joinerNames));
            drivers.put("exits", Map.of(
                    "amount", rExits, "count", exitNames.size(), "names", exitNames));
            drivers.put("existingStaffChanges", Map.of(
                    "amount", rExisting, "topMovers", movers));
            drivers.put("baselineReconciliation", residual);
            drivers.put("forecastNet", rForecast);
        }

        // ── Honest confidence score ──────────────────────────────────────────
        int confidence = 35;
        List<String> confidenceReasons = new ArrayList<>();
        int runsCounted = Math.min(3, processedRuns.size());
        confidence += runsCounted * 15;
        confidenceReasons.add(runsCounted > 0
                ? runsCounted + " processed payroll run(s) available as historical baseline"
                : "No processed payroll history yet — forecast is engine-computed but unanchored");
        if (employeesWithAttendanceHistory > 0) {
            confidence += 10;
            confidenceReasons.add("Attendance history found for " + employeesWithAttendanceHistory
                    + " of " + active.size() + " employees (drives the LOP risk model)");
        } else {
            confidenceReasons.add("No recent attendance history — LOP assumed 0 for everyone");
        }
        if (skippedNoCtc == 0) {
            confidence += 5;
            confidenceReasons.add("Every active employee has a CTC on record — full coverage");
        } else {
            confidenceReasons.add(skippedNoCtc + " employee(s) skipped for missing CTC");
        }
        confidence = Math.max(30, Math.min(95, confidence));

        // ── Methodology narrative (real numbers, not marketing copy) ─────────
        List<Map<String, String>> methodology = List.of(
                step("Roster", (active.size() - skippedNoCtc) + " active employees read from the employee master"
                        + (skippedNoCtc > 0 ? " (" + skippedNoCtc + " skipped — no CTC)" : "")),
                step("Salary structure", "Each annual CTC ÷ 12 → monthly gross (no employer-side carve-out)"
                        + " → total monthly gross ₹" + fmt(totGross)),
                step("LOP risk model", "Last 3 months of attendance per employee → expected LOP days; predicted"
                        + " LOP deduction ₹" + fmt(totLop)),
                step("Statutory engine", "PF ₹" + fmt(totPf) + " (12% of Basic, ₹1,800 cap) · ESI ₹" + fmt(totEsi)
                        + " · PT ₹" + fmt(totPt) + " (AP slabs) · TDS ₹" + fmt(totTds)
                        + " (Section 192, per each employee's election: " + newRegimeCount + " new-regime, "
                        + oldRegimeCount + " old-regime) — computed by the SAME calculators as the live payroll run"),
                step("Forecast", "Gross ₹" + fmt(totGross) + " − statutory ₹"
                        + fmt(totPf + totEsi + totPt + totTds + totLop)
                        + " = net payout ₹" + fmt(totNet)));

        // ── Response (existing keys preserved; explainability keys added) ────
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("month", month);
        res.put("year", year);
        res.put("totalEmployees", active.size() - skippedNoCtc);
        res.put("predictedTotalGross", Math.round(totGross));
        res.put("predictedTotalDeductions", Math.round(totPf + totEsi + totPt + totTds + totLop));
        res.put("predictedTotalNetPay", Math.round(totNet));

        Map<String, Object> comp = new LinkedHashMap<>();
        double baseNet = baselineRun != null ? Money.dbl(baselineRun.getTotalNetPay()) : 0.0;
        double diff = totNet - baseNet;
        comp.put("baselineLabel", baselineRun != null
                ? baselineRun.getMonth() + " " + baselineRun.getYear() + " (last processed)" : null);
        comp.put("lastMonthNetPay", Math.round(baseNet));
        comp.put("difference", Math.abs(Math.round(diff)));
        comp.put("percentageChange", baseNet > 0 ? String.format("%.1f", Math.abs(diff) / baseNet * 100) : "0.0");
        comp.put("trend", baselineRun == null ? "NO_BASELINE" : (diff > 0 ? "UP" : (diff < 0 ? "DOWN" : "SAME")));
        res.put("comparedToLastMonth", comp);

        res.put("deductionBreakdown", Map.of(
                "pf", Math.round(totPf), "esi", Math.round(totEsi), "pt", Math.round(totPt),
                "tds", Math.round(totTds), "lop", Math.round(totLop)));
        res.put("perEmployee", perEmployee);
        res.put("drivers", drivers);
        res.put("trendSeries", trend);
        res.put("confidence", Map.of("score", confidence, "reasons", confidenceReasons));
        res.put("methodology", methodology);
        res.put("engineParity", "Every line is computed by the same statutory engine "
                + "(CTC cascade, PF cap, AP PT slabs, regime-aware TDS, configured LOP divisor) "
                + "that processes the live payroll run.");

        res.put("employeesCompletingProbation", probation);
        res.put("highLopRiskEmployees", highLopRisk);
        return res;
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private YearMonth runYearMonth(PayrollRun r) {
        try {
            return YearMonth.of(r.getYear(), Month.valueOf(r.getMonth().toUpperCase()).getValue());
        } catch (Exception e) {
            return null;
        }
    }

    private String shortLabel(YearMonth ym) {
        return ym.getMonth().getDisplayName(TextStyle.SHORT, Locale.ENGLISH) + " " + ym.getYear();
    }

    private String nameOf(List<Employee> employees, String employeeId) {
        return employees.stream()
                .filter(e -> employeeId.equals(e.getEmployeeId()))
                .map(Employee::getName).findFirst().orElse(employeeId);
    }

    private String moverReason(double predLop, double baseLop) {
        double lopDelta = Math.abs(predLop - baseLop);
        if (lopDelta >= 1) {
            return predLop > baseLop ? "Higher expected LOP" : "Lower expected LOP";
        }
        return "Salary or statutory change";
    }

    private Map<String, String> step(String title, String detail) {
        Map<String, String> s = new LinkedHashMap<>();
        s.put("title", title);
        s.put("detail", detail);
        return s;
    }

    private String fmt(double v) {
        return String.format(Locale.ENGLISH, "%,d", Math.round(v));
    }
}
