package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.*;
import com.ofps.repository.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.YearMonth;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AIChatService {

    @Value("${gemini.api.key:}")
    private String geminiApiKey;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private PayslipRepository payslipRepository;

    @Autowired
    private AttendanceRecordRepository attendanceRecordRepository;

    @Autowired
    private CompanySettingsRepository companySettingsRepository;

    @Autowired
    private TaxDeclarationRepository taxDeclarationRepository;

    private final RestTemplate restTemplate = new RestTemplate();

    // Key: Employee Email/Username, Value: Queue of timestamp
    private final Map<String, Queue<LocalDateTime>> rateLimitMap = new ConcurrentHashMap<>();

    private boolean isRateLimited(String username) {
        rateLimitMap.putIfAbsent(username, new LinkedList<>());
        Queue<LocalDateTime> queue = rateLimitMap.get(username);
        
        synchronized (queue) {
            LocalDateTime oneHourAgo = LocalDateTime.now().minusHours(1);
            while (!queue.isEmpty() && queue.peek().isBefore(oneHourAgo)) {
                queue.poll();
            }
            if (queue.size() >= 20) {
                return true;
            }
            queue.add(LocalDateTime.now());
            return false;
        }
    }

    public String processChat(String username, String message) {
        if (isRateLimited(username)) {
            return "You have reached the maximum limit of 20 messages per hour. Please try again later.";
        }

        User user = userRepository.findByUsernameIgnoreCase(username)
                .or(() -> userRepository.findByEmailIgnoreCase(username))
                .orElse(null);
        if (user == null) return "User profile not found.";

        Employee employee = employeeRepository.findByEmail(user.getEmail()).orElse(null);
        if (employee == null) return "Employee details not found.";

        CompanySettings company = companySettingsRepository.findFirstByOrderByIdDesc().orElse(new CompanySettings());
        String companyName = company.getCompanyName() != null ? company.getCompanyName() : "OryFolks";
        String payDay = company.getPayDay() != null ? company.getPayDay() : "last day";

        // Payslips
        List<Payslip> payslips = payslipRepository.findByEmployeeId(employee.getEmployeeId());
        // Same fix as EmployeePanelController/PayslipController: sort by real calendar
        // month within a year, not DB insertion id, so "latest" here actually means latest.
        payslips.sort((p1, p2) -> {
            int cmp = Integer.compare(p2.getYear(), p1.getYear());
            if (cmp != 0) return cmp;
            int m1 = monthValue(p1.getMonth());
            int m2 = monthValue(p2.getMonth());
            cmp = Integer.compare(m2, m1);
            return cmp != 0 ? cmp : Long.compare(p2.getId(), p1.getId());
        });
        
        StringBuilder payslipInfo = new StringBuilder();
        double basic = 0.0, hra = 0.0, med = 0.0, conv = 0.0, spec = 0.0, gross = Money.dbl(employee.getSalary());
        double pf = 0.0, pt = 0.0, tds = 0.0, lop = 0.0, net = 0.0;
        
        if (!payslips.isEmpty()) {
            Payslip latest = payslips.get(0);
            basic = Money.dbl(latest.getBasicSalary());
            hra = Money.dbl(latest.getHra());
            med = Money.dbl(latest.getMedicalAllowance());
            conv = Money.dbl(latest.getConvenienceAllowance());
            spec = Money.dbl(latest.getSpecialAllowance());
            gross = Money.dbl(latest.getGrossSalary());
            pf = Money.dbl(latest.getPf());
            pt = Money.dbl(latest.getProfessionalTax());
            tds = Money.dbl(latest.getTds());
            lop = Money.dbl(latest.getLop());
            net = Money.dbl(latest.getNetSalary());
            
            for (int i = 0; i < Math.min(3, payslips.size()); i++) {
                Payslip p = payslips.get(i);
                payslipInfo.append(String.format("- %s %d: Gross: ₹%.2f, Deductions: ₹%.2f, Net: ₹%.2f, Status: %s\n",
                        p.getMonth(), p.getYear(), Money.dbl(p.getGrossSalary()), Money.dbl(p.getTotalDeductions()), Money.dbl(p.getNetSalary()), p.getStatus()));
            }
        } else {
            payslipInfo.append("- No payslips generated yet.\n");
        }

        // Attendance this month
        LocalDate now = LocalDate.now();
        LocalDate startOfMonth = now.withDayOfMonth(1);
        LocalDate endOfMonth = YearMonth.from(now).atEndOfMonth();
        List<AttendanceRecord> monthRecords = attendanceRecordRepository.findByEmployeeIdAndAttendanceDateBetween(
                employee.getEmployeeId(), startOfMonth, endOfMonth);
        
        int present = 0, absent = 0, late = 0, half = 0;
        for (AttendanceRecord r : monthRecords) {
            String s = r.getStatus() != null ? r.getStatus() : "";
            if (s.equalsIgnoreCase("Present")) present++;
            else if (s.equalsIgnoreCase("Absent")) absent++;
            else if (s.equalsIgnoreCase("Late")) late++;
            else if (s.equalsIgnoreCase("Half-Day") || s.equalsIgnoreCase("Half Day")) half++;
        }
        int totalDays = present + late + half + absent;
        double attRate = totalDays > 0 ? ((double)(present + late) / totalDays) * 100 : 100.0;
        
        monthRecords.sort(Comparator.comparing(AttendanceRecord::getAttendanceDate).reversed());
        StringBuilder recentAtt = new StringBuilder();
        for (int i = 0; i < Math.min(5, monthRecords.size()); i++) {
            AttendanceRecord r = monthRecords.get(i);
            recentAtt.append(String.format("- %s: %s (In: %s, Out: %s, Hrs: %s)\n",
                    r.getAttendanceDate(), r.getStatus(), r.getCheckIn(), r.getCheckOut(), r.getHoursWorked()));
        }
        if (recentAtt.length() == 0) recentAtt.append("- No attendance records this month.\n");

        // Tax regime + current-FY declaration (employee's own data only)
        String taxRegime = employee.getTaxRegime() != null ? employee.getTaxRegime() : "NEW_REGIME";
        int fyStartYear = now.getMonthValue() >= 4 ? now.getYear() : now.getYear() - 1;
        String fyLabel = fyStartYear + "-" + String.valueOf(fyStartYear + 1).substring(2);
        String taxDeclInfo = taxDeclarationRepository
                .findByEmployeeIdAndFinancialYear(employee.getEmployeeId(), fyLabel)
                .map(td -> String.format(
                        "Declared for FY %s (regime %s) — 80C: ₹%.2f, 80D: ₹%.2f, HRA rent paid/month: ₹%.2f, NPS 80CCD(1B): ₹%.2f, Home-loan interest 24(b): ₹%.2f, 80E: ₹%.2f",
                        fyLabel, TaxRegimeService.effectiveRegime(taxRegime),
                        Money.dbl(td.getSection80c()), Money.dbl(td.getSection80d()),
                        Money.dbl(td.getHraRentPaid()), Money.dbl(td.getNps80ccd()),
                        Money.dbl(td.getHomeLoanInterest24b()), Money.dbl(td.getSection80e())))
                .orElse("No tax declaration submitted for FY " + fyLabel + ".");

        // FY-to-date totals from the employee's own payslips
        double ytdGross = 0, ytdNet = 0, ytdTds = 0;
        for (Payslip p : payslips) {
            if (p.getYear() == null || p.getMonth() == null) continue;
            int m;
            try { m = java.time.Month.valueOf(p.getMonth().toUpperCase()).getValue(); }
            catch (Exception e) { continue; }
            int slipFyStart = m >= 4 ? p.getYear() : p.getYear() - 1;
            if (slipFyStart != fyStartYear) continue;
            ytdGross += Money.dbl(p.getGrossSalary());
            ytdNet   += Money.dbl(p.getNetSalary());
            ytdTds   += Money.dbl(p.getTds());
        }

        String systemPrompt = String.format("""
You are a friendly and helpful Payroll Assistant for %s. Your name is "OFPS Assistant".

You have access to the following real employee data.
Answer questions accurately based on this data only.
Be conversational, clear, and helpful.
Use ₹ symbol for Indian Rupees.
Format numbers in Indian system (e.g., ₹18,890).
Keep answers concise but complete.
If asked something outside payroll scope, politely redirect to payroll topics.

EMPLOYEE PROFILE:
Name: %s
Employee ID: %s
Designation: %s
Department: %s
Date of Joining: %s
Gross Salary: ₹%.2f/month
PF Number: %s
PAN Number: %s

SALARY STRUCTURE (Monthly):
Basic Salary: ₹%.2f (40%% of gross)
HRA: ₹%.2f (20%% of gross)
Medical Allowance: ₹%.2f
Conveyance Allowance: ₹%.2f
Special Allowance: ₹%.2f
Gross Total: ₹%.2f

DEDUCTIONS:
PF: ₹%.2f (12%% of basic, after 6 months probation)
Professional Tax: ₹%.2f
TDS: ₹%.2f
LOP this month: ₹%.2f
Net Salary: ₹%.2f

ATTENDANCE THIS MONTH:
Present: %d days
Absent: %d days  
Late: %d days
Half Day: %d days
Attendance Rate: %.1f%%

RECENT PAYSLIPS:
%s

TAX (this financial year):
Tax Regime: %s
%s
FY-to-date — Gross earned: ₹%.2f, Net received: ₹%.2f, TDS deducted: ₹%.2f

Company pays salary on: %s of every month
""",
        companyName, employee.getName(), employee.getEmployeeId(), employee.getRole(), employee.getDepartment(),
        employee.getJoinDate() != null ? employee.getJoinDate().toString() : "N/A", gross, s(employee.getPfNumber()), s(employee.getPanNumber()),
        basic, hra, med, conv, spec, gross, pf, pt, tds, lop, net,
        present, absent, late, half, attRate,
        payslipInfo.toString(),
        taxRegime, taxDeclInfo, ytdGross, ytdNet, ytdTds, payDay);

        return callGeminiApi(systemPrompt, message);
    }

    private String callGeminiApi(String systemPrompt, String userMessage) {
        if (geminiApiKey == null || geminiApiKey.trim().isEmpty() || "your_google_ai_key_here".equals(geminiApiKey)) {
            return "AI feature is not configured. Missing API Key.";
        }

        try {
            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);

            String unifiedPrompt = systemPrompt + "\n\nEmployee Question: " + userMessage;

            Map<String, Object> body = new HashMap<>();
            
            // Contents array
            List<Map<String, Object>> contents = new ArrayList<>();
            Map<String, Object> contentMap = new HashMap<>();
            List<Map<String, String>> parts = new ArrayList<>();
            Map<String, String> textPart = new HashMap<>();
            textPart.put("text", unifiedPrompt);
            parts.add(textPart);
            contentMap.put("parts", parts);
            contents.add(contentMap);
            body.put("contents", contents);

            // Generation config
            Map<String, Object> genConfig = new HashMap<>();
            genConfig.put("temperature", 0.7);
            genConfig.put("maxOutputTokens", 1024);
            body.put("generationConfig", genConfig);

            HttpEntity<Map<String, Object>> requestEntity = new HttpEntity<>(body, headers);

            String url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=" + geminiApiKey;

            @SuppressWarnings("rawtypes")
            ResponseEntity<Map> response = restTemplate.exchange(
                    url,
                    HttpMethod.POST,
                    requestEntity,
                    Map.class
            );

            if (response.getStatusCode().is2xxSuccessful() && response.getBody() != null) {
                @SuppressWarnings("unchecked")
                Map<String, Object> resBody = response.getBody();
                
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> candidates = (List<Map<String, Object>>) resBody.get("candidates");
                
                if (candidates != null && !candidates.isEmpty()) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> content = (Map<String, Object>) candidates.get(0).get("content");
                    if (content != null) {
                        @SuppressWarnings("unchecked")
                        List<Map<String, Object>> resParts = (List<Map<String, Object>>) content.get("parts");
                        if (resParts != null && !resParts.isEmpty()) {
                            return (String) resParts.get(0).get("text");
                        }
                    }
                }
            }
            return "Sorry, I received an invalid response from the AI.";

        } catch (Exception e) {
            System.out.println("AI Chat Error: " + e.getMessage());
            e.printStackTrace();
            return "Sorry, I'm unable to answer right now. Please contact HR. (Error: " + e.getMessage() + ")";
        }
    }

    private double d(Double val) { return val != null ? val : 0.0; }
    private String s(String val) { return val != null ? val : "N/A"; }
    private int monthValue(String month) {
        try { return Month.valueOf(month.toUpperCase()).getValue(); }
        catch (Exception e) { return 0; }
    }
}
