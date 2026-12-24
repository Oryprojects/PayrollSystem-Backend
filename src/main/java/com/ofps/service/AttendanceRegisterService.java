package com.ofps.service;

import com.ofps.common.ActiveRoster;
import com.ofps.dto.AttendanceRegisterDTO;
import com.ofps.dto.EmployeeAttendanceDaysDTO;
import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.Month;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The HR register and exceptions list for one pay month. Each employee's row is exactly their staff calendar
 * ({@link EmployeeAttendanceDaysService#view(Employee, int, int, boolean)}), laid out side by side - so the register can never
 * disagree with the calendar HR opens from it, and it inherits the rule that no date is invented.
 */
@Service
public class AttendanceRegisterService {

    private static final double EPS = 0.01;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private EmployeeAttendanceDaysService daysService;

    @Autowired
    private PayPeriodCalculator payPeriodCalculator;

    @Transactional(readOnly = true)
    public AttendanceRegisterDTO build(int month, int year) {
        LocalDate start = payPeriodCalculator.getPayPeriodStart(month, year);
        LocalDate end = payPeriodCalculator.getPayPeriodEnd(month, year);

        AttendanceRegisterDTO out = new AttendanceRegisterDTO();
        out.setMonth(Month.of(month).getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH));
        out.setYear(year);
        out.setCycleStart(start);
        out.setCycleEnd(end);

        var holidayNames = payPeriodCalculator.holidayNamesBetween(start, end);
        List<AttendanceRegisterDTO.Column> columns = new ArrayList<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            AttendanceRegisterDTO.Column c = new AttendanceRegisterDTO.Column();
            c.setDate(d);
            c.setDayOfWeek(d.getDayOfWeek().getValue());
            c.setWeekend(d.getDayOfWeek().getValue() >= 6);
            c.setHoliday(payPeriodCalculator.isHoliday(d) ? holidayNames.getOrDefault(d, "Holiday") : null);
            columns.add(c);
        }
        out.setColumns(columns);

        List<AttendanceRegisterDTO.Row> rows = new ArrayList<>();
        List<AttendanceRegisterDTO.Exception> exceptions = new ArrayList<>();
        List<AttendanceRegisterDTO.Warning> warnings = new ArrayList<>();

        for (Employee emp : ActiveRoster.list(employeeRepository, start, end)) {
            EmployeeAttendanceDaysDTO view = daysService.view(emp, month, year, true);
            AttendanceRegisterDTO.Row row = new AttendanceRegisterDTO.Row();
            row.setEmployeeId(emp.getEmployeeId());
            row.setName(emp.getName());
            List<String> codes = new ArrayList<>();

            if (!view.isAvailable() || view.getDays() == null) {
                row.setBasis(AttendanceRegisterDTO.NOT_RECORDED);
                for (int i = 0; i < columns.size(); i++) codes.add(null);
                row.setCodes(codes);
                rows.add(row);
                warnings.add(warning(emp, AttendanceRegisterDTO.DATES_NOT_RECORDED,
                        "No day-by-day attendance is recorded for this month."));
                continue;
            }

            row.setBasis(view.isPartial() ? AttendanceRegisterDTO.TOTALS_ONLY
                    : view.isDerived() ? AttendanceRegisterDTO.DERIVED : AttendanceRegisterDTO.DAYS);
            for (EmployeeAttendanceDaysDTO.Day day : view.getDays()) {
                codes.add(day.isEmployed() ? day.getCode() : null);
                if (!day.isEmployed() || day.getCode() == null) continue;
                String type = switch (day.getCode()) {
                    case "LOP" -> AttendanceRegisterDTO.LOP;
                    case "HL" -> AttendanceRegisterDTO.HALF_DAY_LOP;
                    case "HP" -> AttendanceRegisterDTO.HALF_DAY_PAID;
                    case "A" -> AttendanceRegisterDTO.PAID_LEAVE;
                    default -> null;
                };
                if (type == null) continue;
                AttendanceRegisterDTO.Exception ex = new AttendanceRegisterDTO.Exception();
                ex.setEmployeeId(emp.getEmployeeId());
                ex.setName(emp.getName());
                ex.setDate(day.getDate());
                ex.setType(type);
                ex.setLabel(day.getLabel());
                ex.setLop(day.getLop());
                exceptions.add(ex);
            }
            row.setCodes(codes);
            EmployeeAttendanceDaysDTO.Totals t = view.getRecorded();
            row.setPresent(t.getPresent());
            row.setPaidLeave(t.getPaidLeave());
            row.setLop(t.getLop());
            row.setMatchesTotals(view.isMatchesTotals());
            row.setAdjustedByHr(view.isAdjustedByHr());
            rows.add(row);

            if (view.isPartial()) {
                warnings.add(warning(emp, AttendanceRegisterDTO.DATES_NOT_RECORDED,
                        "Only monthly totals are recorded (" + num(t.getPaidLeave()) + " leave, " + num(t.getLop()) + " LOP); the dates are not."));
            }
            if (!view.isMatchesTotals()) {
                EmployeeAttendanceDaysDTO.Totals f = view.getFromDays();
                warnings.add(warning(emp, AttendanceRegisterDTO.TOTALS_MISMATCH,
                        "Days add up to " + num(f.getPresent()) + " present / " + num(f.getPaidLeave()) + " leave / " + num(f.getLop())
                                + " LOP, but the monthly figures are " + num(t.getPresent()) + " / " + num(t.getPaidLeave()) + " / "
                                + num(t.getLop()) + (view.isAdjustedByHr() ? " (adjusted by HR)." : ". The monthly figures are what pay uses.")));
            }
            if (view.isLopOnNonWorkingDay()) {
                warnings.add(warning(emp, AttendanceRegisterDTO.LOP_ON_NON_WORKING_DAY,
                        "Loss of pay is marked on a weekend or holiday."));
            }
        }
        out.setRows(rows);
        out.setExceptions(exceptions);
        out.setWarnings(warnings);
        return out;
    }

    private static AttendanceRegisterDTO.Warning warning(Employee e, String type, String detail) {
        AttendanceRegisterDTO.Warning w = new AttendanceRegisterDTO.Warning();
        w.setEmployeeId(e.getEmployeeId());
        w.setName(e.getName());
        w.setType(type);
        w.setDetail(detail);
        return w;
    }

    private static String num(double v) {
        return Math.abs(v - Math.rint(v)) < EPS ? String.valueOf((long) Math.rint(v)) : String.valueOf(v);
    }
}
