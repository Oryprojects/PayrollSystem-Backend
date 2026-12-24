package com.ofps.service;

import com.ofps.integration.AttendanceDayRecord;
import com.ofps.integration.AttendanceFetchResult;
import com.ofps.integration.AttendanceProvider;
import com.ofps.integration.ProviderHealth;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.HrmsConfig;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.HrmsConfigRepository;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Attendance sync ORCHESTRATOR. Fetching is delegated to the configured
 * {@link AttendanceProvider} (stub or real HRMS API, selected by the
 * {@code hrms.provider} property — REDESIGN.md §4). This service keeps
 * persistence of records, sync status bookkeeping and the Excel import fallback.
 */
@Service
public class AttendanceSyncService {

    @Autowired
    private AttendanceRecordRepository attendanceRepo;

    @Autowired
    private EmployeeRepository employeeRepo;

    @Autowired
    private HrmsConfigRepository hrmsConfigRepo;

    @Autowired
    private PayPeriodCalculator payPeriodCalculator;

    private final WebClient.Builder webClientBuilder;
    private final AttendanceProvider attendanceProvider;

    public AttendanceSyncService(WebClient.Builder webClientBuilder,
                                 AttendanceProvider attendanceProvider) {
        this.webClientBuilder = webClientBuilder;
        this.attendanceProvider = attendanceProvider;
    }

    // ─── Get or create default config ───────────────────────────────────────────

    public HrmsConfig getConfig() {
        return hrmsConfigRepo.findById(1L).orElseGet(() -> {
            HrmsConfig config = new HrmsConfig();
            config.setId(1L);
            config.setConnectionStatus("UNCONFIGURED");
            return hrmsConfigRepo.save(config);
        });
    }

    public HrmsConfig saveConfig(String apiBaseUrl, String apiKey) {
        HrmsConfig config = getConfig();
        config.setApiBaseUrl(apiBaseUrl);
        config.setApiKey(apiKey);
        config.setConnectionStatus("CONFIGURED");
        config.setLastErrorMessage(null);
        return hrmsConfigRepo.save(config);
    }

    // ─── Test HRMS Connection ────────────────────────────────────────────────────

    public Map<String, Object> testConnection(String apiBaseUrl, String apiKey) {
        Map<String, Object> result = new HashMap<>();
        try {
            WebClient client = webClientBuilder.baseUrl(apiBaseUrl).build();
            // Test with today's date
            String today = LocalDate.now().toString();
            client.get()
                    .uri("/api/attendance?date=" + today)
                    .header("X-API-Key", apiKey)
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(java.time.Duration.ofSeconds(10));

            result.put("success", true);
            result.put("message", "Connection successful! HRMS API is reachable.");
            result.put("status", "ACTIVE");
        } catch (WebClientResponseException e) {
            // 401/403 = API key issue
            if (e.getStatusCode().value() == 401 || e.getStatusCode().value() == 403) {
                result.put("success", false);
                result.put("message", "Invalid API Key. Please check your HRMS API key.");
                result.put("status", "UNAUTHORIZED");
            } else {
                result.put("success", false);
                result.put("message", "HRMS API returned error: " + e.getStatusCode());
                result.put("status", "ERROR");
            }
        } catch (Exception e) {
            result.put("success", false);
            result.put("message",
                    "Cannot reach HRMS API: " + e.getMessage() + ". Please use Excel Import as fallback.");
            result.put("status", "UNREACHABLE");
        }
        return result;
    }

    // ─── Sync via the configured AttendanceProvider (stub | api) ────────────────

    /**
     * Fetches attendance for a date range via the configured {@link AttendanceProvider}
     * and persists the records. Returns a result map with synced count, failed count
     * and status. HRMS being down never throws — the result suggests the Excel fallback.
     */
    public Map<String, Object> syncFromHrms(LocalDate fromDate, LocalDate toDate) {
        Map<String, Object> result = new HashMap<>();
        HrmsConfig config = getConfig();

        AttendanceFetchResult fetch;
        try {
            fetch = attendanceProvider.fetchAttendance(fromDate, toDate, null);
        } catch (Exception e) {
            String errorMsg = "Cannot reach HRMS: " + e.getMessage();
            updateConfigStatus(config, "DEGRADED", errorMsg);
            result.put("success", false);
            result.put("status", "DEGRADED");
            result.put("message", errorMsg + ". Please use Excel Import as fallback.");
            result.put("fallbackSuggested", true);
            return result;
        }

        if (!fetch.success()) {
            updateConfigStatus(config, "DEGRADED", fetch.message());
            result.put("success", false);
            result.put("status", "DEGRADED");
            result.put("message", fetch.message() + " Please use Excel Import as fallback.");
            result.put("fallbackSuggested", true);
            result.put("errors", fetch.errors());
            return result;
        }

        int synced = 0;
        int failed = 0;
        List<String> errors = new ArrayList<>(fetch.errors());

        for (AttendanceDayRecord rec : fetch.records()) {
            try {
                persistProviderRecord(rec, fetch.provider());
                synced++;
            } catch (Exception e) {
                failed++;
                errors.add("Row failed for " + rec.employeeId() + ": " + e.getMessage());
            }
        }

        // Update config status bookkeeping
        config.setLastSyncAt(LocalDateTime.now());
        config.setLastSyncedCount(synced);
        config.setConnectionStatus("ACTIVE");
        config.setLastErrorMessage(
                errors.isEmpty() ? null : String.join("; ", errors.subList(0, Math.min(3, errors.size()))));
        hrmsConfigRepo.save(config);

        result.put("success", true);
        result.put("status", "ACTIVE");
        result.put("provider", fetch.provider());
        result.put("synced", synced);
        result.put("failed", failed);
        result.put("errors", errors);
        result.put("message", "Sync complete (" + fetch.provider() + "): "
                + synced + " records synced, " + failed + " failed.");
        return result;
    }

    /** Provider health probe (stub always healthy; API checks reachability). */
    public ProviderHealth providerHealth() {
        return attendanceProvider.testConnection();
    }

    // The legacy Excel import/template that lived here treated 'A' as loss of pay. It was removed (BUG-008
    // follow-up): day-wise attendance upload is PayrollAttendanceSyncService.syncFromXlUpload, where 'A' is
    // paid leave and half-days are HL (other half LOP) or HP (other half paid).

    // ─── Get Attendance Sheet ────────────────────────────────────────────────────

    public List<Map<String, Object>> getAttendanceSheet(LocalDate date) {
        List<AttendanceRecord> records = attendanceRepo.findByAttendanceDateOrderByEmployeeId(date);

        // If no records from API/Excel, fall back to employee list with derived status
        if (records.isEmpty()) {
            return buildFallbackAttendanceForDate(date);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        for (AttendanceRecord r : records) {
            Map<String, Object> map = new HashMap<>();
            map.put("id", r.getId());
            map.put("employeeId", r.getEmployeeId());
            map.put("name", r.getEmployeeName());
            map.put("status", r.getStatus());
            map.put("checkIn", r.getCheckIn());
            map.put("checkOut", r.getCheckOut());
            map.put("hoursWorked", r.getHoursWorked());
            map.put("source", r.getSource());
            map.put("syncedAt", r.getSyncedAt());
            // Get email from employee table if exists
            employeeRepo.findByEmployeeId(r.getEmployeeId())
                    .ifPresent(e -> map.put("email", e.getEmail()));
            result.add(map);
        }
        return result;
    }

    // ─── Sync Status ─────────────────────────────────────────────────────────────

    public Map<String, Object> getSyncStatus() {
        HrmsConfig config = getConfig();
        Map<String, Object> status = new HashMap<>();
        status.put("connectionStatus", config.getConnectionStatus());
        status.put("lastSyncAt", config.getLastSyncAt());
        status.put("lastSyncedCount", config.getLastSyncedCount());
        status.put("apiConfigured", config.getApiKey() != null && !config.getApiKey().isBlank());
        status.put("lastErrorMessage", config.getLastErrorMessage());
        status.put("apiBaseUrl", config.getApiBaseUrl());
        return status;
    }

    // ─── Monthly Summary for Payroll ─────────────────────────────────────────────

    /**
     * Aggregates attendance data for all employees for a specific month.
     * Used by the Pay Run process to calculate LOP and Net Salary.
     */
    public Map<String, Map<String, Object>> getMonthlySummary(int year, int month) {
        LocalDate start = LocalDate.of(year, month, 1);
        LocalDate end = start.withDayOfMonth(start.lengthOfMonth());

        List<AttendanceRecord> records = attendanceRepo.findByDateRange(start, end);
        Map<String, Map<String, Object>> summary = new HashMap<>();

        // Group by employee
        for (AttendanceRecord r : records) {
            String empId = r.getEmployeeId();
            summary.putIfAbsent(empId, new HashMap<>());
            Map<String, Object> empData = summary.get(empId);

            // Initialize counts if new
            empData.putIfAbsent("workedDays", 0);
            empData.putIfAbsent("absentDays", 0);
            empData.putIfAbsent("totalDays", start.lengthOfMonth());

            if ("Present".equalsIgnoreCase(r.getStatus()) || "Late".equalsIgnoreCase(r.getStatus())) {
                empData.put("workedDays", (int) empData.get("workedDays") + 1);
            } else if ("Absent".equalsIgnoreCase(r.getStatus()) || "LOP".equalsIgnoreCase(r.getStatus())) {
                empData.put("absentDays", (int) empData.get("absentDays") + 1);
            }
            // Half-Day could count as 0.5, but keeping it simple for now
            else if ("Half-Day".equalsIgnoreCase(r.getStatus())) {
                empData.put("workedDays", (int) empData.get("workedDays") + 1); // Simple version
            }
        }

        return summary;
    }

    // ─── Helpers ─────────────────────────────────────────────────────────────────

    /** Persist one provider record, mapping HRMS status codes (P/A/HD/WO/H/LWP) to DB statuses. */
    private void persistProviderRecord(AttendanceDayRecord rec, String provider) {
        if (rec.employeeId() == null || rec.date() == null) {
            throw new IllegalArgumentException("Record missing employeeId or date");
        }
        String dbStatus = mapProviderStatus(rec.status());

        Optional<AttendanceRecord> existing =
                attendanceRepo.findByEmployeeIdAndAttendanceDate(rec.employeeId(), rec.date());
        AttendanceRecord row = existing.orElse(AttendanceRecord.builder()
                .employeeId(rec.employeeId())
                .attendanceDate(rec.date())
                .build());

        row.setEmployeeName(rec.employeeName() != null ? rec.employeeName() : rec.employeeId());
        row.setStatus(dbStatus);
        row.setCheckIn(rec.checkIn() != null ? rec.checkIn() : "-");
        row.setCheckOut(rec.checkOut() != null ? rec.checkOut() : "-");
        row.setHoursWorked(rec.hoursWorked() != null ? rec.hoursWorked() : "-");
        row.setSource("STUB".equals(provider) ? "STUB" : "API");
        attendanceRepo.save(row);
    }

    /**
     * HRMS contract codes (CLAUDE.md §8): P, A, HD, LA, WO, H, LWP. Full words pass through.
     *
     * <p>The word stored here is what payroll later reads ({@code HrmsDayStatus.classify}): "Absent" is an approved
     * paid leave and is never deducted, "LOP" is a day of loss of pay. LWP (leave without pay) used to be stored as
     * "Absent", so a leave-without-pay day was paid in full - the comment said "counts as LOP" and the code did the opposite.
     */
    static String mapProviderStatus(String code) {
        if (code == null) return "Absent";
        return switch (code.trim().toUpperCase()) {
            case "P"   -> "Present";
            case "A"   -> "Absent";
            case "HD"  -> "Half-Day";
            case "LA"  -> "Late";   // late arrival: a worked day
            case "WO"  -> "Week Off";
            case "H"   -> "Public Holiday";
            case "LWP" -> "LOP";    // leave without pay: a full day of loss of pay
            default    -> code;     // already a full-word status from the API
        };
    }

    private List<Map<String, Object>> buildFallbackAttendanceForDate(LocalDate date) {
        List<Employee> employees = employeeRepo.findAll();
        List<Map<String, Object>> result = new ArrayList<>();

        for (Employee emp : employees) {
            // "Inactive" is never a real Employee.status value (7 real values exist —
            // see com.ofps.common.EmployeeStatuses), so this previously excluded no one
            // and never checked isDeleted — a soft-deleted or Terminated employee still
            // showed up on the attendance sheet's fallback view.
            if (!com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED.contains(emp.getStatus())
                    || Boolean.TRUE.equals(emp.getIsDeleted()))
                continue;
            Map<String, Object> map = new HashMap<>();
            map.put("id", emp.getId());
            map.put("employeeId", emp.getEmployeeId());
            map.put("name", emp.getName());
            map.put("email", emp.getEmail());
            map.put("source", "FALLBACK");

            // Weekend detection
            if (date.getDayOfWeek().getValue() >= 6) {
                map.put("status", "Weekend");
                map.put("checkIn", "-");
                map.put("checkOut", "-");
            } else {
                map.put("status", "Present");
                map.put("checkIn", "09:00 AM");
                map.put("checkOut", "06:00 PM");
            }
            result.add(map);
        }
        return result;
    }

    private boolean isValidStatus(String status) {
        return List.of("Present", "Absent", "Late", "Half-Day", "Weekend", "Holiday").contains(status);
    }

    private LocalDate parseDate(String dateStr) {
        List<DateTimeFormatter> formats = List.of(
                DateTimeFormatter.ofPattern("yyyy-MM-dd"),
                DateTimeFormatter.ofPattern("dd/MM/yyyy"),
                DateTimeFormatter.ofPattern("dd-MM-yyyy"),
                DateTimeFormatter.ofPattern("MM/dd/yyyy"));
        for (DateTimeFormatter fmt : formats) {
            try {
                return LocalDate.parse(dateStr, fmt);
            } catch (DateTimeParseException ignored) {
            }
        }
        return null;
    }

    private void updateConfigStatus(HrmsConfig config, String status, String errorMsg) {
        config.setConnectionStatus(status);
        config.setLastErrorMessage(errorMsg);
        hrmsConfigRepo.save(config);
    }
}
