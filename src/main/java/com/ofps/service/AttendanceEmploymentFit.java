package com.ofps.service;

import com.ofps.common.AttendanceDayCode;
import com.ofps.common.AttendanceDays;
import com.ofps.common.EmploymentWindow;
import com.ofps.model.AttendanceAuditLog;
import com.ofps.model.Employee;
import com.ofps.model.PayrollAttendanceDay;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.AttendanceAuditLogRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollAttendanceDayRepository;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Someone who joined in the middle of a cycle is counted from the joining date only, and someone who left up to the last
 * working day only: week offs, holidays and working days alike.
 *
 * <p>Attendance is counted when it is taken. A joining date (or last working day) entered or corrected after that left the
 * whole cycle's week offs on the row - a joiner of 2 November showed all 8 week offs and 23 working days. While the run's
 * attendance can still be changed, such a row is counted again from the dates on the employee's record. A row that fits
 * the dates, and a run already locked, are never touched.
 */
@Service
public class AttendanceEmploymentFit {

    static final String ACTION = "RECOUNT";

    @Autowired private PayrollRunRepository runRepository;
    @Autowired private PayrollAttendanceRecordRepository recordRepository;
    @Autowired private PayrollAttendanceDayRepository dayRepository;
    @Autowired private EmployeeRepository employeeRepository;
    @Autowired private PayPeriodCalculator payPeriodCalculator;
    @Autowired private AttendanceAuditLogRepository auditLogRepository;

    @Transactional
    public void fit(UUID runId) {
        PayrollRun run = runRepository.findById(runId).orElse(null);
        if (run == null || (run.getStatus() != PayrollRunStatus.DRAFT && run.getStatus() != PayrollRunStatus.ATTENDANCE_REVIEW)) return;
        LocalDate from = run.getCycleStart(), to = run.getCycleEnd();
        if (from == null || to == null) return;
        for (PayrollAttendanceRecord rec : recordRepository.findByRunId(runId)) {
            if (rec.isDeleted()) continue;
            Employee employee = employeeRepository.findByEmployeeId(rec.getEmployeeId()).orElse(null);
            if (employee != null) fit(rec, employee, from, to);
        }
    }

    private void fit(PayrollAttendanceRecord rec, Employee employee, LocalDate from, LocalDate to) {
        Integer employed = EmploymentWindow.partialDays(employee, from, to);
        if (employed == null) return;
        int counted = n(rec.getTotalWorkingDays()) + n(rec.getWeekOffDays()) + n(rec.getPublicHolidayDays());
        if (counted <= employed) return;

        LocalDate first = EmploymentWindow.firstDay(employee, from), last = EmploymentWindow.lastDay(employee, to);
        List<PayrollAttendanceDay> days = new ArrayList<>();
        for (PayrollAttendanceDay d : dayRepository.findByRunIdAndEmployeeIdOrderByDayAsc(rec.getRunId(), rec.getEmployeeId())) {
            if (!d.getDay().isBefore(first) && !d.getDay().isAfter(last)) days.add(d);
        }

        int weekOffs = 0, holidays = 0, weekends = 0, working = 0;
        for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
            LocalDate on = day;
            AttendanceDayCode code = days.stream().filter(d -> d.getDay().equals(on)).map(AttendanceDays::codeOf).findFirst().orElse(null);
            if (code == AttendanceDayCode.WO) weekOffs++;
            else if (code == AttendanceDayCode.PH) holidays++;
            else {
                if (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) weekends++;
                if (payPeriodCalculator.isWorkingDay(day)) working++;
            }
        }
        if (weekOffs == 0) weekOffs = weekends;   // the same rule as when the attendance was first counted
        // Monthly totals only (no day rows): what was typed stands unless the dates leave fewer working days.
        if (days.isEmpty()) working = Math.min(working, n(rec.getTotalWorkingDays()));

        set(rec, "totalWorkingDays", rec.getTotalWorkingDays(), working);
        set(rec, "weekOffDays", rec.getWeekOffDays(), weekOffs);
        set(rec, "publicHolidayDays", rec.getPublicHolidayDays(), holidays);
        rec.setTotalWorkingDays(working);
        rec.setWeekOffDays(weekOffs);
        rec.setPublicHolidayDays(holidays);

        // The day rows also say what was worked, so days typed before joining drop out. Figures HR edited by hand stay.
        if (!days.isEmpty() && !rec.isEdited()) {
            AttendanceDays.Totals totals = AttendanceDays.totals(days);
            set(rec, "presentDays", rec.getPresentDays(), totals.present());
            set(rec, "absentDays", rec.getAbsentDays(), totals.paidLeave());
            set(rec, "lopDays", rec.getLopDays(), totals.lop());
            rec.setPresentDays(totals.present());
            rec.setAbsentDays(totals.paidLeave());
            rec.setLopDays(totals.lop());
            int half = count(days, AttendanceDayCode.HL), paidHalf = count(days, AttendanceDayCode.HP);
            rec.setHalfDays(half);
            rec.setPaidHalfDays(paidHalf);
            rec.setLeaveDays(count(days, AttendanceDayCode.A));
        }

        double present = n(rec.getPresentDays()), lop = n(rec.getLopDays());
        String over = present + lop > working
                ? "presentDays(" + present + ") + lopDays(" + lop + ") exceeds workingDaysInCycle(" + working + ")" : null;
        String lopOnOffDays = AttendanceDays.lopOnNonWorkingNote(
                AttendanceDays.lopOnNonWorkingDays(days, payPeriodCalculator::isWorkingDay));
        String reason = over != null && lopOnOffDays != null ? over + "; " + lopOnOffDays : over != null ? over : lopOnOffDays;
        if (over != null || !rec.isEdited()) {
            rec.setAnomaly(reason != null);
            rec.setAnomalyReason(reason);
        }
        recordRepository.save(rec);
    }

    private static int count(List<PayrollAttendanceDay> days, AttendanceDayCode code) {
        return (int) days.stream().filter(d -> AttendanceDays.codeOf(d) == code).count();
    }

    /** Keeps what a figure was before it was counted again, in the attendance audit trail. */
    private void set(PayrollAttendanceRecord rec, String field, Number before, Number after) {
        if (before != null && after != null && before.doubleValue() == after.doubleValue()) return;
        AttendanceAuditLog log = new AttendanceAuditLog();
        log.setRunId(rec.getRunId());
        log.setRecordId(rec.getId());
        log.setFieldChanged(field);
        log.setOriginalValue(Objects.toString(before, "null"));
        log.setNewValue(Objects.toString(after, "null"));
        log.setActorName("system (joining date / last working day)");
        log.setAction(ACTION);
        auditLogRepository.save(log);
    }

    private static int n(Integer v) {
        return v == null ? 0 : v;
    }

    private static double n(Double v) {
        return v == null ? 0 : v;
    }
}
