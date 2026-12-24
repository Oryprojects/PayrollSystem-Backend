package com.ofps.service;

import com.ofps.model.PayCycleChange;
import com.ofps.repository.PayCycleChangeRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * The company's choice of pay cycle (owner, 2026-12-15). A choice starts from the next pay month that nothing has been done for,
 * so that no month already worked on changes its dates, and it is published to {@link PayPeriodCalculator} for all date maths.
 */
@Service
public class PayCycleService {

    private static final Logger LOG = LoggerFactory.getLogger(PayCycleService.class);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH);
    /** How far ahead dates stored as "the start of that pay month's cycle" are carried to the new rule. */
    private static final int MONTHS_OF_DATES_MOVED = 36;

    /** Every column that names a pay month by the first day of its cycle. */
    private static final List<String[]> CYCLE_START_COLUMNS = List.of(
            new String[]{"compensation_requests", "effective_from"},
            new String[]{"compensation_requests", "relates_from"},
            new String[]{"compensation_requests", "relates_to"},
            new String[]{"salary_revisions", "effective_from"},
            new String[]{"salary_components", "effective_from"},
            new String[]{"salary_structure_change_requests", "effective_from"});

    @Autowired private PayCycleChangeRepository changes;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private AuditLogService auditLogService;

    /** The outcome of a choice: whether anything changed, the pay month it starts from, and how many stored dates moved. */
    public record Applied(boolean changed, YearMonth from, int datesMoved) {}

    @PostConstruct
    void load() {
        PayPeriodCalculator.useSchedule(read());
    }

    /** The other server instance picks a change up here. */
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void refresh() {
        try {
            load();
        } catch (Exception e) {
            LOG.warn("The pay cycle choice could not be read, so the one already in use stays: {}", e.getMessage());
        }
    }

    private PayCycleSchedule read() {
        Map<YearMonth, PayCycleRule> map = new TreeMap<>();
        for (PayCycleChange c : changes.findAll()) {
            map.put(YearMonth.from(c.getFromMonth()), PayCycleRule.valueOf(c.getRule()));
        }
        return new PayCycleSchedule(map);
    }

    /** The first pay month a new choice can start from: after the current one and after any month with attendance or a run. */
    public YearMonth firstChangeableMonth(LocalDate today) {
        YearMonth from = PayPeriodCalculator.payMonthContaining(today).plusMonths(1);
        for (String sql : List.of("select max(cycle_end) from payroll_runs", "select max(period_end) from attendance_periods")) {
            Date used = jdbc.queryForObject(sql, Date.class);
            if (used == null) continue;
            YearMonth after = YearMonth.from(used.toLocalDate()).plusMonths(1);
            if (after.isAfter(from)) from = after;
        }
        return from;
    }

    @Transactional
    public Applied choose(PayCycleRule rule, String actor, LocalDate today) {
        PayCycleSchedule before = read();
        PayPeriodCalculator.useSchedule(before);
        if (rule == before.latestRule()) return new Applied(false, null, 0);

        YearMonth from = firstChangeableMonth(today);
        NavigableMap<YearMonth, PayCycleRule> kept = new TreeMap<>(before.changes().headMap(from, false));
        PayCycleRule inForce = kept.isEmpty() ? PayCycleRule.DAY_20 : kept.lastEntry().getValue();

        // a change still waiting to start is replaced, not stacked up
        changes.deleteAll(changes.findAll().stream()
                .filter(c -> !YearMonth.from(c.getFromMonth()).isBefore(from)).toList());
        changes.flush();
        if (rule != inForce) {
            PayCycleChange change = new PayCycleChange();
            change.setFromMonth(from.atDay(1));
            change.setRule(rule.name());
            change.setChangedBy(actor);
            change.setChangedAt(LocalDateTime.now());
            changes.save(change);
            kept.put(from, rule);
        }

        PayCycleSchedule after = new PayCycleSchedule(kept);
        int moved = moveCycleDates(before, after, from);
        auditLogService.log(actor, "PAY_CYCLE_CHANGED", "PAYROLL", "Pay cycle set to " + rule + " from "
                + from.format(MONTH) + " pay (" + moved + " stored dates moved to the new cycle starts)");
        publishAfterCommit(after);
        return new Applied(true, from, moved);
    }

    private int moveCycleDates(PayCycleSchedule before, PayCycleSchedule after, YearMonth from) {
        int moved = 0;
        for (int i = 0; i < MONTHS_OF_DATES_MOVED; i++) {
            YearMonth month = from.plusMonths(i);
            LocalDate was = before.start(month);
            LocalDate now = after.start(month);
            if (was.equals(now)) continue;
            for (String[] column : CYCLE_START_COLUMNS) {
                moved += jdbc.update("update " + column[0] + " set " + column[1] + " = ? where " + column[1] + " = ?",
                        Date.valueOf(now), Date.valueOf(was));
            }
        }
        return moved;
    }

    private void publishAfterCommit(PayCycleSchedule next) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            PayPeriodCalculator.useSchedule(next);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                PayPeriodCalculator.useSchedule(next);
            }
        });
    }

    /** What the settings screen shows: the choice, when it starts, and what each option would mean if chosen now. */
    public Map<String, Object> describe(LocalDate today) {
        PayCycleSchedule schedule = read();
        YearMonth current = PayPeriodCalculator.payMonthContaining(today);
        YearMonth from = firstChangeableMonth(today);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rule", schedule.latestRule().name());
        out.put("ruleInForce", schedule.ruleFor(current).name());
        out.put("current", cycleView(schedule, current));
        // the newest change, while it has not started yet
        Map.Entry<YearMonth, PayCycleRule> latest = schedule.changes().lastEntry();
        out.put("pending", latest != null && latest.getKey().isAfter(current)
                ? cycleView(schedule, latest.getKey()) : null);
        out.put("nextCycleStart", schedule.start(current.plusMonths(1)).toString());

        List<Map<String, Object>> options = new ArrayList<>();
        for (PayCycleRule rule : PayCycleRule.values()) {
            NavigableMap<YearMonth, PayCycleRule> map = new TreeMap<>(schedule.changes().headMap(from, false));
            map.put(from, rule);
            PayCycleSchedule trial = new PayCycleSchedule(map);
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("rule", rule.name());
            option.put("first", cycleView(trial, from));
            option.put("then", cycleView(trial, from.plusMonths(1)));
            options.add(option);
        }
        out.put("options", options);
        return out;
    }

    private Map<String, Object> cycleView(PayCycleSchedule schedule, YearMonth month) {
        LocalDate start = schedule.start(month);
        LocalDate end = schedule.end(month);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("month", month.format(MONTH).toUpperCase(Locale.ENGLISH));
        view.put("start", start.toString());
        view.put("end", end.toString());
        view.put("days", ChronoUnit.DAYS.between(start, end) + 1);
        return view;
    }
}
