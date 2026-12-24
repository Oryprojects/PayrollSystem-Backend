package com.ofps.controller;

import com.ofps.dto.ApiResponse;
import com.ofps.dto.payroll.AttendanceSyncResultDTO;
import com.ofps.exception.ResourceNotFoundException;
import com.ofps.model.PayrollAttendanceRecord;
import com.ofps.repository.PayrollAttendanceRecordRepository;
import com.ofps.service.PayrollAttendanceSyncService;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@CrossOrigin(origins = {
        "http://localhost:5173",
        "http://localhost:5174",
        "http://127.0.0.1:5173",
        "http://127.0.0.1:5174"
})
@PreAuthorize("@authz.hasAnyRole(authentication,'HR','ADMIN')")
public class PayrollSyncController {

    @Autowired private PayrollAttendanceSyncService syncService;
    @Autowired private com.ofps.service.PayrollRunResetService resetService;
    @Autowired private PayrollAttendanceRecordRepository attendanceRecordRepository;
    @Autowired(required = false) private com.ofps.service.AttendanceEmploymentFit employmentFit;
    @Autowired private com.ofps.util.FileValidationUtil fileValidationUtil;

    @Value("${hrms.api.url:}")
    private String hrmsApiUrl;

    // ── POST /api/v1/payroll/runs/{runId}/sync/hrms ───────────────────────────
    @PostMapping("/api/v1/payroll/runs/{runId}/sync/hrms")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<AttendanceSyncResultDTO>> syncFromHrms(
            @PathVariable UUID runId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            AttendanceSyncResultDTO result = syncService.syncFromHrms(runId, actor);
            return ResponseEntity.ok(ApiResponse.ok("HRMS sync complete", result));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.error(e.getMessage()));
        } catch (ResourceNotFoundException e) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.error("Sync failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/sync/upload ─────────────────────────
    @PostMapping(value = "/api/v1/payroll/runs/{runId}/sync/upload",
                 consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<AttendanceSyncResultDTO>> syncFromUpload(
            @PathVariable UUID runId,
            @RequestParam("file") MultipartFile file,
            Authentication auth) {
        try {
            fileValidationUtil.validateExcel(file);
        } catch (IllegalArgumentException | java.io.IOException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
        try {
            String actor = auth != null ? auth.getName() : "system";
            AttendanceSyncResultDTO result = syncService.syncFromXlUpload(runId, file, actor);
            return ResponseEntity.ok(ApiResponse.ok("Upload sync complete", result));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.error(e.getMessage()));
        } catch (ResourceNotFoundException e) {
            // A stale runId (deleted run, or a client that never refreshed after
            // one was cleared elsewhere) must surface as 404, not 500 — the
            // frontend's stale-run recovery only fires on a real "not found".
            return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.error("Upload failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/revert ─────────────────────────────
    // TESTING: reset the run to DRAFT so the same payroll can be processed again.
    // Clears manager approvals, the computed register (bank file + reports source)
    // and generated payslips; attendance is preserved. ADMIN only.
    @PostMapping("/api/v1/payroll/runs/{runId}/revert")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<com.ofps.model.PayrollRun>> revertRun(
            @PathVariable UUID runId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            com.ofps.model.PayrollRun run = resetService.revertToDraft(runId, actor);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Run reverted to DRAFT — approvals, computed payroll, bank file and reports cleared", run));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.error("Revert failed: " + e.getMessage()));
        }
    }

    // ── DELETE /api/v1/payroll/runs/{runId} ──────────────────────────────────
    // ADMIN cleanup: permanently delete a run and every artifact scoped to it
    // (approvals, register, payslips, dispatch log, attendance snapshot). Lets
    // admins clear test/demo cycles through the app instead of raw SQL.
    @DeleteMapping("/api/v1/payroll/runs/{runId}")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, String>>> deleteRun(
            @PathVariable UUID runId,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            String label = resetService.deleteRunCompletely(runId, actor);
            // A run created via historical Excel import never gets a periodLabel
            // (PayrollImportController sets month/year only) — Map.of() throws NPE
            // on a null value, which made a fully-successful delete report back as
            // "Delete failed: null" while having already removed everything.
            String displayLabel = label != null ? label : "the run";
            Map<String, String> body = new HashMap<>();
            body.put("deleted", label);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Run " + displayLabel + " deleted with all its payroll artifacts", body));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.error("Delete failed: " + e.getMessage()));
        }
    }

    // ── DELETE /api/v1/payroll/runs/{runId}/paid-correction ──────────────────
    // ADMIN correction tool — 2026-09-03, extended 2026-09-04 (both by explicit product
    // request) into a standing capability reaching ANY PAID run, not just the latest: delete
    // it (and every artifact scoped to it) so it can be re-initiated and reprocessed when
    // attendance or a payroll calculation needs fixing or re-validating after the fact.
    // Endpoint renamed from /last-paid to /paid-correction to match — enforced in
    // PayrollRunResetService.deletePaidRunForCorrection, not just in the UI.
    @DeleteMapping("/api/v1/payroll/runs/{runId}/paid-correction")
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<Map<String, String>>> deletePaidRunForCorrection(
            @PathVariable UUID runId,
            @RequestBody(required = false) Map<String, String> request,
            Authentication auth) {
        try {
            String actor = auth != null ? auth.getName() : "system";
            String label = resetService.deletePaidRunForCorrection(runId, actor, request != null ? request.get("reason") : null);
            String displayLabel = label != null ? label : "the run";
            Map<String, String> body = new HashMap<>();
            body.put("deleted", label);
            return ResponseEntity.ok(ApiResponse.ok(
                    "Run " + displayLabel + " deleted with all its payroll artifacts "
                            + "— re-initiate it to reprocess.", body));
        } catch (ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(ApiResponse.error(e.getReason()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.error("Delete failed: " + e.getMessage()));
        }
    }

    // ── POST /api/v1/payroll/runs/{runId}/sync/excel ─────────────────────────
    // Header-based Excel attendance FALLBACK (requirement 3). Validates up front and
    // imports the SAME canonical records the HRMS path writes. Returns the per-row report;
    // 200 if accepted, 422 if REJECTED (nothing imported), 409 if the run is locked/finalized.
    // ADMIN-only, same as sync/hrms and sync/upload above — HR does not sync attendance by
    // any method (HRMS/stub, raw upload, or this Excel fallback), only reviews the result:
    // edit/remove rows, then approve or reject (with reason) via AttendanceReviewController.
    // Explicit product decision (2026-09-10) — was previously HR+ADMIN here, inconsistent
    // with the other two sync endpoints and with docs/REDESIGN.md's actual intent.
    @PostMapping(value = "/api/v1/payroll/runs/{runId}/sync/excel",
                 consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("@authz.hasAnyRole(authentication,'ADMIN')")
    public ResponseEntity<ApiResponse<com.ofps.dto.payroll.ExcelImportResultDTO>> importExcelFallback(
            @PathVariable UUID runId,
            @RequestParam("file") MultipartFile file,
            Authentication auth) {
        try {
            fileValidationUtil.validateExcel(file);
        } catch (IllegalArgumentException | java.io.IOException e) {
            return ResponseEntity.badRequest().body(ApiResponse.error(e.getMessage()));
        }
        try {
            String actor = auth != null ? auth.getName() : "system";
            com.ofps.dto.payroll.ExcelImportResultDTO result =
                    syncService.importAttendanceFromExcel(runId, file, actor);
            if (!result.isAccepted()) {
                return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                        .body(ApiResponse.ok("Upload rejected — fix the report and re-upload", result));
            }
            return ResponseEntity.ok(ApiResponse.ok(
                    "Imported " + result.getImported() + " attendance records", result));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(ApiResponse.error(e.getMessage()));
        } catch (Exception e) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(ApiResponse.error("Excel import failed: " + e.getMessage()));
        }
    }

    // ── GET /api/v1/payroll/runs/{runId}/attendance/template ──────────────────
    // The canonical header-based attendance template for the Excel fallback.
    @GetMapping("/api/v1/payroll/runs/{runId}/attendance/template")
    public ResponseEntity<byte[]> attendanceExcelTemplate(@PathVariable UUID runId) {
        byte[] xlsx = syncService.buildExcelTemplate();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"attendance_template.xlsx\"")
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(xlsx);
    }

    // ── GET /api/v1/payroll/runs/{runId}/sync/status ──────────────────────────
    @GetMapping("/api/v1/payroll/runs/{runId}/sync/status")
    public ResponseEntity<ApiResponse<List<PayrollAttendanceRecord>>> getSyncStatus(
            @PathVariable UUID runId) {
        return ResponseEntity.ok(ApiResponse.ok(attendanceRecordRepository.findByRunId(runId)));
    }

    // ── GET /api/v1/payroll/runs/{runId}/sync/hrms-status ────────────────────
    // Per-run HRMS connection check (spec requirement)
    @GetMapping("/api/v1/payroll/runs/{runId}/sync/hrms-status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> hrmsStatusForRun(
            @PathVariable UUID runId) {
        boolean configured = hrmsApiUrl != null && !hrmsApiUrl.isBlank();
        int syncedCount = attendanceRecordRepository.countByRunId(runId);
        return ResponseEntity.ok(ApiResponse.ok(Map.of(
                "runId",      runId.toString(),
                "configured", configured,
                "url",        configured ? hrmsApiUrl : "not configured",
                "status",     configured ? "READY" : "NOT_CONFIGURED",
                "syncedCount", syncedCount
        )));
    }

    // ── GET /api/v1/payroll/runs/{runId}/attendance ───────────────────────────
    // Returns all PayrollAttendanceRecord rows for a run
    @GetMapping("/api/v1/payroll/runs/{runId}/attendance")
    public ResponseEntity<ApiResponse<List<PayrollAttendanceRecord>>> getAttendance(
            @PathVariable UUID runId) {
        // a joining date entered after the attendance was taken: count that row from the date before showing it
        if (employmentFit != null) employmentFit.fit(runId);
        return ResponseEntity.ok(ApiResponse.ok(attendanceRecordRepository.findByRunId(runId)));
    }

    // ── GET /api/v1/templates/payroll-import ─────────────────────────────────
    // Serves the existing xlsx template (spec requirement for 2E)
    @GetMapping("/api/v1/templates/payroll-import")
    public ResponseEntity<?> downloadPayrollImportTemplate() {
        try {
            ClassPathResource resource = new ClassPathResource(
                    "static/templates/payroll_import_template.xlsx");
            if (resource.exists()) {
                byte[] bytes = resource.getInputStream().readAllBytes();
                return ResponseEntity.ok()
                        .header(HttpHeaders.CONTENT_DISPOSITION,
                                "attachment; filename=\"attendance_import_template.xlsx\"")
                        .contentType(MediaType.parseMediaType(
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                        .body(bytes);
            }
        } catch (Exception e) {
            // Fall through to generated template
        }
        return generateAttendanceTemplate();
    }

    // ── GET /api/v1/templates/attendance-sync ─────────────────────────────────
    // Kept for backward compatibility
    @GetMapping("/api/v1/templates/attendance-sync")
    public ResponseEntity<?> downloadAttendanceSyncTemplate() {
        return generateAttendanceTemplate();
    }

    // ── GET /api/v1/payroll/hrms/status ──────────────────────────────────────
    // Global HRMS status (kept for backward compatibility)
    @GetMapping("/api/v1/payroll/hrms/status")
    public ResponseEntity<ApiResponse<Map<String, Object>>> hrmsStatus() {
        boolean configured = hrmsApiUrl != null && !hrmsApiUrl.isBlank();
        return ResponseEntity.ok(ApiResponse.ok(Map.of(
                "configured", configured,
                "url",        configured ? hrmsApiUrl : "not configured",
                "status",     configured ? "READY" : "NOT_CONFIGURED"
        )));
    }

    // ── Template generator ────────────────────────────────────────────────────
    private ResponseEntity<?> generateAttendanceTemplate() {
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            Sheet sheet = wb.createSheet("Attendance Sync");

            CellStyle headerStyle = wb.createCellStyle();
            Font font = wb.createFont();
            font.setBold(true);
            headerStyle.setFont(font);
            headerStyle.setFillForegroundColor(IndexedColors.LIGHT_BLUE.getIndex());
            headerStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);

            String[] cols = {
                "emp_id", "employee_name", "present_days",
                "absent_days", "lop_days", "cycle_start", "cycle_end"
            };
            Row header = sheet.createRow(0);
            for (int i = 0; i < cols.length; i++) {
                Cell cell = header.createCell(i);
                cell.setCellValue(cols[i]);
                cell.setCellStyle(headerStyle);
                sheet.setColumnWidth(i, 5000);
            }

            Object[][] samples = {
                {"EMP001", "Sample Employee", 24, 1, 1, "2024-12-26", "2025-01-25"},
                {"EMP002", "Another Employee", 26, 0, 0, "2024-12-26", "2025-01-25"},
            };
            for (int r = 0; r < samples.length; r++) {
                Row row = sheet.createRow(r + 1);
                for (int c = 0; c < samples[r].length; c++) {
                    Cell cell = row.createCell(c);
                    Object v = samples[r][c];
                    if (v instanceof Integer n) cell.setCellValue(n);
                    else cell.setCellValue(v.toString());
                }
            }

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            wb.write(baos);
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            "attachment; filename=\"attendance_import_template.xlsx\"")
                    .contentType(MediaType.parseMediaType(
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                    .body(baos.toByteArray());
        } catch (Exception e) {
            return ResponseEntity.internalServerError()
                    .body(Map.of("error", "Template generation failed: " + e.getMessage()));
        }
    }
}
