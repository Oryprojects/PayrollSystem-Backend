package com.ofps.service;

import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayslipRepository;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * BankFileService's run-scoped Excel export used to silently `continue`-skip any
 * PayrollRecord whose employeeId had no matching Employee row, dropping BOTH the row
 * and its amount from the file's own TOTAL — while ComputationSummaryDTO.totalPayable
 * (shown on the Payment stage as "Total Payable to Bank") sums every run record with
 * no such filter. Whenever a record's Employee can't be resolved (a real occurrence
 * here — see the seeded-employee-ID drift this project has hit before), the downloaded
 * file's TOTAL came in lower than what the UI told the user to expect, with nothing in
 * the file explaining why. Fixed to still show the row (flagged, not wired) and note
 * the exclusion, while keeping it out of TOTAL (it genuinely cannot be paid without
 * bank details).
 */
@ExtendWith(MockitoExtension.class)
class BankFileServiceTest {

    @Mock private PayslipRepository payslipRepository;
    @Mock private PayrollRecordRepository payrollRecordRepository;
    @Mock private EmployeeRepository employeeRepository;

    private BankFileService service() {
        return new BankFileService(payslipRepository, payrollRecordRepository, employeeRepository);
    }

    private PayrollRecord record(UUID runId, String employeeId, double netPay) {
        return PayrollRecord.builder()
                .runId(runId).employeeId(employeeId)
                .netPay(BigDecimal.valueOf(netPay))
                .month("November").year(2026)
                .build();
    }

    private Employee employee(String employeeId, String name) {
        Employee e = new Employee();
        e.setEmployeeId(employeeId);
        e.setName(name);
        e.setBankName("HDFC Bank");
        e.setBankAccountNumber("123456789012");
        e.setIfscCode("HDFC0001234");
        return e;
    }

    @Test
    @DisplayName("an employee with no matching Employee record is shown (flagged) but excluded from TOTAL, not silently dropped")
    void unmatchedEmployeeExcludedFromTotalButNotFromFile() throws Exception {
        UUID runId = UUID.randomUUID();
        when(payrollRecordRepository.findByRunId(runId)).thenReturn(List.of(
                record(runId, "EMP001", 50_000),
                record(runId, "EMP002", 30_000),
                record(runId, "EMP999", 20_000) // orphaned: no Employee row below
        ));
        when(employeeRepository.findAll()).thenReturn(List.of(
                employee("EMP001", "Asha Rao"),
                employee("EMP002", "Ravi Teja")
        ));

        byte[] xlsx = service().generateBankTransferExcelForRun(runId);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);

            // All three records get a row — EMP999 is not silently dropped.
            Row emp999Row = sheet.getRow(3);
            assertThat(emp999Row.getCell(1).getStringCellValue()).isEqualTo("EMP999");
            assertThat(emp999Row.getCell(8).getStringCellValue()).contains("EXCLUDED");
            assertThat(emp999Row.getCell(4).getStringCellValue()).isEmpty(); // no account number to pay to

            // TOTAL only counts the two resolvable employees (80,000), not all three (100,000).
            Row totalRow = sheet.getRow(5);
            assertThat(totalRow.getCell(1).getStringCellValue()).isEqualTo("TOTAL");
            assertThat(totalRow.getCell(6).getNumericCellValue()).isEqualTo(80_000.00);

            // A note row explains the exclusion instead of leaving the lower TOTAL unexplained.
            Row noteRow = sheet.getRow(6);
            assertThat(noteRow.getCell(1).getStringCellValue()).contains("EMP999").contains("excluded");
        }
    }

    @Test
    @DisplayName("when every record resolves to an Employee, TOTAL is the plain sum (no note row)")
    void allMatched_totalIsPlainSum_noExclusionNote() throws Exception {
        UUID runId = UUID.randomUUID();
        when(payrollRecordRepository.findByRunId(runId)).thenReturn(List.of(
                record(runId, "EMP001", 50_000),
                record(runId, "EMP002", 30_000)
        ));
        when(employeeRepository.findAll()).thenReturn(List.of(
                employee("EMP001", "Asha Rao"),
                employee("EMP002", "Ravi Teja")
        ));

        byte[] xlsx = service().generateBankTransferExcelForRun(runId);

        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            Sheet sheet = wb.getSheetAt(0);
            Row totalRow = sheet.getRow(4);
            assertThat(totalRow.getCell(1).getStringCellValue()).isEqualTo("TOTAL");
            assertThat(totalRow.getCell(6).getNumericCellValue()).isEqualTo(80_000.00);
            assertThat(sheet.getRow(5)).isNull(); // no exclusion note when nothing was excluded
        }
    }
}
