package com.ofps.controller;

import com.ofps.model.Employee;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRunRepository;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * The downloaded attendance template's "Att%" summary column showed #VALUE! for every
 * row on a freshly downloaded, unfilled template (user-reported, screenshot). Root
 * cause: colLetter() takes a 1-based Excel column number (correctly used for ds/de two
 * lines above in buildTemplate() via colLetter(DAY_START+1)/colLetter(DAY_END+1)), but
 * the Att% formula's woRef/hlRef/prRef passed 0-based SUMM_START-derived indices
 * straight through, missing that +1 — so every reference landed one column to the
 * LEFT of the intended cell. prRef in particular resolved to the last day-of-cycle
 * attendance cell (a text cell holding "P"/"A"/"WO"/"") instead of the numeric
 * Present-count cell, and dividing text by a number is exactly Excel's #VALUE!.
 *
 * Note: POI's default (un-evaluated) cached value for a fresh formula cell reads back
 * as a benign NUMERIC 0.0 regardless of whether the formula itself is valid — so
 * asserting on getCachedFormulaResultType() alone would pass even against the broken
 * formula. These tests explicitly run POI's own FormulaEvaluator (same semantics as
 * Excel) to force a real computation, which is the only way to actually catch this.
 */
@ExtendWith(MockitoExtension.class)
class AttendanceTemplateControllerTest {

    @Mock private PayrollRunRepository payrollRunRepository;
    @Mock private EmployeeRepository employeeRepository;
    @Mock private com.ofps.service.PayPeriodCalculator payPeriodCalculator;
    @InjectMocks private AttendanceTemplateController controller;

    private Employee employee(String id, String name) {
        Employee e = new Employee();
        e.setEmployeeId(id);
        e.setName(name);
        e.setDepartment("Engineering");
        e.setStatus("Active");
        return e;
    }

    @Test
    @DisplayName("a freshly downloaded, unfilled template has a correctly evaluated Att% column, not #VALUE!")
    void freshTemplate_attPercentColumn_isEvaluated_notValueError() throws Exception {
        when(employeeRepository.findAll()).thenReturn(List.of(
                employee("EMP-2024-001", "Asha Rao"),
                employee("EMP-2024-002", "Ravi Teja")
        ));

        ResponseEntity<byte[]> resp = controller.downloadTemplate("2026-08-21", "2026-09-20", null);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            XSSFSheet sheet = wb.getSheetAt(0);
            // Row 5 (0-based) is the first employee data row. S.No, Emp Code, Name, Dept,
            // Month, Year = 6 info cols [0-5], 31 day cols G..AK [6-36], then Month Days/
            // Working Days/Present/Paid Leave/Holidays/Week Offs/LOP/Att% = AL..AS [37-44]
            // (8 summary columns since 2026-09-10, was 6/AL..AQ before Month Days + Working
            // Days were added — see SUMM_* constants in AttendanceTemplateController).
            Cell attCell = sheet.getRow(5).getCell(44); // SUMM_START(37) + SUMM_ATTPCT(7) = 44 → column AS
            assertThat(attCell.getCellType()).isEqualTo(CellType.FORMULA);

            // S.No (col 0) must be pre-populated with numeric serial numbers (1, 2, ...) so
            // it displays immediately even in Protected View without formula evaluation.
            assertThat(sheet.getRow(5).getCell(0).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(sheet.getRow(5).getCell(0).getNumericCellValue()).isEqualTo(1.0);
            assertThat(sheet.getRow(6).getCell(0).getCellType()).isEqualTo(CellType.NUMERIC);
            assertThat(sheet.getRow(6).getCell(0).getNumericCellValue()).isEqualTo(2.0);

            // The un-evaluated cache POI ships by default (before any fix) may look
            // benign (e.g. NUMERIC 0.0) — that's not what a real spreadsheet engine
            // does. Run POI's OWN formula evaluator (same semantics as Excel) to see
            // what actually happens when this exact formula chain is computed for
            // real, which is what the user's screenshot's #VALUE! reflects.
            FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
            CellType evaluated = evaluator.evaluateFormulaCell(attCell);
            assertThat(evaluated)
                    .as("Att% must evaluate to a real number, not #VALUE! — a brand-new "
                            + "template has 0 Present days against a non-zero denominator "
                            + "(31 total days minus weekends), which is plain division, not "
                            + "a genuine divide-by-zero or type-mismatch case.")
                    .isEqualTo(CellType.NUMERIC);
            assertThat(attCell.getNumericCellValue()).isEqualTo(0.0);
        }
    }

    @Test
    @DisplayName("every summary column (Month Days..Att%) evaluates cleanly, none resolve to #VALUE!")
    void freshTemplate_allSummaryColumns_evaluateWithoutError() throws Exception {
        when(employeeRepository.findAll()).thenReturn(List.of(employee("EMP-1", "Asha")));

        ResponseEntity<byte[]> resp = controller.downloadTemplate("2026-08-21", "2026-09-20", null);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            var row = wb.getSheetAt(0).getRow(5);
            FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
            // AL..AS: Month Days, Working Days, Present, Paid Leave, Holidays, WeekOffs,
            // LOP, Att%. Month Days (37) is a plain constant, not a formula — POI's
            // evaluateFormulaCell returns CellType._NONE for a non-formula cell (it's
            // not a pass-through of the cell's own type), so it's checked directly
            // instead; 38-44 are genuine formula cells run through the real evaluator.
            assertThat(row.getCell(37).getCellType()).isEqualTo(CellType.NUMERIC);
            for (int col = 38; col <= 44; col++) {
                Cell c = row.getCell(col);
                assertThat(evaluator.evaluateFormulaCell(c))
                        .as("column index " + col + " (0-based) must evaluate to a real number")
                        .isEqualTo(CellType.NUMERIC);
            }
            // Month Days is the CYCLE SPAN the downloaded file covers (Aug21-Sep20 = 31 days), not
            // the pay month's calendar length (September = 30): product decision 2026-09-11, kept in
            // sync with PayrollAttendanceSyncService so the template and the app agree after upload.
            // (This test used to expect 30, the earlier same-month rule that the decision reversed.)
            // Working Days is built from the same 31-day span minus week-offs/holidays, so it must
            // be less than the span.
            assertThat(row.getCell(37).getNumericCellValue()).isEqualTo(31.0);
            assertThat(row.getCell(38).getNumericCellValue()).isLessThan(31.0);
        }
    }

    @Test
    @DisplayName("template summary formulas treat HL (other half LOP) and HP (other half paid leave) as two different half-days")
    void summaryFormulas_splitTheTwoHalfDayKinds() throws Exception {
        when(employeeRepository.findAll()).thenReturn(List.of(employee("EMP-1", "Asha")));

        ResponseEntity<byte[]> resp = controller.downloadTemplate("2026-08-21", "2026-09-20", null);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            var sheet = wb.getSheetAt(0);
            var row = sheet.getRow(5);
            // Day columns start at index 6. Overwrite the first nine with: 5 P, 1 HL, 1 HP, 1 A, 1 LOP.
            String[] codes = {"P", "P", "P", "P", "P", "HL", "HP", "A", "LOP"};
            for (int i = 0; i < codes.length; i++) row.getCell(6 + i).setCellValue(codes[i]);

            FormulaEvaluator evaluator = wb.getCreationHelper().createFormulaEvaluator();
            evaluator.clearAllCachedResultValues();
            double present  = evaluator.evaluate(row.getCell(39)).getNumberValue();
            double paidLeave = evaluator.evaluate(row.getCell(40)).getNumberValue();
            double lop      = evaluator.evaluate(row.getCell(43)).getNumberValue();

            assertThat(present).isEqualTo(6.0);      // 5 P + 0.5 (HL) + 0.5 (HP)
            assertThat(paidLeave).isEqualTo(1.5);    // 1 A + 0.5 (HP)
            assertThat(lop).isEqualTo(1.5);          // 1 LOP + 0.5 (HL); the HP adds none
        }
    }

    @Test
    @DisplayName("template legend and Status Guide explain both half-day kinds")
    void legendAndGuide_listBothHalfDayKinds() throws Exception {
        when(employeeRepository.findAll()).thenReturn(List.of(employee("EMP-1", "Asha")));
        ResponseEntity<byte[]> resp = controller.downloadTemplate("2026-08-21", "2026-09-20", null);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            String legend = wb.getSheetAt(0).getRow(1).getCell(0).getStringCellValue();
            assertThat(legend).contains("A = Absent (Paid Leave)")
                    .contains("HL = Half Day, other half LOP")
                    .contains("HP = Half Day, other half Paid Leave");

            var guide = wb.getSheet("Status Guide");
            java.util.Map<String, String> byCode = new java.util.HashMap<>();
            for (int r = 1; r <= guide.getLastRowNum(); r++) {
                byCode.put(guide.getRow(r).getCell(0).getStringCellValue(), guide.getRow(r).getCell(2).getStringCellValue());
            }
            assertThat(byCode.get("HL")).contains("0.5 LOP");
            assertThat(byCode.get("HP")).contains("NO pay deduction");
            assertThat(byCode.get("A")).contains("PAID LEAVE");
        }
    }

    @Test
    @DisplayName("HR-ATT-005: a company-calendar weekday holiday is pre-filled PH and taken out of Working Days")
    void companyHolidayIsPreFilledAsPublicHoliday() throws Exception {
        when(employeeRepository.findAll()).thenReturn(List.of(employee("EMP-2024-001", "Asha Rao")));
        when(payPeriodCalculator.isHoliday(any(LocalDate.class))).thenReturn(false);
        when(payPeriodCalculator.isHoliday(LocalDate.of(2026, 9, 1))).thenReturn(true);   // a Tuesday in Aug 21 - Sep 20

        ResponseEntity<byte[]> resp = controller.downloadTemplate("2026-08-21", "2026-09-20", null);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(resp.getBody()))) {
            XSSFSheet sheet = wb.getSheetAt(0);
            // day cells start at column index 6 (G); Aug 21 is day 0, Sep 1 is day 11
            assertThat(sheet.getRow(5).getCell(6 + 11).getStringCellValue()).isEqualTo("PH");
            assertThat(sheet.getRow(5).getCell(6 + 12).getStringCellValue()).isEmpty();      // Sep 2, an ordinary working day
            assertThat(sheet.getRow(5).getCell(6 + 1).getStringCellValue()).isEqualTo("WO"); // Aug 22 is a Saturday

            FormulaEvaluator ev = wb.getCreationHelper().createFormulaEvaluator();
            double workingDays = ev.evaluate(sheet.getRow(5).getCell(38)).getNumberValue();  // Working Days (AM)
            // 31 cycle days - 9 weekend days (Aug 22,23,29,30, Sep 5,6,12,13,19,20) ... counted by the sheet itself
            long weekends = java.util.stream.IntStream.range(0, 31)
                    .filter(i -> LocalDate.of(2026, 8, 21).plusDays(i).getDayOfWeek().getValue() >= 6).count();
            assertThat(workingDays).isEqualTo(31 - weekends - 1);                             // the holiday is not a working day
        }
    }

    @Test
    @DisplayName("an employee who joins after the cycle ends is left out, and the response says who and why")
    void lateJoinerIsListedAsExcludedWithReason() throws Exception {
        Employee late = employee("EMP-2026-005", "Manisha B");
        late.setJoinDate(LocalDate.of(2026, 9, 25));   // after the Aug 21 - Sep 20 cycle
        Employee odd = employee("EMP-2026-006", "Some Intern");
        odd.setStatus("Intern");
        when(employeeRepository.findAll()).thenReturn(List.of(employee("EMP-2024-001", "Asha Rao"), late, odd));

        ResponseEntity<byte[]> resp = controller.downloadTemplate("2026-08-21", "2026-09-20", null);

        assertThat(resp.getHeaders().getFirst("X-Roster-Count")).isEqualTo("1");
        String excluded = java.net.URLDecoder.decode(resp.getHeaders().getFirst("X-Roster-Excluded"),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(excluded).contains("EMP-2026-005 Manisha B: joins 2026-09-25, after this cycle ends (2026-09-20)");
        assertThat(excluded).contains("EMP-2026-006 Some Intern: status is \"Intern\"");
        assertThat(excluded).doesNotContain("EMP-2024-001");
    }

    @Test
    @DisplayName("someone terminated mid-cycle is IN the template; a leaver with no last working day, or gone before it, is listed with the right reason")
    void leaversAreInTheTemplateWhenTheyWorkedPartOfTheCycle() throws Exception {
        Employee midCycle = employee("EMP-2026-007", "Mid Cycle Leaver");
        midCycle.setStatus("Terminated");
        midCycle.setLastWorkingDay(LocalDate.of(2026, 9, 5));    // inside Aug 21 - Sep 20
        Employee noDate = employee("EMP-2026-008", "No Date Leaver");
        noDate.setStatus("Terminated");                           // marked Terminated before a last working day was required
        Employee earlier = employee("EMP-2026-009", "Earlier Leaver");
        earlier.setStatus("Terminated");
        earlier.setLastWorkingDay(LocalDate.of(2026, 8, 10));    // before the cycle started
        when(employeeRepository.findAll()).thenReturn(List.of(employee("EMP-2024-001", "Asha Rao"), midCycle, noDate, earlier));

        ResponseEntity<byte[]> resp = controller.downloadTemplate("2026-08-21", "2026-09-20", null);

        assertThat(resp.getHeaders().getFirst("X-Roster-Count")).isEqualTo("2");
        String excluded = java.net.URLDecoder.decode(resp.getHeaders().getFirst("X-Roster-Excluded"),
                java.nio.charset.StandardCharsets.UTF_8);
        assertThat(excluded).doesNotContain("EMP-2026-007");
        assertThat(excluded).contains("EMP-2026-008 No Date Leaver: status is \"Terminated\" but no last working day is recorded");
        assertThat(excluded).contains("EMP-2026-009 Earlier Leaver: left on 2026-08-10, before this cycle starts (2026-08-21)");
    }
}
