package com.ofps.service;

import com.ofps.repository.CompanyHolidayRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Smart Pay Period Calculator
 * ──────────────────────────────────────────────────────────────────────────────────
 * Company Rules:
 *   Working day = Monday to Friday AND NOT a company holiday
 *   Saturday + Sunday = Non-working (no LOP)
 *   Company holidays  = Non-working (no LOP)
 *
 * Pay Period Rule (owner, 2026-12-15 - chosen in Settings, see {@link PayCycleRule}):
 *   default 21st of the previous month to the 20th of the pay month.
 *   A change applies from a pay month on; earlier months keep their dates.
 *   Every calendar day belongs to exactly one cycle.
 *
 * Attendance Cutoff:
 *   The cycle's last day. The EFFECTIVE cutoff shifts to the preceding working day
 *   when that day is a weekend or holiday; the cycle window does not move.
 *
 * Salary Day Rule:
 *   Last working day (Mon-Fri, non-holiday) of the pay month; if the last day is a
 *   weekend or company holiday, prepone to the immediately preceding working day,
 *   cascading backward.
 *
 * Holidays are loaded dynamically from CompanyHolidayRepository.
 * Static fallback set is used when the repository is unavailable.
 */
@Component
public class PayPeriodCalculator {

    private static final DateTimeFormatter LABEL_FMT =
            DateTimeFormatter.ofPattern("dd MMM yyyy", java.util.Locale.ENGLISH);

    @Autowired(required = false)
    private CompanyHolidayRepository holidayRepo;

    // The rule of each pay month, held here so the static date helpers below (payslip days, reports, labels) follow it too.
    // PayCycleService publishes it at start-up, after a change, and every half minute for the other server instance.
    private static volatile PayCycleSchedule schedule = PayCycleSchedule.DEFAULT;

    /** A cycle opens between about the 20th of the month before and the first days of the pay month. */
    private static final int LATEST_START_DAY_IN_PAY_MONTH = 15;

    public static PayCycleSchedule schedule() {
        return schedule;
    }

    public static void useSchedule(PayCycleSchedule next) {
        schedule = next == null ? PayCycleSchedule.DEFAULT : next;
    }

    // ─── Fallback Static Holidays (2026) ──────────────────────────────────
    private static final Set<LocalDate> STATIC_HOLIDAYS = new HashSet<>(Arrays.asList(
            LocalDate.of(2026,  1, 14),
            LocalDate.of(2026,  1, 15),
            LocalDate.of(2026,  1, 26),
            LocalDate.of(2026,  3, 19),
            LocalDate.of(2026,  4,  3),
            LocalDate.of(2026,  5,  1),
            LocalDate.of(2026,  5, 27),
            LocalDate.of(2026,  9, 14),
            LocalDate.of(2026, 10,  2),
            LocalDate.of(2026, 10, 20),
            LocalDate.of(2026, 12, 25)
    ));

    // ─── Holiday Check ────────────────────────────────────────────────────

    /**
     * Returns true if the given date is a declared company holiday.
     * Prefers DB lookup; falls back to static set on any error.
     */
    public boolean isHoliday(LocalDate date) {
        if (holidayRepo != null) {
            try {
                return holidaysOfYear(date.getYear()).contains(date);
            } catch (Exception e) {
                // DB unavailable — use static set
            }
        }
        return STATIC_HOLIDAYS.contains(date);
    }

    // One query per year instead of one per day: counting the working days of a cycle (or of every month of an
    // employee's history) used to run ~30 SQL statements each, and the employee dashboard ran 800+ per load —
    // each a network round trip to the database. Holiday edits show up within HOLIDAY_CACHE_MS, or at once
    // when the admin screen calls clearHolidayCache().
    private static final long HOLIDAY_CACHE_MS = 60_000;
    private record CachedHolidays(Set<LocalDate> dates, long loadedAtMs) {}
    private final java.util.concurrent.ConcurrentHashMap<Integer, CachedHolidays> holidayCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private Set<LocalDate> holidaysOfYear(int year) {
        long now = System.currentTimeMillis();
        CachedHolidays hit = holidayCache.get(year);
        if (hit != null && now - hit.loadedAtMs() < HOLIDAY_CACHE_MS) return hit.dates();
        Set<LocalDate> dates = new HashSet<>();
        for (com.ofps.model.CompanyHoliday h : holidayRepo.findByYearAndDeletedAtIsNullOrderByDateAsc(year)) {
            if (h.getDate() != null) dates.add(h.getDate());
        }
        holidayCache.put(year, new CachedHolidays(dates, now));
        return dates;
    }

    /** Drop the cached holiday lists (called after the admin adds, edits or deletes a holiday). */
    public void clearHolidayCache() {
        holidayCache.clear();
    }

    /**
     * The company holidays between two dates (both included) with their names, for showing the employee WHY a
     * day was not a working day. Same source as {@link #isHoliday}: the holiday table, or the built-in 2026 list
     * (named just "Holiday") when the table cannot be read, so the name shown and the day treated as a holiday
     * always agree.
     */
    public java.util.Map<LocalDate, String> holidayNamesBetween(LocalDate from, LocalDate to) {
        java.util.Map<LocalDate, String> names = new java.util.TreeMap<>();
        if (from == null || to == null || to.isBefore(from)) return names;
        if (holidayRepo != null) {
            try {
                for (int year = from.getYear(); year <= to.getYear(); year++) {
                    for (com.ofps.model.CompanyHoliday h : holidayRepo.findByYearAndDeletedAtIsNullOrderByDateAsc(year)) {
                        if (h.getDate() != null && !h.getDate().isBefore(from) && !h.getDate().isAfter(to)) {
                            names.put(h.getDate(), h.getName() != null && !h.getName().isBlank() ? h.getName() : "Holiday");
                        }
                    }
                }
                return names;
            } catch (Exception e) {
                names.clear();   // DB unavailable - same fallback as isHoliday
            }
        }
        for (LocalDate d : STATIC_HOLIDAYS) {
            if (!d.isBefore(from) && !d.isAfter(to)) names.put(d, "Holiday");
        }
        return names;
    }

    // ─── Working Day Helpers ──────────────────────────────────────────────

    public boolean isWorkingDay(LocalDate date) {
        DayOfWeek dow = date.getDayOfWeek();
        if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) return false;
        return !isHoliday(date);
    }

    // ─── Pay Period Dates ─────────────────────────────────────────────────

    public LocalDate getPayPeriodStart(int payMonth, int payYear) {
        return cycleStartOf(payMonth, payYear);
    }

    /** {@link #getPayPeriodStart} where no calculator is at hand. */
    public static LocalDate cycleStartOf(int payMonth, int payYear) {
        return schedule.start(YearMonth.of(payYear, payMonth));
    }

    /** {@link #getPayPeriodEnd} where no calculator is at hand. */
    public static LocalDate cycleEndOf(int payMonth, int payYear) {
        return schedule.end(YearMonth.of(payYear, payMonth));
    }

    /** Start of the pay cycle that CONTAINS {@code date}. */
    public LocalDate getPayPeriodStartContaining(LocalDate date) {
        return cycleStartContaining(date);
    }

    /** {@link #getPayPeriodStartContaining} where no calculator is at hand. */
    public static LocalDate cycleStartContaining(LocalDate date) {
        return schedule.start(payMonthContaining(date));
    }

    /** The pay month whose cycle holds {@code date}: its own month up to that month's cycle end, the next one after it. */
    public static YearMonth payMonthContaining(LocalDate date) {
        YearMonth month = YearMonth.from(date);
        return date.isAfter(schedule.end(month)) ? month.plusMonths(1) : month;
    }

    /** The pay month whose cycle opens on {@code cycleStart}. */
    public static YearMonth payMonthOfCycleStart(LocalDate cycleStart) {
        YearMonth month = YearMonth.from(cycleStart);
        return cycleStart.getDayOfMonth() >= LATEST_START_DAY_IN_PAY_MONTH ? month.plusMonths(1) : month;
    }

    /**
     * The start of the cycle {@code months} pay months away. Cycle starts are not a month apart when the rule changes or follows
     * working days, so they are never stepped with plusMonths.
     */
    public static LocalDate shiftCycle(LocalDate cycleStart, long months) {
        return schedule.start(payMonthOfCycleStart(cycleStart).plusMonths(months));
    }

    /** "NOV 2026": the label a pay run carries ({@code PayrollRun.periodLabel}) for the cycle opening on {@code cycleStart}. */
    public static String payMonthLabel(LocalDate cycleStart) {
        YearMonth pm = payMonthOfCycleStart(cycleStart);
        return pm.getMonth().name().substring(0, 3) + " " + pm.getYear();
    }

    public LocalDate getPayPeriodEnd(int payMonth, int payYear) {
        return cycleEndOf(payMonth, payYear);
    }

    /**
     * Effective attendance cutoff = last working day on or before the cycle end. This is the operational deadline by which
     * attendance data must be frozen; the cycle window itself does not move.
     */
    public LocalDate getEffectiveCutoffDate(int payMonth, int payYear) {
        LocalDate cutoff = getConfiguredCutoffDate(payMonth, payYear);
        while (!isWorkingDay(cutoff)) {
            cutoff = cutoff.minusDays(1);
        }
        return cutoff;
    }

    /** The cutoff before any weekend/holiday shift: the cycle's last day. */
    public LocalDate getConfiguredCutoffDate(int payMonth, int payYear) {
        return cycleEndOf(payMonth, payYear);
    }

    /** When HR's attendance review is due: {@code reviewDays} working days after the effective cutoff (none: that day). */
    public LocalDate getHrReviewDueDate(int payMonth, int payYear, int reviewDays) {
        LocalDate due = getEffectiveCutoffDate(payMonth, payYear);
        for (int left = reviewDays; left > 0; ) {
            due = due.plusDays(1);
            if (isWorkingDay(due)) left--;
        }
        return due;
    }

    // ─── Working Days Count ───────────────────────────────────────────────

    public int getWorkingDaysInPeriod(int payMonth, int payYear) {
        LocalDate start = getPayPeriodStart(payMonth, payYear);
        LocalDate end   = getPayPeriodEnd(payMonth, payYear);
        int count = 0;
        LocalDate current = start;
        while (!current.isAfter(end)) {
            if (isWorkingDay(current)) count++;
            current = current.plusDays(1);
        }
        return count;
    }

    /**
     * Working days of the cycle of a pay month given the way it is stored on a row ("May", "AUG", "8") and its year;
     * 0 when the month is not recognised, so a caller that caps by it simply leaves its figure alone.
     */
    public int workingDaysOf(String month, Integer year) {
        String canonical = canonicalMonthName(month);
        if (canonical == null || year == null) return 0;
        return getWorkingDaysInPeriod(Month.valueOf(canonical.toUpperCase(java.util.Locale.ENGLISH)).getValue(), year);
    }

    // ─── Calendar Days Count ──────────────────────────────────────────────

    public int getCalendarDaysInPeriod(int payMonth, int payYear) {
        return cycleSpanDays(payMonth, payYear);
    }

    /**
     * Calendar days of a pay month's cycle, both ends included (May 2026 on the default cycle: 21 Apr - 20 May = 30), so a
     * payslip row that never stored its span can still say how many days its cycle had.
     */
    public static int cycleSpanDays(int payMonth, int payYear) {
        return (int) ChronoUnit.DAYS.between(cycleStartOf(payMonth, payYear), cycleEndOf(payMonth, payYear)) + 1;
    }

    // ─── Actual Days for New Joiners ──────────────────────────────────────

    public int getActualWorkingDays(int payMonth, int payYear, LocalDate joinDate) {
        LocalDate periodStart = getPayPeriodStart(payMonth, payYear);
        LocalDate periodEnd   = getPayPeriodEnd(payMonth, payYear);
        LocalDate actualStart = (joinDate != null && joinDate.isAfter(periodStart)) ? joinDate : periodStart;
        if (actualStart.isAfter(periodEnd)) return 0;
        int count = 0;
        LocalDate current = actualStart;
        while (!current.isAfter(periodEnd)) {
            if (isWorkingDay(current)) count++;
            current = current.plusDays(1);
        }
        return count;
    }

    public int getActualCalendarDays(int payMonth, int payYear, LocalDate joinDate) {
        LocalDate periodStart = getPayPeriodStart(payMonth, payYear);
        LocalDate periodEnd   = getPayPeriodEnd(payMonth, payYear);
        LocalDate actualStart = (joinDate != null && joinDate.isAfter(periodStart)) ? joinDate : periodStart;
        if (actualStart.isAfter(periodEnd)) return 0;
        return (int) ChronoUnit.DAYS.between(actualStart, periodEnd) + 1;
    }

    // ─── Salary Day ───────────────────────────────────────────────────────

    public LocalDate getSalaryDay(int payMonth, int payYear) {
        LocalDate lastDay = YearMonth.of(payYear, payMonth).atEndOfMonth();
        while (!isWorkingDay(lastDay)) {
            lastDay = lastDay.minusDays(1);
        }
        return lastDay;
    }

    // ─── Label & Countdown ────────────────────────────────────────────────

    public String getPayPeriodLabel(int payMonth, int payYear) {
        LocalDate start = getPayPeriodStart(payMonth, payYear);
        LocalDate end   = getPayPeriodEnd(payMonth, payYear);
        return start.format(LABEL_FMT) + " → " + end.format(LABEL_FMT);
    }

    public long getDaysUntilSalary(int payMonth, int payYear) {
        return ChronoUnit.DAYS.between(LocalDate.now(), getSalaryDay(payMonth, payYear));
    }

    // ─── Misc ─────────────────────────────────────────────────────────────

    public int getMonthNumber(String monthName) {
        // Accept both "July" and "7" — callers vary.
        try { return Integer.parseInt(monthName.trim()); } catch (NumberFormatException ignored) {}
        return Month.valueOf(monthName.trim().toUpperCase()).getValue();
    }

    /**
     * Canonical month name ("January") for whatever a spreadsheet cell or caller supplies:
     * "JANUARY", "january", "Jan", "Sept", or "1". Null when it isn't a month at all.
     * Payslips are matched everywhere by the exact string "January"…"December" (the employee
     * payslip page, PDF lookup, email request), so a month stored as "JANUARY" was fetched but
     * shown as N/A (BUG-004).
     */
    public static String canonicalMonthName(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        try {
            int n = Integer.parseInt(s);
            return (n >= 1 && n <= 12) ? monthDisplay(Month.of(n)) : null;
        } catch (NumberFormatException ignored) {}
        String u = s.toUpperCase(java.util.Locale.ENGLISH);
        if (u.length() < 3) return null;
        for (Month m : Month.values()) {
            if (m.name().equals(u) || (u.length() <= m.name().length() && m.name().startsWith(u) && u.length() >= 3)) {
                return monthDisplay(m);
            }
        }
        return null;
    }

    private static String monthDisplay(Month m) {
        return m.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH);
    }

    public String getDayOfWeekName(LocalDate date) {
        return date.getDayOfWeek().getDisplayName(
                java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH);
    }
}
