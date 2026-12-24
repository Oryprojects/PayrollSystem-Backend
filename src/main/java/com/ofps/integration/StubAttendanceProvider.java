package com.ofps.integration;

import com.ofps.model.Employee;
import com.ofps.model.HrmsConfig;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.HrmsConfigRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic mock {@link AttendanceProvider} used while the real HRMS API is
 * in development (REDESIGN.md §4).
 *
 * <p>Behaviour: every employee is Present (status {@code P}) on all Mon–Fri days
 * in the requested range, and Week-Off ({@code WO}) on Saturdays/Sundays.
 *
 * <p>Active when {@code hrms.provider=stub} (the default). Swapping to the real
 * API is config-only: set {@code hrms.provider=api}.
 */
@Component
@ConditionalOnProperty(name = "hrms.provider", havingValue = "stub", matchIfMissing = true)
public class StubAttendanceProvider implements AttendanceProvider {

    public static final String NAME = "STUB";

    private final EmployeeRepository employeeRepository;
    private final HrmsConfigRepository hrmsConfigRepository;

    public StubAttendanceProvider(EmployeeRepository employeeRepository,
                                  HrmsConfigRepository hrmsConfigRepository) {
        this.employeeRepository = employeeRepository;
        this.hrmsConfigRepository = hrmsConfigRepository;
    }

    @Override
    public AttendanceFetchResult fetchAttendance(LocalDate from, LocalDate to, List<String> employeeIds) {
        if (from == null || to == null || from.isAfter(to)) {
            return AttendanceFetchResult.failure(NAME, "Invalid date range: " + from + " → " + to);
        }
 
        HrmsConfig config = hrmsConfigRepository.findById(1L).orElse(null);
        if (config == null
                || config.getApiBaseUrl() == null || config.getApiBaseUrl().isBlank()
                || config.getApiKey() == null || config.getApiKey().isBlank()) {
            return AttendanceFetchResult.failure(NAME,
                    "HRMS API is not configured. Set the API key and URL on Run Payroll, stage 1, tab HRMS Sync, "
                            + "or use the Excel import fallback.");
        }

        List<Employee> employees = resolveEmployees(employeeIds);
        List<AttendanceDayRecord> records = new ArrayList<>();

        for (Employee emp : employees) {
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                boolean weekend = d.getDayOfWeek() == DayOfWeek.SATURDAY
                        || d.getDayOfWeek() == DayOfWeek.SUNDAY;
                records.add(new AttendanceDayRecord(
                        emp.getEmployeeId(),
                        emp.getName(),
                        d,
                        weekend ? "WO" : "P",
                        weekend ? null : "09:00 AM",
                        weekend ? null : "06:00 PM",
                        weekend ? null : "9h 0m",
                        emp.getDepartment()));
            }
        }

        return AttendanceFetchResult.ok(NAME, records, List.of(),
                "Stub attendance generated for " + employees.size()
                        + " employee(s), " + from + " → " + to);
    }

    @Override
    public ProviderHealth testConnection() {
        HrmsConfig config = hrmsConfigRepository.findById(1L).orElse(null);
        if (config == null
                || config.getApiBaseUrl() == null || config.getApiBaseUrl().isBlank()
                || config.getApiKey() == null || config.getApiKey().isBlank()) {
            return ProviderHealth.down("UNCONFIGURED",
                    "HRMS API is not configured. Set the API key and URL on Run Payroll, stage 1, tab HRMS Sync.");
        }
        return ProviderHealth.up("STUB",
                "Stub attendance provider active (hrms.provider=stub) — deterministic mock data.");
    }

    private List<Employee> resolveEmployees(List<String> employeeIds) {
        // Same "currently employed" definition as every sync path — see
        // com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED — plus not soft-deleted.
        // The old filter (anything != "Inactive") kept feeding soft-DELETED employees
        // (status "Deleted") into the stub — a removed employee kept getting attendance
        // rows on every sync (QA bug RUN-005). A later filter narrowed this to the
        // literal "Active" status only, which silently dropped Probation/Notice-Period/
        // On-Leave employees from the stub feed (QA bug RUN-009).
        if (employeeIds == null || employeeIds.isEmpty()) {
            return employeeRepository.findByStatusIn(com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED)
                    .stream()
                    .filter(this::notDeleted)
                    .toList();
        }
        List<Employee> out = new ArrayList<>();
        for (String id : employeeIds) {
            employeeRepository.findByEmployeeId(id)
                    .filter(e -> com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED
                            .contains(e.getStatus()))
                    .filter(this::notDeleted)
                    .ifPresent(out::add);
        }
        return out;
    }

    private boolean notDeleted(Employee e) {
        return e.getIsDeleted() == null || !e.getIsDeleted();
    }
}
