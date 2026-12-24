package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PayChangeControllerTest {

    @Test
    @SuppressWarnings("unchecked")
    void listsOnlyNetPayThatMovedMoreThanTwentyPercent() {
        var runs = mock(PayrollRunRepository.class);
        var records = mock(PayrollRecordRepository.class);
        PayrollRun october = run("October", LocalDate.of(2026, 9, 21), LocalDate.of(2026, 10, 20));
        PayrollRun september = run("September", LocalDate.of(2026, 8, 21), LocalDate.of(2026, 9, 20));
        when(runs.findById(october.getId())).thenReturn(Optional.of(october));
        when(runs.findFirstByMonthAndYearOrderByCreatedAtDesc("September", 2026)).thenReturn(Optional.of(september));
        when(records.findByRunId(september.getId())).thenReturn(List.of(rec("UP", "50000"), rec("DOWN", "80000"), rec("SAME", "40000")));
        when(records.findByRunId(october.getId())).thenReturn(
                List.of(rec("UP", "62000"), rec("DOWN", "0"), rec("SAME", "48000"), rec("NEW", "90000")));

        PayChangeController ctrl = controller(runs, records, mock(EmployeeRepository.class));

        Map<String, Object> body = ctrl.payChanges(october.getId()).getBody().getData();

        assertThat(body.get("comparedWith")).isEqualTo("September 2026");
        // exactly 20% is not "more than", and a new joiner has nothing to compare with
        assertThat((List<Map<String, Object>>) body.get("changes")).extracting(m -> m.get("employeeId"), m -> m.get("percent"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("DOWN", new BigDecimal("-100.0")),
                        org.assertj.core.groups.Tuple.tuple("UP", new BigDecimal("24.0")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void ignoresMidCycleJoinerAndLeaverProrationWhenMonthlyRateIsUnchanged() {
        var runs = mock(PayrollRunRepository.class);
        var records = mock(PayrollRecordRepository.class);
        var empRepo = mock(EmployeeRepository.class);

        PayrollRun september = run("September", LocalDate.of(2026, 8, 21), LocalDate.of(2026, 9, 20));
        PayrollRun october = run("October", LocalDate.of(2026, 9, 21), LocalDate.of(2026, 10, 20));
        when(runs.findById(october.getId())).thenReturn(Optional.of(october));
        when(runs.findByMonthAndYearOrderByCreatedAtDesc("September", 2026)).thenReturn(List.of(september));

        Employee joiner = emp("EMP-JOIN", "Somu", LocalDate.of(2026, 9, 1), null);
        Employee leaver = emp("EMP-EXIT", "Lokesh", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 10, 5)); // 15/30 days in Oct
        when(empRepo.findAll()).thenReturn(List.of(joiner, leaver));

        when(records.findByRunId(september.getId())).thenReturn(List.of(rec("EMP-JOIN", "9677"), rec("EMP-EXIT", "15000")));
        when(records.findByRunId(october.getId())).thenReturn(List.of(rec("EMP-JOIN", "15000"), rec("EMP-EXIT", "7500")));

        PayChangeController ctrl = controller(runs, records, empRepo);
        Map<String, Object> body = ctrl.payChanges(october.getId()).getBody().getData();

        assertThat((List<Map<String, Object>>) body.get("changes")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void ignoresPriorMonthOneOffBonusAndExplainsCurrentMonthBonusOrLop() {
        var runs = mock(PayrollRunRepository.class);
        var records = mock(PayrollRecordRepository.class);
        var empRepo = mock(EmployeeRepository.class);

        PayrollRun september = run("September", LocalDate.of(2026, 8, 21), LocalDate.of(2026, 9, 20));
        PayrollRun october = run("October", LocalDate.of(2026, 9, 21), LocalDate.of(2026, 10, 20));
        when(runs.findById(october.getId())).thenReturn(Optional.of(october));
        when(runs.findByMonthAndYearOrderByCreatedAtDesc("September", 2026)).thenReturn(List.of(september));

        Employee bonusPrev = emp("EMP-PREV-BON", "Thanusree", LocalDate.of(2024, 7, 8), null);
        Employee bonusCurr = emp("EMP-CURR-BON", "Priya", LocalDate.of(2024, 7, 8), null);
        when(empRepo.findAll()).thenReturn(List.of(bonusPrev, bonusCurr));

        PayrollRecord prevBonusRec = rec("EMP-PREV-BON", "87231");
        prevBonusRec.setGrossEarnings(new BigDecimal("100000"));
        prevBonusRec.setBonus(new BigDecimal("40000"));
        prevBonusRec.setTds(new BigDecimal("10769"));

        PayrollRecord currNormalRec = rec("EMP-PREV-BON", "55551");
        currNormalRec.setGrossEarnings(new BigDecimal("60000"));
        currNormalRec.setTds(new BigDecimal("2449"));

        PayrollRecord currBonusRec = rec("EMP-CURR-BON", "75000");
        currBonusRec.setGrossEarnings(new BigDecimal("80000"));
        currBonusRec.setBonus(new BigDecimal("20000"));

        when(records.findByRunId(september.getId())).thenReturn(List.of(prevBonusRec, rec("EMP-CURR-BON", "55551")));
        when(records.findByRunId(october.getId())).thenReturn(List.of(currNormalRec, currBonusRec));

        PayChangeController ctrl = controller(runs, records, empRepo);
        List<Map<String, Object>> changes = (List<Map<String, Object>>) ctrl.payChanges(october.getId()).getBody().getData().get("changes");

        // Thanusree's return to normal pay after a September bonus is NOT flagged; Priya's October bonus IS flagged with a reason.
        assertThat(changes).hasSize(1);
        assertThat(changes.get(0)).containsEntry("employeeId", "EMP-CURR-BON");
        assertThat((String) changes.get(0).get("reason")).contains("includes ₹20,000 bonus");
    }

    private static PayChangeController controller(PayrollRunRepository runs, PayrollRecordRepository records, EmployeeRepository empRepo) {
        PayChangeController ctrl = new PayChangeController();
        ReflectionTestUtils.setField(ctrl, "runs", runs);
        ReflectionTestUtils.setField(ctrl, "records", records);
        ReflectionTestUtils.setField(ctrl, "employees", empRepo);
        return ctrl;
    }

    private static PayrollRun run(String month, LocalDate start, LocalDate end) {
        PayrollRun r = new PayrollRun();
        r.setId(UUID.randomUUID());
        r.setMonth(month);
        r.setYear(2026);
        r.setCycleStart(start);
        r.setCycleEnd(end);
        return r;
    }

    private static Employee emp(String id, String name, LocalDate join, LocalDate exit) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setJoinDate(join);
        e.setLastWorkingDay(exit);
        return e;
    }

    private static PayrollRecord rec(String employeeId, String net) {
        PayrollRecord r = new PayrollRecord();
        r.setEmployeeId(employeeId);
        r.setNetPay(new BigDecimal(net));
        return r;
    }
}
