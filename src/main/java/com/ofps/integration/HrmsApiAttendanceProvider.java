package com.ofps.integration;

import com.ofps.model.HrmsConfig;
import com.ofps.repository.HrmsConfigRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Real HRMS REST API {@link AttendanceProvider} (REDESIGN.md §4).
 *
 * <p>WebClient + {@code X-API-Key}; base URL and key come from the
 * {@code hrms_config} table (singleton row, managed on Run Payroll, stage 1, tab HRMS Sync).
 *
 * <p>Active when {@code hrms.provider=api}. HRMS being down must never block a
 * payroll run — failures are reported in the result so the orchestrator can
 * surface "HRMS unreachable — use Excel fallback".
 */
@Component
@ConditionalOnProperty(name = "hrms.provider", havingValue = "api")
public class HrmsApiAttendanceProvider implements AttendanceProvider {

    public static final String NAME = "HRMS_API";

    private final HrmsConfigRepository hrmsConfigRepository;
    private final WebClient.Builder webClientBuilder;

    public HrmsApiAttendanceProvider(HrmsConfigRepository hrmsConfigRepository,
                                     WebClient.Builder webClientBuilder) {
        this.hrmsConfigRepository = hrmsConfigRepository;
        this.webClientBuilder = webClientBuilder;
    }

    @Override
    public AttendanceFetchResult fetchAttendance(LocalDate from, LocalDate to, List<String> employeeIds) {
        HrmsConfig config = hrmsConfigRepository.findById(1L).orElse(null);
        if (config == null
                || config.getApiBaseUrl() == null || config.getApiBaseUrl().isBlank()
                || config.getApiKey() == null || config.getApiKey().isBlank()) {
            return AttendanceFetchResult.failure(NAME,
                    "HRMS API is not configured. Set the API key and URL on Run Payroll, stage 1, tab HRMS Sync, "
                            + "or use the Excel import fallback.");
        }

        WebClient client = webClientBuilder
                .baseUrl(config.getApiBaseUrl())
                .defaultHeader("X-API-Key", config.getApiKey())
                .build();

        List<AttendanceDayRecord> records = new ArrayList<>();
        List<String> errors = new ArrayList<>();

        LocalDate current = from;
        while (!current.isAfter(to)) {
            String dateStr = current.toString();
            boolean success = false;
            int retryCount = 0;

            while (!success && retryCount <= 1) {
                try {
                    List<Map> rows = client.get()
                            .uri("/api/attendance?date=" + dateStr)
                            .retrieve()
                            .bodyToFlux(Map.class)
                            .collectList()
                            .block(Duration.ofSeconds(15));

                    if (rows != null) {
                        for (Map row : rows) {
                            Object empId = row.get("employeeId");
                            if (empId == null) {
                                errors.add("Date " + dateStr + ": record with null employeeId skipped");
                                continue;
                            }
                            if (employeeIds != null && !employeeIds.isEmpty()
                                    && !employeeIds.contains(String.valueOf(empId))) {
                                continue; // not in requested scope
                            }
                            records.add(new AttendanceDayRecord(
                                    String.valueOf(empId),
                                    str(row.getOrDefault("employeeName", row.get("name"))),
                                    current,
                                    str(row.getOrDefault("status", "A")),
                                    str(row.get("checkIn")),
                                    str(row.get("checkOut")),
                                    str(row.get("hoursWorked")),
                                    str(row.getOrDefault("department", row.get("dept")))));
                        }
                    }
                    success = true;
                } catch (WebClientResponseException e) {
                    if (e.getStatusCode().value() == 429 && retryCount == 0) {
                        retryCount++;
                        try {
                            Thread.sleep(5000); // back off once on rate limit
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    } else {
                        errors.add("Date " + dateStr + " failed: " + e.getMessage());
                        break;
                    }
                } catch (Exception dayEx) {
                    errors.add("Date " + dateStr + " failed: " + dayEx.getMessage());
                    break;
                }
            }
            current = current.plusDays(1);
        }

        if (records.isEmpty() && !errors.isEmpty()) {
            return new AttendanceFetchResult(false, NAME, records, errors,
                    "HRMS unreachable or returned no data — use Excel fallback. First error: "
                            + errors.get(0));
        }
        return AttendanceFetchResult.ok(NAME, records, errors,
                "Fetched " + records.size() + " records from HRMS ("
                        + errors.size() + " day-level error(s))");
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
        try {
            WebClient client = webClientBuilder.baseUrl(config.getApiBaseUrl()).build();
            client.get()
                    .uri("/api/attendance?date=" + LocalDate.now())
                    .header("X-API-Key", config.getApiKey())
                    .retrieve()
                    .bodyToMono(String.class)
                    .block(Duration.ofSeconds(10));
            return ProviderHealth.up("ACTIVE", "Connection successful! HRMS API is reachable.");
        } catch (WebClientResponseException e) {
            if (e.getStatusCode().value() == 401 || e.getStatusCode().value() == 403) {
                return ProviderHealth.down("UNAUTHORIZED",
                        "Invalid API Key. Please check your HRMS API key.");
            }
            return ProviderHealth.down("ERROR", "HRMS API returned error: " + e.getStatusCode());
        } catch (Exception e) {
            return ProviderHealth.down("UNREACHABLE",
                    "Cannot reach HRMS API: " + e.getMessage() + ". Please use Excel Import as fallback.");
        }
    }

    private String str(Object o) {
        return o != null ? String.valueOf(o) : null;
    }
}
