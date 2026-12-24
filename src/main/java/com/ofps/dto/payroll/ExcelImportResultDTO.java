package com.ofps.dto.payroll;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

/**
 * Result of an Excel attendance fallback upload, with a per-row validation report.
 * {@code accepted == false} means the upload was REJECTED and NOTHING was imported
 * (all-or-nothing); {@code errors} carries the blocking/global reasons (missing header,
 * employees in the run absent from the file, etc.).
 */
@Data
public class ExcelImportResultDTO {
    private UUID runId;
    private boolean accepted;     // false → rejected, zero records written
    private int totalRows;
    private int imported;         // records written (0 unless accepted)
    private String runStatus;
    private List<RowResult> rows; // per-row report
    private List<String> errors;  // blocking / global errors

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RowResult {
        private int rowNumber;        // 1-based spreadsheet row
        private String employeeCode;
        private boolean ok;
        private List<String> messages;
    }
}
