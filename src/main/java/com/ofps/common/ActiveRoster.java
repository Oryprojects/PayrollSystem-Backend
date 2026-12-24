package com.ofps.common;

import com.ofps.model.Employee;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.EmployeeRepository;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * THE definition of "the employees a given payroll cycle must account for".
 *
 * Three different definitions used to coexist in the same Excel round-trip, and the
 * disagreement between them was unfixable from the UI:
 *
 *   • AttendanceTemplateController  — status IN CURRENTLY_EMPLOYED  AND  not soft-deleted
 *   • the sync/import parsers       — status IN CURRENTLY_EMPLOYED  (soft-deleted included)
 *   • PayrollInitiateService        — status = "Active" only
 *
 * So a soft-deleted employee whose status was still "Active" was left OUT of the
 * downloaded template but demanded by the upload completeness guard: every upload
 * failed with "missing from the sheet", and downloading a fresh template could never
 * fix it because the template is the thing omitting them. Conversely the wizard's
 * "Active Employees: 6" could sit next to a guard that insisted on 7.
 *
 * Every caller now goes through this class. Deliberately a static helper over the
 * repository rather than an injected bean: the sync services are unit-tested with a
 * mocked EmployeeRepository, and routing through findByStatusIn keeps those mocks —
 * and the single DB query — intact.
 *
 * <p><b>2026-09-04 — cycle-window blindness fixed.</b> Every method here used to answer
 * "who's active right now", with zero notion of WHICH cycle it was being asked for.
 * That's fine the moment a run is first initiated (today's roster IS the cycle's
 * roster), but every call site sits inside a specific run's attendance
 * template/sync/upload — and once "delete a PAID run and reprocess it" became a
 * supported recovery path (CLAUDE.md §17, 2026-09-02), "today's roster" and "that old
 * cycle's roster" stopped being the same question. Confirmed live: re-deriving AUG
 * 2026 (cycle Jul 21–Aug 20) against "today's roster" pulled in EMP-2024-005
 * (terminated 2026-07-14, three weeks before that cycle even opened) and EMP-2026-002
 * (joined 2026-09-02, after that cycle already closed) — the already-PAID AUG run
 * had, in fact, paid both of them a combined ₹323,801.62 they were never entitled to,
 * because none of the three definitions above ever checked a join or termination date
 * against the cycle at all. Every method now takes {@code cycleStart}/{@code cycleEnd}
 * and calls {@link #employedDuringCycle} to require at least one real day of overlap.
 *
 * <p><b>2026-10-29 — the Draft Box is never on a roster (BUG-005).</b> Removing an employee only
 * sets {@code isDeleted} and stamps {@code lastWorkingDay} with the day of the click, so a record
 * moved to the Draft Box looked like someone who left that day and was admitted to every cycle
 * from their join date up to it: the attendance template downloaded the Draft Box, and the upload
 * guard, the wizard headcount and the register (all of which share this class) demanded it.
 * {@code isDeleted} is the sole authority for "in the Draft Box" everywhere else, so it now decides
 * here too, and restoring an employee brings them back. Someone HR still has to pay for a final
 * cycle must stay out of the Draft Box (Notice Period with a last working day) until it is paid.
 *
 * <p><b>2026-12-15 — someone marked Terminated is still owed the days they worked.</b> The status gate admitted only
 * {@link EmployeeStatuses#CURRENTLY_EMPLOYED} (or a soft-deleted row), so the moment a person was marked Terminated mid-cycle,
 * with a last working day inside it, they dropped off the roster: no row in the attendance template, none in the upload, no
 * pay record and so no payslip, although everything downstream already pays a leaver up to the last working day
 * ({@link EmploymentWindow}). The same happened to a person let go at a probation review once the sweep turned Notice
 * Period into Terminated on the day after the last working day. {@link #hasLeftWithDate} now admits a leaver to every cycle
 * that holds a day up to the last working day, and to none after it.
 */
public final class ActiveRoster {

    private ActiveRoster() {}

    /**
     * Currently-employed AND actually employed at some point during {@code [cycleStart,
     * cycleEnd]}, ordered by employee code (template row order).
     *
     * <p>Employees in the Draft Box are dropped first (BUG-005). Status then gates the
     * base set as before (Active/Probation/Notice Period/On Leave — see
     * {@link EmployeeStatuses#CURRENTLY_EMPLOYED} — OR anyone carrying a {@code deletedAt}
     * whose {@code isDeleted} flag went stale, who may still have worked part of an older
     * cycle before they left). {@link #employedDuringCycle} then does the actual
     * date-window check.
     */
    public static List<Employee> list(EmployeeRepository repo, LocalDate cycleStart, LocalDate cycleEnd) {
        return repo.findAll().stream()
                .filter(e -> onRoster(e, cycleStart, cycleEnd))
                .sorted(Comparator.comparing(
                        (Employee e) -> e.getEmployeeId() != null ? e.getEmployeeId() : ""))
                .toList();
    }

    /**
     * The people a screen about ONE pay month lists, picked from {@code everyone} and ordered by employee code. A closed month
     * (signed off, or paid before the run wizard existed): only those it holds a pay record for ({@code paid}), whatever has
     * happened to them since. An open one: them, plus whoever was employed during its cycle and has no record yet. Someone
     * who joined later is in neither, so an old month never shows today's staff as pending.
     */
    public static List<Employee> forMonth(List<Employee> everyone, Set<String> paid, boolean closed,
                                          LocalDate cycleStart, LocalDate cycleEnd) {
        boolean onlyPaid = closed && !paid.isEmpty();
        return everyone.stream()
                .filter(e -> (e.getEmployeeId() != null && paid.contains(e.getEmployeeId()))
                        || (!onlyPaid && onRoster(e, cycleStart, cycleEnd)))
                .sorted(Comparator.comparing(
                        (Employee e) -> e.getEmployeeId() != null ? e.getEmployeeId() : ""))
                .toList();
    }

    /** A month's figures are settled once its run is signed off; a month with no run has only what was paid. */
    public static boolean isClosed(PayrollRun run) {
        if (run == null) return true;
        PayrollRunStatus status = run.getStatus();
        return status == PayrollRunStatus.APPROVED || status == PayrollRunStatus.PAYMENT_INITIATED
                || status == PayrollRunStatus.PAID;
    }

    /**
     * Whether {@code e} belongs on the roster of the cycle {@code [cycleStart, cycleEnd]}: not in the Draft Box, employed (or
     * having left with a recorded last working day) and with at least one real day of employment inside it.
     */
    public static boolean onRoster(Employee e, LocalDate cycleStart, LocalDate cycleEnd) {
        return !isInDraftBox(e)
                && (EmployeeStatuses.CURRENTLY_EMPLOYED.contains(e.getStatus()) || e.getDeletedAt() != null || hasLeftWithDate(e))
                && employedDuringCycle(e, cycleStart, cycleEnd);
    }

    /**
     * True for someone whose status says they have left (Terminated, Absconded, Deceased) and who has a recorded last working
     * day. Such a person is owed the days up to that day, so they stay on the roster of every cycle that holds one of them. A
     * leaver with no date is on none: nothing says which cycles they worked, and "no date" must never read as "employed for
     * ever" ({@link #employedDuringCycle} lets an undated person through).
     */
    public static boolean hasLeftWithDate(Employee e) {
        return EmployeeStatuses.isExited(e.getStatus()) && exitDate(e) != null;
    }

    /** Same roster, keyed by employee code, in code order. */
    public static Map<String, Employee> byCode(EmployeeRepository repo, LocalDate cycleStart, LocalDate cycleEnd) {
        Map<String, Employee> byCode = new LinkedHashMap<>();
        for (Employee e : list(repo, cycleStart, cycleEnd)) {
            if (e.getEmployeeId() != null) byCode.put(e.getEmployeeId(), e);
        }
        return byCode;
    }

    /** Headcount the wizard displays — must equal the template's row count. */
    public static int count(EmployeeRepository repo, LocalDate cycleStart, LocalDate cycleEnd) {
        return list(repo, cycleStart, cycleEnd).size();
    }

    /**
     * True if {@code e} had at least one day of real employment inside
     * {@code [cycleStart, cycleEnd]} — i.e. they joined on or before the cycle ends,
     * and (if terminated) weren't gone before the cycle even started. An employee in
     * the Draft Box (see {@link #isInDraftBox}) is never employed during any cycle.
     *
     * <p>The exit date used is {@code lastWorkingDay} when it's set — the field the
     * model already carried for this exact purpose ("set on resignation/termination
     * for mid-cycle pro-rata") but that nothing wrote to before
     * {@code EmployeeService.softDeleteEmployee} started stamping it. For a row
     * soft-deleted before that (no {@code lastWorkingDay} recorded), this falls back
     * to {@code deletedAt}'s date — and reads it directly rather than trusting {@code
     * isDeleted}, since the two are supposed to always be set together but a
     * pre-existing row can still disagree (see
     * {@code V76__fix_employee_soft_delete_consistency.sql}). Either way, using a date
     * field instead of the boolean flag means this method gets the right answer even
     * when that flag is stale, instead of silently re-admitting a terminated employee
     * into a cycle they were never part of.
     */
    public static boolean employedDuringCycle(Employee e, LocalDate cycleStart, LocalDate cycleEnd) {
        if (isInDraftBox(e)) return false; // BUG-005: no cycle, whatever dates the removal stamped
        if (cycleStart == null || cycleEnd == null) return true; // no window given -> can't exclude anyone
        LocalDate join = e.getJoinDate();
        if (join != null && join.isAfter(cycleEnd)) return false;
        LocalDate exit = exitDate(e);
        if (exit != null && exit.isBefore(cycleStart)) return false;
        return true;
    }

    /**
     * True for an employee in the Draft Box. {@code isDeleted} is the sole authority for that (see
     * {@code EmployeeService.softDeleteEmployee}), the same flag every other screen reads.
     */
    public static boolean isInDraftBox(Employee e) {
        return Boolean.TRUE.equals(e.getIsDeleted());
    }

    /**
     * Codes of the employees currently in the Draft box (removed). Dashboards leave them out of their headcount and
     * attendance cards: a Draft-box employee is not part of the workforce, even if an earlier run paid them.
     */
    public static Set<String> removedEmployeeCodes(EmployeeRepository repo) {
        Set<String> codes = new HashSet<>();
        for (Employee e : repo.findAll()) {
            if (isInDraftBox(e) && e.getEmployeeId() != null) codes.add(e.getEmployeeId());
        }
        return codes;
    }

    /**
     * The last day the employee was on the payroll: {@code lastWorkingDay} when recorded, otherwise the date they
     * were soft-deleted, otherwise {@code null} (still employed). Shared with {@link EmploymentWindow} so the
     * roster and the pay run read the exit date identically.
     */
    public static LocalDate exitDate(Employee e) {
        return e.getLastWorkingDay() != null
                ? e.getLastWorkingDay()
                : (e.getDeletedAt() != null ? e.getDeletedAt().toLocalDate() : null);
    }
}
