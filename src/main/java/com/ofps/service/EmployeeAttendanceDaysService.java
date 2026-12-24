package com.ofps.service;

import com.ofps.common.AttendanceDayCode;
import com.ofps.common.AttendanceDays;
import com.ofps.common.EmploymentWindow;
import com.ofps.dto.EmployeeAttendanceDaysDTO;
import com.ofps.common.PayrollRecordAttendance;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollAttendanceDay;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.PayrollAttendanceDayRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The signed-in employee's attendance for one pay month, day by day (BUG-008).
 *
 * <p>The monthly figures (present, paid leave, LOP) are what pay is worked out from; this adds the dates behind them,
 * kept when the attendance was loaded ({@code payroll_attendance_days}). It shows exactly what was loaded - a day
 * nobody recorded stays empty, and a month recorded as totals only has no day view at all - so it can never show a
 * date that was not in the source. The same visibility rule as the monthly figures applies: only a month whose run
 * HR has locked.
 */
@Service
public class EmployeeAttendanceDaysService {

    /** Two totals this close are the same figure (they are sums of halves, so they differ by 0.5 or more or not at all). */
    private static final double SAME_TOTAL = 0.01;

    @Autowired
    private PayrollAttendanceRecordRepository attendanceRepo;

    @Autowired
    private PayrollRunRepository runRepo;

    @Autowired
    private PayrollAttendanceDayRepository dayRepo;

    @Autowired
    private PayPeriodCalculator payPeriodCalculator;

    @Autowired
    private com.ofps.repository.PayslipRepository payslipRepository;

    @Autowired
    private com.ofps.repository.PayrollRecordRepository payrollRecordRepository;

    /** What the employee sees: only a month HR has locked. */
    @Transactional(readOnly = true)
    public EmployeeAttendanceDaysDTO view(Employee employee, int month, int year) {
        return view(employee, month, year, false);
    }

    /**
     * The same view for HR / a manager looking at one employee. Staff see the day rows as soon as they are loaded (like the monthly
     * figures on their own screens - a month still under review is theirs to review); the calendar worked out from monthly totals is
     * still built only for a locked or paid month, because totals that can still change must not be turned into days.
     *
     * @param staff true for HR / Manager callers (the caller has already checked they may see this employee)
     */
    @Transactional(readOnly = true)
    public EmployeeAttendanceDaysDTO view(Employee employee, int month, int year, boolean staff) {
        String monthName = month >= 1 && month <= 12
                ? Month.of(month).getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH) : null;
        if (monthName == null) return EmployeeAttendanceDaysDTO.unavailable(EmployeeAttendanceDaysDTO.NOT_RECORDED, null, year);

        List<PayrollAttendanceRecord> records = attendanceRepo.findByEmployeeIdAndDeletedFalse(employee.getEmployeeId());
        if (records.isEmpty() && employee.getId() != null) {
            records = attendanceRepo.findByEmployeeIdAndDeletedFalse(String.valueOf(employee.getId()));
        }
        Map<UUID, PayrollRun> runs = new HashMap<>();
        List<UUID> runIds = records.stream().map(PayrollAttendanceRecord::getRunId).filter(Objects::nonNull)
                .distinct().collect(Collectors.toList());
        if (!runIds.isEmpty()) {
            for (PayrollRun r : runRepo.findAllById(runIds)) runs.put(r.getId(), r);
        }

        // The records of this pay month: the run that got furthest wins (a fresh DRAFT beside a locked run must not hide
        // the locked figures), then the later sync.
        Comparator<PayrollAttendanceRecord> furthestRunFirst =
                Comparator.comparingInt((PayrollAttendanceRecord r) -> runs.get(r.getRunId()).getStatus().ordinal()).reversed();
        Comparator<PayrollAttendanceRecord> latestSyncFirst =
                Comparator.comparing(PayrollAttendanceRecord::getSyncedAt,
                        Comparator.nullsFirst(Comparator.<LocalDateTime>naturalOrder())).reversed();
        List<PayrollAttendanceRecord> ofMonth = records.stream()
                .filter(r -> r.getRunId() != null && isMonth(runs.get(r.getRunId()), month, year))
                .sorted(furthestRunFirst.thenComparing(latestSyncFirst))
                .collect(Collectors.toList());
        if (ofMonth.isEmpty()) {
            // Months recorded without attendance rows (seeded / imported history): the confirmed payslip or the PAID run's payroll
            // record still carries present and LOP, which is enough when the month had no loss of pay.
            TotalsOnly t = totalsFromPayslipOrPayrollRecord(employee, month, year);
            if (t == null) return EmployeeAttendanceDaysDTO.unavailable(EmployeeAttendanceDaysDTO.NOT_RECORDED, monthName, year);
            LocalDate s0 = payPeriodCalculator.getPayPeriodStart(month, year);
            LocalDate e0 = payPeriodCalculator.getPayPeriodEnd(month, year);
            EmployeeAttendanceDaysDTO d = deriveFromTotals(employee, monthName, month, year, s0, e0, t.present, null, t.lop, t.source, false);
            return d != null ? d : partialFromTotals(employee, monthName, month, year, s0, e0, t.present, null, t.lop, t.source, false);
        }

        PayrollAttendanceRecord record = ofMonth.get(0);
        PayrollRun run = runs.get(record.getRunId());
        boolean locked = run.getStatus().ordinal() >= PayrollRunStatus.ATTENDANCE_LOCKED.ordinal();
        if (!locked && !staff) {
            // Not yet confirmed by HR: say only that it is under review, no figures (same as the monthly view).
            return EmployeeAttendanceDaysDTO.unavailable(EmployeeAttendanceDaysDTO.UNDER_REVIEW, monthName, year);
        }

        List<PayrollAttendanceDay> stored = dayRepo.findByRunIdAndEmployeeIdOrderByDayAsc(run.getId(), record.getEmployeeId());
        LocalDate start = run.getCycleStart() != null ? run.getCycleStart() : payPeriodCalculator.getPayPeriodStart(month, year);
        LocalDate end = run.getCycleEnd() != null ? run.getCycleEnd() : payPeriodCalculator.getPayPeriodEnd(month, year);
        List<PayrollAttendanceDay> inCycle = stored.stream()
                .filter(d -> d.getDay() != null && !d.getDay().isBefore(start) && !d.getDay().isAfter(end))
                .collect(Collectors.toList());
        if (inCycle.isEmpty() || start == null || end == null) {
            if (start == null || end == null) return EmployeeAttendanceDaysDTO.unavailable(EmployeeAttendanceDaysDTO.NOT_RECORDED, monthName, year);
            EmployeeAttendanceDaysDTO d = !locked ? null : deriveFromTotals(employee, monthName, month, year, start, end,
                    orZero(record.getPresentDays()), orZero(record.getAbsentDays()), orZero(record.getLopDays()),
                    record.getSyncSource(), record.isEdited());
            return d != null ? d : partialFromTotals(employee, monthName, month, year, start, end,
                    orZero(record.getPresentDays()), orZero(record.getAbsentDays()), orZero(record.getLopDays()),
                    record.getSyncSource(), record.isEdited());
        }

        Map<LocalDate, String> codeByDate = new HashMap<>();
        for (PayrollAttendanceDay d : inCycle) codeByDate.put(d.getDay(), d.getCode());
        Map<LocalDate, String> holidayNames = payPeriodCalculator.holidayNamesBetween(start, end);

        List<EmployeeAttendanceDaysDTO.Day> days = new ArrayList<>();
        boolean lopOnNonWorkingDay = false;
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
            EmployeeAttendanceDaysDTO.Day day = new EmployeeAttendanceDaysDTO.Day();
            day.setDate(date);
            day.setDayOfWeek(date.getDayOfWeek().getValue());
            boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
            boolean holiday = payPeriodCalculator.isHoliday(date);
            day.setWeekend(weekend);
            day.setHoliday(holiday ? holidayNames.getOrDefault(date, "Holiday") : null);
            day.setWorking(!weekend && !holiday);
            day.setEmployed(EmploymentWindow.employedOn(employee, date));

            AttendanceDayCode code = AttendanceDayCode.fromSheetCell(codeByDate.get(date));
            if (code != null) {
                day.setCode(code.name());
                day.setLabel(code.label());
                day.setLop(code.lopDays());
                if (code.hasLop() && !day.isWorking() && day.isEmployed()) lopOnNonWorkingDay = true;
            }
            days.add(day);
        }

        AttendanceDays.Totals sum = AttendanceDays.totals(inCycle);
        EmployeeAttendanceDaysDTO.Totals fromDays = new EmployeeAttendanceDaysDTO.Totals(sum.present(), sum.paidLeave(), sum.lop());
        EmployeeAttendanceDaysDTO.Totals recorded = new EmployeeAttendanceDaysDTO.Totals(
                orZero(record.getPresentDays()), orZero(record.getAbsentDays()), orZero(record.getLopDays()));

        EmployeeAttendanceDaysDTO dto = new EmployeeAttendanceDaysDTO();
        dto.setAvailable(true);
        dto.setMonth(monthName);
        dto.setYear(year);
        dto.setCycleStart(start);
        dto.setCycleEnd(end);
        dto.setSource(record.getSyncSource());
        dto.setDays(days);
        dto.setFromDays(fromDays);
        dto.setRecorded(recorded);
        dto.setMatchesTotals(same(fromDays.getPresent(), recorded.getPresent())
                && same(fromDays.getPaidLeave(), recorded.getPaidLeave())
                && same(fromDays.getLop(), recorded.getLop()));
        dto.setAdjustedByHr(record.isEdited());
        dto.setLopOnNonWorkingDay(lopOnNonWorkingDay);
        return dto;
    }

    private record TotalsOnly(double present, double lop, String source) {}

    /** The confirmed totals of a month that has no attendance rows: a visible (Locked/PAID) payslip, else the PAID run's payroll record. */
    private TotalsOnly totalsFromPayslipOrPayrollRecord(Employee employee, int month, int year) {
        String empId = employee.getEmployeeId();
        for (Payslip ps : payslipRepository.findByEmployeeIdAndStatusIn(empId, Payslip.EMPLOYEE_VISIBLE_STATUSES)) {
            if (ps.getYear() == null || ps.getYear() != year || !sameMonth(ps.getMonth(), month)) continue;
            double lop = ps.getLopDays() != null ? ps.getLopDays() : 0.0;
            int worked = ps.getWorkingDays() != null ? ps.getWorkingDays() : 0;
            return new TotalsOnly(Math.max(0, worked - lop), lop, "PAYSLIP");
        }
        for (com.ofps.model.PayrollRecord pr : payrollRecordRepository.findByEmployeeId(empId)) {
            PayrollRun run = pr.getRunId() != null ? runRepo.findById(pr.getRunId()).orElse(null) : null;
            if (run == null || run.getStatus() != PayrollRunStatus.PAID || run.getYear() == null || run.getYear() != year
                    || !sameMonth(run.getMonth(), month)) continue;
            return new TotalsOnly(orZero(pr.getPresentDays()), orZero(pr.getLopDays()), "PAYROLL_RECORD");
        }
        return null;
    }

    private static boolean sameMonth(String name, int month) {
        String canonical = PayPeriodCalculator.canonicalMonthName(name);
        return canonical != null && Month.valueOf(canonical.toUpperCase(Locale.ENGLISH)).getValue() == month;
    }

    /**
     * A month recorded as totals only that has leave or loss of pay (or part-month / shortfall): the totals do not say WHICH dates, so
     * none are invented. The calendar still shows everything that IS known - weekends, holidays and the days before joining / after
     * leaving - with every working day left blank, next to the recorded monthly totals. This is what lets every month of every year
     * show the same calendar instead of a text-only note.
     *
     * @param paidLeave null when the source has no paid-leave count (payslip / payroll record)
     */
    private EmployeeAttendanceDaysDTO partialFromTotals(Employee employee, String monthName, int month, int year,
                                                       LocalDate start, LocalDate end, double presentStored, Double paidLeave,
                                                       double lop, String source, boolean adjustedByHr) {
        Map<LocalDate, String> holidayNames = payPeriodCalculator.holidayNamesBetween(start, end);
        List<EmployeeAttendanceDaysDTO.Day> days = new ArrayList<>();
        int workingEmployed = 0;
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
            EmployeeAttendanceDaysDTO.Day day = new EmployeeAttendanceDaysDTO.Day();
            day.setDate(date);
            day.setDayOfWeek(date.getDayOfWeek().getValue());
            boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
            boolean holiday = payPeriodCalculator.isHoliday(date);
            day.setWeekend(weekend);
            day.setHoliday(holiday ? holidayNames.getOrDefault(date, "Holiday") : null);
            day.setWorking(!weekend && !holiday);
            boolean employed = EmploymentWindow.employedOn(employee, date);
            day.setEmployed(employed);
            if (employed) {
                if (weekend) { day.setCode(AttendanceDayCode.WO.name()); day.setLabel(AttendanceDayCode.WO.label()); }
                else if (holiday) { day.setCode(AttendanceDayCode.PH.name()); day.setLabel(AttendanceDayCode.PH.label()); }
                else workingEmployed++;
            }
            days.add(day);
        }
        // the same cap as the cards above the calendar (HR-ATT-002): working days less BOTH loss of pay and paid leave
        double presentShown = PayrollRecordAttendance.presentWithinWorkingDays(presentStored, lop + (paidLeave != null ? paidLeave : 0.0), workingEmployed);
        EmployeeAttendanceDaysDTO.Totals totals = new EmployeeAttendanceDaysDTO.Totals(presentShown, paidLeave != null ? paidLeave : 0, lop);

        EmployeeAttendanceDaysDTO dto = new EmployeeAttendanceDaysDTO();
        dto.setAvailable(true);
        dto.setPartial(true);
        dto.setMonth(monthName);
        dto.setYear(year);
        dto.setCycleStart(start);
        dto.setCycleEnd(end);
        dto.setSource(source);
        dto.setDays(days);
        dto.setFromDays(totals);
        dto.setRecorded(totals);
        dto.setMatchesTotals(true);
        dto.setAdjustedByHr(adjustedByHr);
        dto.setLopOnNonWorkingDay(false);
        dto.setNote("Only the monthly totals were recorded for this month, and they include leave or loss of pay, so the totals cannot "
                + "tell which dates those were. Working days are left blank instead of guessed; weekends and holidays are as per the calendar.");
        return dto;
    }

    /**
     * The calendar of a month recorded as totals only - but ONLY when the totals leave no choice about any day: no loss of pay,
     * no paid leave (unknown counts as none only when there is no loss of pay either), and every working day of the employee's
     * employment present. Then each working day is Present and each weekend / holiday is what the calendar says. The result
     * must reproduce the recorded present days exactly (after the calendar-days-paid cap, HR-ATT-002), otherwise null: a month
     * with leave, loss of pay, a part-month join/exit or an unexplained shortfall has dates nobody recorded, and none are invented.
     *
     * @param paidLeave null when the source has no paid-leave count (payslip / payroll record)
     */
    private EmployeeAttendanceDaysDTO deriveFromTotals(Employee employee, String monthName, int month, int year,
                                                      LocalDate start, LocalDate end, double presentStored, Double paidLeave,
                                                      double lop, String source, boolean adjustedByHr) {
        if (Math.abs(lop) > SAME_TOTAL) return null;
        if (paidLeave != null && Math.abs(paidLeave) > SAME_TOTAL) return null;

        Map<LocalDate, String> holidayNames = payPeriodCalculator.holidayNamesBetween(start, end);
        List<EmployeeAttendanceDaysDTO.Day> days = new ArrayList<>();
        int workingEmployed = 0;
        for (LocalDate date = start; !date.isAfter(end); date = date.plusDays(1)) {
            EmployeeAttendanceDaysDTO.Day day = new EmployeeAttendanceDaysDTO.Day();
            day.setDate(date);
            day.setDayOfWeek(date.getDayOfWeek().getValue());
            boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
            boolean holiday = payPeriodCalculator.isHoliday(date);
            day.setWeekend(weekend);
            day.setHoliday(holiday ? holidayNames.getOrDefault(date, "Holiday") : null);
            day.setWorking(!weekend && !holiday);
            boolean employed = EmploymentWindow.employedOn(employee, date);
            day.setEmployed(employed);
            if (employed) {
                AttendanceDayCode code = weekend ? AttendanceDayCode.WO : holiday ? AttendanceDayCode.PH : AttendanceDayCode.P;
                day.setCode(code.name());
                day.setLabel(code.label());
                if (code == AttendanceDayCode.P) workingEmployed++;
            }
            days.add(day);
        }

        double expected = PayrollRecordAttendance.presentWithinWorkingDays(presentStored, 0.0, workingEmployed);
        if (!same(expected, workingEmployed)) return null;   // shortfall, half days, or a part month: the totals do not fix the days

        EmployeeAttendanceDaysDTO dto = new EmployeeAttendanceDaysDTO();
        dto.setAvailable(true);
        dto.setMonth(monthName);
        dto.setYear(year);
        dto.setCycleStart(start);
        dto.setCycleEnd(end);
        dto.setSource(source);
        dto.setDays(days);
        dto.setFromDays(new EmployeeAttendanceDaysDTO.Totals(workingEmployed, 0, 0));
        dto.setRecorded(new EmployeeAttendanceDaysDTO.Totals(expected, paidLeave != null ? paidLeave : 0, 0));
        dto.setMatchesTotals(true);
        dto.setAdjustedByHr(adjustedByHr);
        dto.setLopOnNonWorkingDay(false);
        dto.setDerived(true);
        dto.setNote("This month was recorded as monthly totals only. It had no loss of pay and every working day counted as paid, "
                + "so each working day is shown as Present; weekends and holidays are as per the calendar.");
        return dto;
    }

    private static boolean isMonth(PayrollRun run, int month, int year) {
        if (run == null || run.getStatus() == null || run.getYear() == null || run.getYear() != year) return false;
        String canonical = PayPeriodCalculator.canonicalMonthName(run.getMonth());
        return canonical != null && Month.valueOf(canonical.toUpperCase(Locale.ENGLISH)).getValue() == month;
    }

    private static double orZero(Double v) {
        return v != null ? v : 0.0;
    }

    private static boolean same(double a, double b) {
        return Math.abs(a - b) < SAME_TOTAL;
    }
}
