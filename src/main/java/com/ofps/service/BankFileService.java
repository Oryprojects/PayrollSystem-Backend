package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.Employee;
import com.ofps.model.PayrollRecord;
import com.ofps.model.Payslip;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayslipRepository;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class BankFileService {

    private final PayslipRepository payslipRepository;
    private final PayrollRecordRepository payrollRecordRepository;
    private final EmployeeRepository employeeRepository;

    /** One employee's NEFT line — built from either source (run records or legacy payslips). */
    private record BankRow(String employeeId, String name, BigDecimal netPay, String period) {}

    // ═══ Run-scoped (current workflow): build from the per-run computed register ═══
    // This is the correct source for the Run Payroll wizard — it reflects the run's
    // computed net pay as soon as the run is COMPUTED/APPROVED, independent of whether
    // payslip PDFs have been generated yet.

    public List<String> validateBankDetailsForRun(UUID runId) {
        List<PayrollRecord> records = payrollRecordRepository.findByRunId(runId);
        if (records.isEmpty()) {
            return List.of("No computed payroll records for this run. Compute payroll before generating the bank file.");
        }
        List<String> errors = new ArrayList<>();
        for (PayrollRecord r : records) {
            Employee emp = employeeRepository.findByEmployeeId(r.getEmployeeId()).orElse(null);
            if (emp == null) {
                errors.add(r.getEmployeeId() + ": Employee record not found.");
                continue;
            }
            if (isBlank(emp.getBankAccountNumber())) errors.add(emp.getEmployeeId() + " (" + emp.getName() + "): Bank account number missing.");
            if (isBlank(emp.getIfscCode()))          errors.add(emp.getEmployeeId() + " (" + emp.getName() + "): IFSC code missing.");
            if (isBlank(emp.getBankName()))          errors.add(emp.getEmployeeId() + " (" + emp.getName() + "): Bank name missing.");
            if (payableForRecord(r).signum() <= 0)
                errors.add(emp.getEmployeeId() + " (" + emp.getName() + "): Net payable is zero or missing.");
        }
        return errors;
    }

    public byte[] generateBankTransferExcelForRun(UUID runId) throws IOException {
        List<BankRow> rows = payrollRecordRepository.findByRunId(runId).stream()
            .map(r -> new BankRow(r.getEmployeeId(), null, payableForRecord(r),
                    (r.getMonth() != null ? r.getMonth() : "") + " " + (r.getYear() != null ? r.getYear() : "")))
            .collect(Collectors.toList());
        return buildBankExcel(rows);
    }

    // ── Actual bank payout for a register row: the statutory net pay ───────────
    public static java.math.BigDecimal payableForRecord(PayrollRecord r) {
        return Money.nz(r.getNetPay());
    }

    // ─── Legacy (month/year) — kept for the old month-based bank-file endpoint ───
    public List<String> validateBankDetails(String month, int year) {
        List<String> errors = new ArrayList<>();
        List<Payslip> payslips = payslipRepository.findByMonthAndYear(month, year);

        if (payslips.isEmpty()) {
            errors.add("No payslips found for " + month + " " + year + ". Run payroll first.");
            return errors;
        }

        for (Payslip p : payslips) {
            Employee emp = employeeRepository.findByEmployeeId(p.getEmployeeId()).orElse(null);
            if (emp == null) {
                errors.add(p.getEmployeeId() + ": Employee record not found.");
                continue;
            }
            if (isBlank(emp.getBankAccountNumber())) errors.add(emp.getEmployeeId() + " (" + emp.getName() + "): Bank account number missing.");
            if (isBlank(emp.getIfscCode()))          errors.add(emp.getEmployeeId() + " (" + emp.getName() + "): IFSC code missing.");
            if (isBlank(emp.getBankName()))          errors.add(emp.getEmployeeId() + " (" + emp.getName() + "): Bank name missing.");
            if (p.getNetSalary() == null || p.getNetSalary().signum() <= 0)
                errors.add(emp.getEmployeeId() + " (" + emp.getName() + "): Net salary is zero or missing.");
        }
        return errors;
    }

    public byte[] generateBankTransferExcel(String month, int year) throws IOException {
        List<BankRow> rows = payslipRepository.findByMonthAndYear(month, year).stream()
            .map(p -> new BankRow(p.getEmployeeId(), p.getEmployeeName(), p.getNetSalary(),
                    p.getMonth() + " " + p.getYear()))
            .collect(Collectors.toList());
        return buildBankExcel(rows);
    }

    // ─── Shared Excel writer ────────────────────────────────────────────────────
    private byte[] buildBankExcel(List<BankRow> rows) throws IOException {
        Map<String, Employee> empMap = employeeRepository.findAll()
            .stream()
            .collect(Collectors.toMap(Employee::getEmployeeId, e -> e, (a, b) -> a));

        try (Workbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {

            Sheet sheet = workbook.createSheet("Bank Transfer");

            CellStyle headerStyle = workbook.createCellStyle();
            headerStyle.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            Font whiteFont = workbook.createFont();
            whiteFont.setColor(IndexedColors.WHITE.getIndex());
            whiteFont.setBold(true);
            headerStyle.setFont(whiteFont);

            CellStyle amountStyle = workbook.createCellStyle();
            DataFormat format = workbook.createDataFormat();
            amountStyle.setDataFormat(format.getFormat("#,##0.00"));

            String[] columns = {
                "S.No", "Employee ID", "Employee Name",
                "Bank Name", "Account Number", "IFSC Code",
                "Net Pay (₹)", "Month", "Remarks"
            };
            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < columns.length; i++) {
                Cell cell = headerRow.createCell(i);
                cell.setCellValue(columns[i]);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(i, 5000);
            }

            int rowIdx = 1;
            // BigDecimal running total — this used to accumulate in `double`, which is
            // exactly the "no double for money" anti-pattern CLAUDE.md §6.4 bans; kept
            // consistent with ComputationSummaryDTO.totalPayable's BigDecimal sum below.
            BigDecimal totalNetPay = Money.zero();
            List<String> excludedEmployeeIds = new ArrayList<>();

            for (BankRow br : rows) {
                Employee emp = empMap.get(br.employeeId());

                Row row = sheet.createRow(rowIdx++);
                row.createCell(0).setCellValue(rowIdx - 1);
                row.createCell(1).setCellValue(br.employeeId());

                if (emp == null) {
                    // No matching Employee row for this PayrollRecord (e.g. the seeder
                    // rewrote the employee's ID after the record was created — see
                    // CLAUDE.md's employee-ID-stability guidance). We cannot wire money
                    // without bank details, so this employee is excluded from totalNetPay
                    // — but the row is still shown (not silently dropped) so the file is
                    // self-reconciling against ComputationSummaryDTO.totalPayable, which
                    // sums ALL run records with no such filter. Previously this employee
                    // vanished from the file entirely with no trace, so the file's own
                    // TOTAL cell silently came in lower than the "Total Payable to Bank"
                    // figure shown on the Payment stage, with no way to tell why.
                    row.createCell(2).setCellValue(br.name() != null ? br.name() : "");
                    row.createCell(3).setCellValue("");
                    row.createCell(4).setCellValue("");
                    row.createCell(5).setCellValue("");
                    Cell amountCell = row.createCell(6);
                    amountCell.setCellValue(Money.dbl(br.netPay()));
                    amountCell.setCellStyle(amountStyle);
                    row.createCell(7).setCellValue(br.period());
                    row.createCell(8).setCellValue("EXCLUDED — employee record not found");
                    excludedEmployeeIds.add(br.employeeId());
                    continue;
                }

                double netPay = Money.dbl(br.netPay());

                row.createCell(2).setCellValue(emp.getName() != null ? emp.getName() : (br.name() != null ? br.name() : ""));
                row.createCell(3).setCellValue(emp.getBankName() != null ? emp.getBankName() : "");
                row.createCell(4).setCellValue(emp.getBankAccountNumber() != null ? emp.getBankAccountNumber() : "");
                row.createCell(5).setCellValue(emp.getIfscCode() != null ? emp.getIfscCode() : "");

                Cell amountCell = row.createCell(6);
                amountCell.setCellValue(netPay);
                amountCell.setCellStyle(amountStyle);

                row.createCell(7).setCellValue(br.period());
                row.createCell(8).setCellValue("Salary Transfer");

                totalNetPay = Money.add(totalNetPay, Money.nz(br.netPay()));
            }

            Row totalRow = sheet.createRow(rowIdx + 1);
            totalRow.createCell(1).setCellValue("TOTAL");
            Cell totalCell = totalRow.createCell(6);
            totalCell.setCellValue(Money.dbl(totalNetPay));
            totalCell.setCellStyle(amountStyle);

            if (!excludedEmployeeIds.isEmpty()) {
                Row noteRow = sheet.createRow(rowIdx + 2);
                noteRow.createCell(1).setCellValue(
                        excludedEmployeeIds.size() + " employee(s) excluded from TOTAL — no matching "
                                + "employee record, run bank-file validation before payment: "
                                + String.join(", ", excludedEmployeeIds));
            }

            workbook.write(out);
            return out.toByteArray();
        }
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
