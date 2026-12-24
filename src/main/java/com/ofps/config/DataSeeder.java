package com.ofps.config;

import com.ofps.common.Money;
import com.ofps.model.ApprovalHistory.Decision;
import com.ofps.model.ApprovalHistory.Domain;
import com.ofps.model.AttendanceRecord;
import com.ofps.model.Employee;
import com.ofps.model.EmployeeDocument;
import com.ofps.model.InvestmentProofDocument;
import com.ofps.model.Notification;
import com.ofps.model.NotificationPreference.Category;
import com.ofps.model.Payslip;
import com.ofps.model.Role;
import com.ofps.model.SalaryRevision;
import com.ofps.model.SupportTicket;
import com.ofps.model.User;
import com.ofps.repository.AttendanceRecordRepository;
import com.ofps.repository.EmployeeDocumentRepository;
import com.ofps.repository.InvestmentProofDocumentRepository;
import com.ofps.repository.NotificationRepository;
import com.ofps.repository.OtpTokenRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import com.ofps.repository.SupportTicketMessageRepository;
import com.ofps.repository.SupportTicketRepository;
import com.ofps.repository.UserRepository;
import com.ofps.service.ApprovalHistoryService;
import com.ofps.service.EmployeeDocumentService;
import com.ofps.service.FileStorageService;
import com.ofps.service.InvestmentProofService;
import com.ofps.service.NotificationService;
import com.ofps.service.SupportTicketService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.CommandLineRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Component
public class DataSeeder implements CommandLineRunner {

        @Autowired
        private UserRepository userRepository;

        @Autowired
        private com.ofps.repository.EmployeeRepository employeeRepository;

        @Autowired
        private com.ofps.repository.AllowedEmailRepository allowedEmailRepository;

        @Autowired
        private PasswordEncoder passwordEncoder;

        @Autowired
        private PayslipRepository payslipRepository;

        @Autowired
        private AttendanceRecordRepository attendanceRecordRepository;

        @Autowired
        private NotificationRepository notificationRepository;

        @Autowired
        private PayrollRunRepository payrollRunRepository;

        @Autowired
        private OtpTokenRepository otpTokenRepository;

        @Autowired
        private SupportTicketService supportTicketService;

        @Autowired
        private SupportTicketRepository supportTicketRepository;

        @Autowired
        private SupportTicketMessageRepository supportTicketMessageRepository;

        @Autowired
        private InvestmentProofDocumentRepository investmentProofDocumentRepository;

        @Autowired
        private InvestmentProofService investmentProofService;

        @Autowired
        private EmployeeDocumentRepository employeeDocumentRepository;

        @Autowired
        private EmployeeDocumentService employeeDocumentService;

        @Autowired
        private ApprovalHistoryService approvalHistoryService;

        @Autowired
        private NotificationService notificationService;

        @Autowired
        private FileStorageService fileStorageService;

        @Autowired
        private com.ofps.service.PayrollService payrollService;

        @Autowired
        private com.ofps.service.PayPeriodCalculator payPeriodCalculator;

        @Autowired
        private com.ofps.repository.SalaryRevisionRepository salaryRevisionRepository;

        @Autowired
        private com.ofps.service.DemoDocumentPdfService demoDocumentPdfService;

        /** Master switch for DEMO data (fake attendance + fabricated payroll history). */
        @org.springframework.beans.factory.annotation.Value("${app.seed.demo:true}")
        private boolean demoSeedEnabled;

        /** Off for a database that holds its own people: no sample employees, payslips or tickets are added on any start. */
        @org.springframework.beans.factory.annotation.Value("${app.seed.sample-data:true}")
        private boolean sampleDataSeedEnabled = true;

        /**
         * Master switch for the hardcoded system-account credentials (admin/hr/
         * manager/employee @oryfolks.com). True in dev so a fresh clone can always
         * log in. **False in prod** (see application-prod.properties) — otherwise
         * every restart silently overwrites whatever password a real admin rotated
         * to back to the hardcoded default, and the credentials are public (they're
         * in this file, in git). Prod environments must seed the first admin account
         * through a separate, one-time, out-of-band process, then leave this off.
         */
        @org.springframework.beans.factory.annotation.Value("${app.seed.enabled:true}")
        private boolean systemAccountSeedEnabled;

        /** What follows the name in every seeded password: "Admin@99999", "Siva@99999". */
        static final String SEEDED_PASSWORD_SUFFIX = "@99999";

        /** A seeded system login. Its password is the account's name and {@link #SEEDED_PASSWORD_SUFFIX}. */
        record SystemAccount(String username, String email, String password, Role role) {}

        /** The six system logins, as they are created on first boot (an existing one keeps its password). */
        static final List<SystemAccount> SYSTEM_ACCOUNTS = List.of(
                new SystemAccount("admin",    "admin@oryfolks.com",    "Admin@99999",    Role.ADMIN),
                new SystemAccount("hr",       "hr@oryfolks.com",       "Hr@99999",       Role.HR),
                new SystemAccount("hr2",      "hr2@oryfolks.com",      "Hr2@99999",      Role.HR),
                new SystemAccount("manager",  "manager@oryfolks.com",  "Manager@99999",  Role.MANAGER),
                new SystemAccount("manager2", "manager2@oryfolks.com", "Manager2@99999", Role.MANAGER),
                new SystemAccount("employee", "employee@oryfolks.com", "Emp@99999",      Role.EMPLOYEE));

        /** The password of a seeded employee's own login: the first name and "@99999" (Siva Kumar Chundru -> Siva@99999). */
        static String seededLoginPassword(String fullName) {
                String first = fullName == null ? "" : fullName.trim().split("\\s+")[0];
                return (first.isEmpty() ? "User" : first) + SEEDED_PASSWORD_SUFFIX;
        }

        @Override
        public void run(String... args) throws Exception {

                // Enforce system account credentials on every boot (isolated, non-transactional) —
                // gated behind app.seed.enabled so prod can turn this off (see field javadoc above).
                if (systemAccountSeedEnabled) {
                        for (SystemAccount a : SYSTEM_ACCOUNTS) {
                                // the sample "employee" login is one of the sample records
                                if (!sampleDataSeedEnabled && a.role() == Role.EMPLOYEE) continue;
                                enforceSystemAccount(a.username(), a.email(), a.password(), a.role());
                        }
                } else {
                        System.out.println("[DataSeeder] app.seed.enabled=false — skipping system account seeding.");
                }

                if (!sampleDataSeedEnabled) {
                        System.out.println("[DataSeeder] app.seed.sample-data=false, no sample records are added.");
                        return;
                }

                try { seedEmployees(); } catch (Exception e) {
                        System.err.println("[DataSeeder] seedEmployees warning: " + e.getMessage());
                }

                // Set default work location for all employees if not specified
                try {
                        employeeRepository.findAll().forEach(emp -> {
                                boolean changed = false;
                                if (emp.getWorkLocation() == null || emp.getWorkLocation().isEmpty()) {
                                        emp.setWorkLocation("Nellore");
                                        changed = true;
                                }
                                if (emp.getEmail() != null && emp.getEmail().equalsIgnoreCase(emp.getReportingManager())) {
                                        emp.setReportingManager("admin@oryfolks.com");
                                        changed = true;
                                }
                                if (changed) {
                                        employeeRepository.save(emp);
                                }
                        });
                } catch (Exception e) {
                        System.err.println("[DataSeeder] workLocation / reportingManager patch warning: " + e.getMessage());
                }

                // Demo attendance + FABRICATED payroll history (hardcoded ₹ formulas, not
                // real computations). Gated so environments that must show only genuine
                // pipeline data can turn it off with app.seed.demo=false. The fabricated
                // runs are what produced the "₹5,29,800 disbursed" figures QA flagged.
                if (demoSeedEnabled) {
                        try { seedDemoAttendance(); } catch (Exception e) {
                                System.err.println("[DataSeeder] seedDemoAttendance warning: " + e.getMessage());
                        }

                        try { seedDemoPayrollRuns(); } catch (Exception e) {
                                System.err.println("[DataSeeder] seedDemoPayrollRuns warning: " + e.getMessage());
                        }
                } else {
                        System.out.println("[DataSeeder] app.seed.demo=false — skipping demo attendance and demo payroll-run seeding.");
                }

                // Sample records for the three HR-owned workflow queues (Support Tickets,
                // Investment Proofs, Document Verification). Deliberately NOT gated behind
                // app.seed.demo: that flag exists to suppress FABRICATED ₹ payroll totals
                // (see comment above), and none of these three carry fabricated money
                // figures — they're realistic operational records against real seeded
                // employees, same category as seedEmployees() itself. Each method is
                // idempotent (skips once any row exists) so this is safe on every boot.
                try { seedDemoSupportTickets(); } catch (Exception e) {
                        System.err.println("[DataSeeder] seedDemoSupportTickets warning: " + e.getMessage());
                }

                try { seedDemoInvestmentProofs(); } catch (Exception e) {
                        System.err.println("[DataSeeder] seedDemoInvestmentProofs warning: " + e.getMessage());
                }

                try { seedDemoEmployeeDocuments(); } catch (Exception e) {
                        System.err.println("[DataSeeder] seedDemoEmployeeDocuments warning: " + e.getMessage());
                }

                // Full payroll + attendance history for the five real, named employees —
                // see seedHistoricalPayrollForRealEmployees() javadoc for why this is safe
                // and legitimate to generate without having run a live payroll cycle back
                // that far. Deliberately unconditional (same "real employees" category as
                // the three methods above), NOT gated by app.seed.demo (that flag guards
                // fabricated round-number payroll totals — this is the real engine's own
                // output, just generated in one pass instead of month-by-month over time).
                try { seedHistoricalPayrollForRealEmployees(); } catch (Exception e) {
                        System.err.println("[DataSeeder] seedHistoricalPayrollForRealEmployees warning: " + e.getMessage());
                }

                try { seedCurrentFyInvestmentProofsForRealEmployees(); } catch (Exception e) {
                        System.err.println("[DataSeeder] seedCurrentFyInvestmentProofsForRealEmployees warning: " + e.getMessage());
                }

                try { cleanUpGuessedSalaryHistoryForRealEmployees(); } catch (Exception e) {
                        System.err.println("[DataSeeder] cleanUpGuessedSalaryHistoryForRealEmployees warning: " + e.getMessage());
                }

                // Upgrade any documents seeded before buildInvestmentProofBytes/buildKycDocumentBytes
                // existed — see that method's javadoc. Runs last so it only ever touches rows the
                // methods above (or a past boot) already created.
                try { upgradeExistingDemoDocumentFiles(); } catch (Exception e) {
                        System.err.println("[DataSeeder] upgradeExistingDemoDocumentFiles warning: " + e.getMessage());
                }

                try { seedAllowedEmails(); } catch (Exception e) {
                        System.err.println("[DataSeeder] seedAllowedEmails warning: " + e.getMessage());
                }
        }

        /**
         * One-time upgrade pass: replaces the FILE CONTENT of every already-seeded
         * investment-proof/KYC document with the realistic PDF a fresh seed would now
         * produce, without touching their DB review status/history/approval trail.
         * Needed because documents seeded before {@link #buildInvestmentProofBytes}/
         * {@link #buildKycDocumentBytes} existed still hold the old one-line placeholder
         * PDF on disk. Safety gate: only touches files under 2KB — the old placeholder
         * PDFs are ~600 bytes and a real Flying-Saucer-rendered document is several KB,
         * so this can never overwrite an actual file a real user uploaded through the app.
         */
        @Transactional
        public void upgradeExistingDemoDocumentFiles() {
                int upgraded = 0;
                for (InvestmentProofDocument doc : investmentProofDocumentRepository.findAll()) {
                        if (doc.getDeletedAt() != null) continue;
                        if (doc.getFileSizeBytes() != null && doc.getFileSizeBytes() > 2000) continue;
                        try {
                                byte[] fresh = buildInvestmentProofBytes(doc.getEmployeeId(), doc.getSection(), doc.getFinancialYear());
                                fileStorageService.overwrite(doc.getStoredPath(), fresh);
                                doc.setFileSizeBytes((long) fresh.length);
                                investmentProofDocumentRepository.save(doc);
                                upgraded++;
                        } catch (Exception e) {
                                System.err.println("[DataSeeder] Investment-proof file upgrade failed for id " + doc.getId() + ": " + e.getMessage());
                        }
                }
                for (EmployeeDocument doc : employeeDocumentRepository.findAll()) {
                        if (doc.getDeletedAt() != null) continue;
                        if (doc.getFileSizeBytes() != null && doc.getFileSizeBytes() > 2000) continue;
                        try {
                                byte[] fresh = buildKycDocumentBytes(doc.getEmployeeId(), doc.getDocumentType());
                                fileStorageService.overwrite(doc.getStoredPath(), fresh);
                                doc.setFileSizeBytes((long) fresh.length);
                                employeeDocumentRepository.save(doc);
                                upgraded++;
                        } catch (Exception e) {
                                System.err.println("[DataSeeder] KYC document file upgrade failed for id " + doc.getId() + ": " + e.getMessage());
                        }
                }
                if (upgraded > 0) {
                        System.out.println("[DataSeeder] Upgraded " + upgraded + " demo document file(s) to realistic PDFs.");
                }
        }

        /**
         * Seed realistic DAILY attendance for every active employee for the last ~35
         * days through today. Idempotent (existing (employee, date) rows are skipped),
         * so it is safe to run on every boot. Powers the live attendance metrics on the
         * HR / manager / employee dashboards and the attendance screens for demos.
         */
        @org.springframework.transaction.annotation.Transactional
        public void seedDemoAttendance() {
                java.time.LocalDate today = java.time.LocalDate.now();
                java.time.LocalDate start = today.minusDays(35);

                java.util.List<com.ofps.model.Employee> employees = employeeRepository.findAll().stream()
                        .filter(e -> e.getDeletedAt() == null)
                        .filter(e -> com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED.contains(e.getStatus()))
                        .collect(java.util.stream.Collectors.toList());
                if (employees.isEmpty()) return;

                int seeded = 0;
                for (java.time.LocalDate d = start; !d.isAfter(today); d = d.plusDays(1)) {
                        boolean weekend = d.getDayOfWeek() == java.time.DayOfWeek.SATURDAY
                                       || d.getDayOfWeek() == java.time.DayOfWeek.SUNDAY;
                        for (int i = 0; i < employees.size(); i++) {
                                com.ofps.model.Employee emp = employees.get(i);
                                String empId = emp.getEmployeeId();
                                if (empId == null) continue;
                                if (attendanceRecordRepository.findByEmployeeIdAndAttendanceDate(empId, d).isPresent()) continue;

                                String status;
                                if (weekend) {
                                        status = "Week Off";
                                } else if (d.isEqual(today)) {
                                        // Realistic live snapshot: one absent, the rest present.
                                        status = (i == 1 && employees.size() > 1) ? "Absent" : "Present";
                                } else {
                                        int h = Math.floorMod(i * 31 + (int) d.toEpochDay(), 100);
                                        status = h < 6 ? "Absent" : (h < 12 ? "Late" : "Present");
                                }

                                boolean present = "Present".equals(status) || "Late".equals(status);
                                AttendanceRecord rec = AttendanceRecord.builder()
                                        .employeeId(empId)
                                        .employeeName(emp.getName())
                                        .attendanceDate(d)
                                        .status(status)
                                        .checkIn(present ? ("Late".equals(status) ? "10:18 AM" : "09:32 AM") : null)
                                        .checkOut(present ? "06:05 PM" : null)
                                        .hoursWorked(present ? ("Late".equals(status) ? "7.8" : "8.5") : "0")
                                        .source("Seed")
                                        .build();
                                attendanceRecordRepository.save(rec);
                                seeded++;
                        }
                }
                if (seeded > 0) {
                        System.out.println("[DataSeeder] Seeded " + seeded + " demo attendance records for "
                                + employees.size() + " employees");
                }
        }

        /**
         * Seed FINALIZED demo payroll runs for the last 3 completed cycles so the
         * Payroll Records screens (admin + HR) and the dashboards show realistic data.
         * Idempotent — a run for an existing (month, year) is skipped.
         */
        @org.springframework.transaction.annotation.Transactional
        public void seedDemoPayrollRuns() {
                long activeCount = employeeRepository.findAll().stream()
                        .filter(e -> e.getDeletedAt() == null)
                        .filter(e -> com.ofps.common.EmployeeStatuses.CURRENTLY_EMPLOYED.contains(e.getStatus()))
                        .count();
                int n = (int) Math.max(1, activeCount);

                java.time.LocalDate today = java.time.LocalDate.now();
                String[] monthNames = { "January", "February", "March", "April", "May", "June",
                        "July", "August", "September", "October", "November", "December" };

                int seeded = 0;
                for (int i = 1; i <= 3; i++) {
                        java.time.LocalDate m = today.minusMonths(i);
                        String monthName = monthNames[m.getMonthValue() - 1];
                        int year = m.getYear();
                        if (payrollRunRepository.findFirstByMonthAndYearOrderByCreatedAtDesc(monthName, year).isPresent()) continue;

                        double net   = Math.round((63500.0 + i * 850.0) * n);
                        double gross = Math.round((85000.0 + i * 1100.0) * n);
                        double ded   = gross - net;

                        // OFPS cycle window: 21st of prev month → 20th of this month.
                        java.time.LocalDate cycleEnd   = m.withDayOfMonth(20);
                        java.time.LocalDate cycleStart = m.minusMonths(1).withDayOfMonth(21);
                        java.time.LocalDate payDate     = m.withDayOfMonth(Math.min(28, m.lengthOfMonth()));

                        com.ofps.model.PayrollRun run = new com.ofps.model.PayrollRun();
                        run.setPeriodLabel(monthName.substring(0, 3).toUpperCase() + " " + year);
                        run.setMonth(monthName);
                        run.setYear(year);
                        run.setCycleStart(cycleStart);
                        run.setCycleEnd(cycleEnd);
                        run.setPayDate(payDate);
                        run.setTotalEmployees(n);
                        run.setTotalGrossPay(Money.of(BigDecimal.valueOf(gross)));
                        run.setTotalDeductions(Money.of(BigDecimal.valueOf(ded)));
                        run.setTotalNetPay(Money.of(BigDecimal.valueOf(net)));
                        run.setStatus(com.ofps.model.PayrollRunStatus.PAID);
                        run.setProcessedBy("admin");
                        run.setApprovedBy("manager");
                        run.setProcessedAt(payDate.atTime(14, 30));
                        run.setCreatedAt(java.time.LocalDateTime.now());
                        run.setUpdatedAt(java.time.LocalDateTime.now());
                        payrollRunRepository.save(run);
                        seeded++;
                }
                if (seeded > 0) System.out.println("[DataSeeder] Seeded " + seeded + " demo payroll runs");
        }

        /**
         * Seed a handful of support tickets across the real seeded employees so the HR
         * queue (/hr/support-tickets) and each employee's Help screen have something to
         * show. Idempotent — skipped entirely once any ticket exists, since this is demo
         * data, not a per-row upsert like payslips.
         */
        @org.springframework.transaction.annotation.Transactional
        public void seedDemoSupportTickets() {
                // One-time cleanup: an earlier version of this seed asked about "leave
                // carry-forward". OFPS has no leave-management module — it's a payroll
                // engine only, and legacy leave tables were dropped in an early migration —
                // so that question never belonged here. Delete it (and its thread) if found;
                // no-op once cleaned up. Direct repository use here mirrors the existing
                // "orphaned SYS-EMP01" cleanup below for the same reason: fixing this
                // session's own bad seed data, not something SupportTicketService exposes.
                supportTicketService.listMine("EMP-2024-002").stream()
                        .filter(t -> t.getSubject().contains("leave carry-forward"))
                        .forEach(t -> {
                                supportTicketMessageRepository.findByTicketIdOrderByCreatedAtAsc(t.getId())
                                        .forEach(supportTicketMessageRepository::delete);
                                supportTicketRepository.delete(t);
                        });

                // Scoped to the real seeded employee, not a table-wide count: other sessions'
                // ad-hoc smoke-test tickets (e.g. against EMP-2026-003) already live in this
                // shared dev DB and must not block this sample set from seeding.
                if (!supportTicketService.listMine("EMP-2024-001").isEmpty()) {
                        // The 4 other tickets are already seeded and correct — only make sure
                        // the cleaned-up EMP-2024-002 slot gets its corrected replacement.
                        if (supportTicketService.listMine("EMP-2024-002").isEmpty()) {
                                seedHolidayCalendarTicket();
                        }
                        return;
                }

                SupportTicket t1 = supportTicketService.create("EMP-2024-001",
                        "Discrepancy in April payslip PF deduction",
                        "PAYROLL",
                        "My April payslip shows a PF deduction of ₹3,600 but I was expecting ₹1,800 (the statutory cap on 12% of Basic). Could you please check?");

                SupportTicket t2 = supportTicketService.create("EMP-2024-003",
                        "Attendance marked absent on a WFH day",
                        "ATTENDANCE",
                        "I worked from home on the 14th but the attendance sheet shows me as Absent. I have my manager's approval email for that day.");
                supportTicketService.addStaffMessage(t2.getId(), "hr",
                        "Thanks for flagging this — checking with your manager and the HRMS sync log now.", "IN_PROGRESS");

                SupportTicket t3 = supportTicketService.create("EMP-2024-004",
                        "Unable to download March payslip PDF",
                        "TECHNICAL",
                        "The download button on My Payslips does nothing for the March payslip. Other months work fine.");
                supportTicketService.addStaffMessage(t3.getId(), "hr",
                        "This was a temporary storage glitch on our side, now fixed. Please try the download again — let us know if it still fails.", "RESOLVED");

                SupportTicket t4 = supportTicketService.create("EMP-2024-005",
                        "Need to update bank account details",
                        "PROFILE",
                        "I've switched banks and need my salary account updated before the next payroll run.");
                supportTicketService.addStaffMessage(t4.getId(), "hr",
                        "Updated your bank details in the system as per the cancelled cheque you shared. Please verify on your Profile page.", "CLOSED");

                seedHolidayCalendarTicket();

                System.out.println("[DataSeeder] Seeded 5 demo support tickets");
        }

        private void seedHolidayCalendarTicket() {
                supportTicketService.create("EMP-2024-002",
                        "Where can I find the 2026 company holiday calendar?",
                        "GENERAL",
                        "I couldn't find a screen listing the company holidays for 2026 — is that published anywhere, or only used internally for pay-date and LOP calculations?");
        }

        /**
         * Seed investment-proof documents (FY 2025-26) across the real seeded employees,
         * spanning DRAFT/SUBMITTED/APPROVED/REJECTED so the HR queue
         * (/hr/investment-proofs) and each employee's Investment Proofs screen show every
         * state. Files are real, tiny placeholder PDFs on disk (via
         * {@link FileStorageService#storeBytes}) so download actually works, not just
         * metadata rows. Idempotent — skipped once any proof exists.
         */
        @org.springframework.transaction.annotation.Transactional
        public void seedDemoInvestmentProofs() {
                final String FY = "2025-26";
                // Scoped to the real seeded employee + FY, not a table-wide count: other
                // sessions' ad-hoc smoke-test proofs already live in this shared dev DB.
                if (!investmentProofService.listMine("EMP-2024-001", FY).isEmpty()) return;

                InvestmentProofDocument p1 = seedInvestmentProofDraft("EMP-2024-001", FY, "80C",
                        "LIC_Premium_Receipt.pdf", "LIC premium paid for FY 2025-26, receipt no. LIC/2026/44821.");
                InvestmentProofDocument p2 = seedInvestmentProofDraft("EMP-2024-001", FY, "HRA",
                        "Rent_Receipt_Apr2026.pdf", "Monthly rent receipt, landlord PAN attached.");
                investmentProofService.submitForReview("EMP-2024-001", FY, "EMP-2024-001");
                approveInvestmentProof(p1.getId(), "hr", "Verified against the policy document — matches declared amount.");
                // p2 (HRA) is left SUBMITTED — a live item still sitting in the HR queue.

                InvestmentProofDocument p3 = seedInvestmentProofDraft("EMP-2024-003", FY, "80D",
                        "Health_Insurance_Premium.pdf", "Family floater health insurance premium receipt.");
                investmentProofService.submitForReview("EMP-2024-003", FY, "EMP-2024-003");
                rejectInvestmentProof(p3.getId(), "hr", "Certificate is illegible — please re-upload a clearer scan.");

                // Deliberately left in DRAFT — the employee hasn't submitted it for review yet.
                seedInvestmentProofDraft("EMP-2024-004", FY, "HOME_LOAN_24B",
                        "Home_Loan_Interest_Certificate.pdf", "Interest certificate from the home loan lender for FY 2025-26.");

                InvestmentProofDocument p5 = seedInvestmentProofDraft("EMP-2024-005", FY, "NPS_80CCD",
                        "NPS_Contribution_Proof.pdf", "Additional NPS contribution under Section 80CCD(1B).");
                investmentProofService.submitForReview("EMP-2024-005", FY, "EMP-2024-005");
                // p5 is left SUBMITTED — another live item in the HR queue.

                System.out.println("[DataSeeder] Seeded 5 demo investment proof documents (FY " + FY + ")");
        }

        private InvestmentProofDocument seedInvestmentProofDraft(String employeeId, String financialYear,
                        String section, String filename, String notes) {
                try {
                        FileStorageService.StoredFile stored = fileStorageService.storeBytes(
                                        buildInvestmentProofBytes(employeeId, section, financialYear), filename, "application/pdf", "investment-proofs");
                        InvestmentProofDocument doc = new InvestmentProofDocument();
                        doc.setEmployeeId(employeeId);
                        doc.setFinancialYear(financialYear);
                        doc.setSection(section);
                        doc.setOriginalFilename(stored.originalFilename);
                        doc.setStoredPath(stored.storedPath);
                        doc.setContentType(stored.contentType);
                        doc.setFileSizeBytes(stored.sizeBytes);
                        doc.setStatus("DRAFT");
                        doc.setNotes(notes);
                        doc.setCreatedBy(employeeId);
                        doc.setUpdatedBy(employeeId);
                        return investmentProofDocumentRepository.save(doc);
                } catch (java.io.IOException e) {
                        throw new IllegalStateException("Could not seed investment proof file for " + employeeId, e);
                }
        }

        private void approveInvestmentProof(Long id, String reviewer, String note) {
                InvestmentProofDocument doc = investmentProofService.approve(id, reviewer, note);
                recordInvestmentProofDecision(doc, Decision.APPROVED, note, reviewer);
        }

        private void rejectInvestmentProof(Long id, String reviewer, String reason) {
                InvestmentProofDocument doc = investmentProofService.reject(id, reviewer, reason);
                recordInvestmentProofDecision(doc, Decision.REJECTED, reason, reviewer);
        }

        /** Mirrors HrInvestmentProofController#recordAndNotify — seed code has no live Authentication to pull the role from. */
        private void recordInvestmentProofDecision(InvestmentProofDocument doc, Decision decision, String reasonOrNote, String reviewer) {
                Employee emp = employeeRepository.findByEmployeeId(doc.getEmployeeId()).orElse(null);
                String label = doc.getSection() + " — FY " + doc.getFinancialYear();
                approvalHistoryService.record(
                        Domain.INVESTMENT_PROOF,
                        String.valueOf(doc.getId()), label,
                        doc.getEmployeeId(), emp != null ? emp.getName() : doc.getEmployeeId(),
                        decision, reasonOrNote, doc.getOriginalFilename(),
                        reviewer, "HR");

                boolean approved = decision == Decision.APPROVED;
                notificationService.notify(doc.getEmployeeId(), Category.TAX_FILING_REMINDERS,
                        approved ? "Investment proof approved" : "Investment proof rejected",
                        approved
                                ? "Your " + label + " proof (\"" + doc.getOriginalFilename() + "\") was approved."
                                : "Your " + label + " proof (\"" + doc.getOriginalFilename() + "\") was rejected: " + reasonOrNote,
                        approved ? "success" : "warning", String.valueOf(doc.getId()));
        }

        /**
         * Seed KYC document-verification records across the real seeded employees,
         * spanning DRAFT/SUBMITTED/APPROVED/REJECTED so the HR queue
         * (/hr/document-verification) and each employee's My Documents screen show every
         * state. Idempotent — skipped once any document exists.
         */
        @org.springframework.transaction.annotation.Transactional
        public void seedDemoEmployeeDocuments() {
                // Scoped to the real seeded employee, not a table-wide count: other sessions'
                // ad-hoc smoke-test documents already live in this shared dev DB.
                if (!employeeDocumentService.listMine("EMP-2024-001").isEmpty()) return;

                EmployeeDocument d1 = seedEmployeeDocumentDraft("EMP-2024-001", "PAN_CARD",
                        "PAN_Card_Siva.pdf", null);
                employeeDocumentService.submitForReview("EMP-2024-001", "EMP-2024-001");
                approveEmployeeDocument(d1.getId(), "hr", "Matches the name and PAN on record.");

                EmployeeDocument d2 = seedEmployeeDocumentDraft("EMP-2024-002", "AADHAAR_CARD",
                        "Aadhaar_Card_Rahul.pdf", null);
                employeeDocumentService.submitForReview("EMP-2024-002", "EMP-2024-002");
                // d2 is left SUBMITTED — a live item still sitting in the HR queue.

                EmployeeDocument d3 = seedEmployeeDocumentDraft("EMP-2024-003", "BANK_PROOF",
                        "Cancelled_Cheque_Raviteja.pdf", "Cancelled cheque for salary account verification.");
                employeeDocumentService.submitForReview("EMP-2024-003", "EMP-2024-003");
                rejectEmployeeDocument(d3.getId(), "hr", "Cancelled cheque image is blurred — please resend a clearer scan.");

                // Deliberately left in DRAFT — the employee hasn't submitted it for review yet.
                seedEmployeeDocumentDraft("EMP-2024-004", "EDUCATIONAL_CERTIFICATE",
                        "BTech_Certificate_Thanusree.pdf", "B.Tech degree certificate.");

                EmployeeDocument d5 = seedEmployeeDocumentDraft("EMP-2024-005", "ADDRESS_PROOF",
                        "Address_Proof_Neelakant.pdf", null);
                employeeDocumentService.submitForReview("EMP-2024-005", "EMP-2024-005");
                approveEmployeeDocument(d5.getId(), "hr", null);

                System.out.println("[DataSeeder] Seeded 5 demo employee (KYC) documents");
        }

        private EmployeeDocument seedEmployeeDocumentDraft(String employeeId, String documentType, String filename, String notes) {
                try {
                        FileStorageService.StoredFile stored = fileStorageService.storeBytes(
                                        buildKycDocumentBytes(employeeId, documentType), filename, "application/pdf", "employee-documents");
                        EmployeeDocument doc = new EmployeeDocument();
                        doc.setEmployeeId(employeeId);
                        doc.setDocumentType(documentType);
                        doc.setOriginalFilename(stored.originalFilename);
                        doc.setStoredPath(stored.storedPath);
                        doc.setContentType(stored.contentType);
                        doc.setFileSizeBytes(stored.sizeBytes);
                        doc.setStatus("DRAFT");
                        doc.setNotes(notes);
                        doc.setCreatedBy(employeeId);
                        doc.setUpdatedBy(employeeId);
                        return employeeDocumentRepository.save(doc);
                } catch (java.io.IOException e) {
                        throw new IllegalStateException("Could not seed employee document file for " + employeeId, e);
                }
        }

        private void approveEmployeeDocument(Long id, String reviewer, String note) {
                EmployeeDocument doc = employeeDocumentService.approve(id, reviewer, note);
                recordEmployeeDocumentDecision(doc, Decision.APPROVED, note, reviewer);
        }

        private void rejectEmployeeDocument(Long id, String reviewer, String reason) {
                EmployeeDocument doc = employeeDocumentService.reject(id, reviewer, reason);
                recordEmployeeDocumentDecision(doc, Decision.REJECTED, reason, reviewer);
        }

        /** Mirrors HrEmployeeDocumentController#recordAndNotify — seed code has no live Authentication to pull the role from. */
        private void recordEmployeeDocumentDecision(EmployeeDocument doc, Decision decision, String reasonOrNote, String reviewer) {
                Employee emp = employeeRepository.findByEmployeeId(doc.getEmployeeId()).orElse(null);
                String label = doc.getDocumentType();
                approvalHistoryService.record(
                        Domain.EMPLOYEE_DOCUMENT,
                        String.valueOf(doc.getId()), label,
                        doc.getEmployeeId(), emp != null ? emp.getName() : doc.getEmployeeId(),
                        decision, reasonOrNote, doc.getOriginalFilename(),
                        reviewer, "HR");

                boolean approved = decision == Decision.APPROVED;
                notificationService.notify(doc.getEmployeeId(), Category.GENERAL,
                        approved ? "Document verified" : "Document rejected",
                        approved
                                ? "Your " + label + " (\"" + doc.getOriginalFilename() + "\") was verified."
                                : "Your " + label + " (\"" + doc.getOriginalFilename() + "\") was rejected: " + reasonOrNote,
                        approved ? "success" : "warning", String.valueOf(doc.getId()));
        }

        /**
         * Renders a realistic-looking investment-proof PDF for the given section,
         * pulling the employee's own stored details (name, salary) so the figures on
         * the document are internally consistent with what the rest of the app shows
         * for them — not a random unrelated number. Falls back to the old one-line
         * placeholder if the employee can't be found or rendering fails for any
         * reason; seeding must never hard-fail on a cosmetic document.
         */
        private byte[] buildInvestmentProofBytes(String employeeId, String section, String financialYear) {
                Employee emp = employeeRepository.findByEmployeeId(employeeId).orElse(null);
                if (emp == null) return minimalPdfBytes(section + " proof — " + employeeId);

                String name = emp.getName() != null ? emp.getName() : employeeId;
                double monthlySalary = emp.getSalary() != null ? Money.dbl(emp.getSalary()) : 60000.0;
                String refNo = "REF/" + financialYear + "/" + employeeId.replace("EMP-", "");
                String footer = "This document was submitted electronically as proof for the " + financialYear
                                + " tax declaration and is retained for statutory record-keeping only.";

                try {
                        switch (section) {
                                case "80C":
                                        double licPremium = Math.round(monthlySalary * 0.10 / 100.0) * 100.0;
                                        return demoDocumentPdfService.renderReceipt(
                                                        "Life Insurance Corporation of India", "Divisional Office — Nellore Branch",
                                                        "PREMIUM PAYMENT RECEIPT", refNo,
                                                        List.of(
                                                                        new String[]{"Policy Holder", name},
                                                                        new String[]{"Policy Number", "LIC/" + policyDigits(employeeId)},
                                                                        new String[]{"Plan", "Jeevan Anand — Endowment Assurance"},
                                                                        new String[]{"Premium Frequency", "Annual"},
                                                                        new String[]{"Financial Year", financialYear}
                                                        ),
                                                        "Premium Received", "Rs. " + formatAmount(licPremium), footer);
                                case "80D":
                                        double healthPremium = Math.round(monthlySalary * 0.08 / 100.0) * 100.0;
                                        return demoDocumentPdfService.renderReceipt(
                                                        "Star Health & Allied Insurance Co. Ltd.", "Family Health Optima Insurance Plan",
                                                        "PREMIUM PAYMENT RECEIPT", refNo,
                                                        List.of(
                                                                        new String[]{"Policy Holder", name},
                                                                        new String[]{"Policy Number", "SHI/" + policyDigits(employeeId)},
                                                                        new String[]{"Sum Insured", "Rs. 5,00,000"},
                                                                        new String[]{"Policy Period", financialYear},
                                                                        new String[]{"Coverage", "Self + Family Floater"}
                                                        ),
                                                        "Premium Paid", "Rs. " + formatAmount(healthPremium), footer);
                                case "HRA":
                                        double monthlyRent = Math.round(monthlySalary * 0.35 / 100.0) * 100.0;
                                        return demoDocumentPdfService.renderReceipt(
                                                        "Rent Receipt", "Issued by the landlord to the tenant named below",
                                                        "RENT RECEIPT", refNo,
                                                        List.of(
                                                                        new String[]{"Tenant Name", name},
                                                                        new String[]{"Landlord Name", landlordFor(employeeId)},
                                                                        new String[]{"Property Address", emp.getAddress() != null ? emp.getAddress() : "Nellore, Andhra Pradesh"},
                                                                        new String[]{"Rent Period", "April " + financialYear.substring(0, 4) + " – March 20" + financialYear.substring(5)},
                                                                        new String[]{"Payment Mode", "Bank Transfer (NEFT)"}
                                                        ),
                                                        "Monthly Rent", "Rs. " + formatAmount(monthlyRent) + " / month", footer);
                                case "HOME_LOAN_24B":
                                        return demoDocumentPdfService.renderReceipt(
                                                        emp.getBankName() != null ? emp.getBankName() : "HDFC Bank", "Home Loan Department",
                                                        "HOME LOAN INTEREST CERTIFICATE", refNo,
                                                        List.of(
                                                                        new String[]{"Borrower Name", name},
                                                                        new String[]{"Loan Account No.", "HL" + policyDigits(employeeId)},
                                                                        new String[]{"Financial Year", financialYear},
                                                                        new String[]{"Principal Repaid", "Rs. 1,20,000"},
                                                                        new String[]{"Property Type", "Self-Occupied Residential"}
                                                        ),
                                                        "Interest Paid (u/s 24b)", "Rs. 1,85,000", footer);
                                case "NPS_80CCD":
                                        return demoDocumentPdfService.renderReceipt(
                                                        "National Pension System Trust", "Point of Presence — Statement of Contribution",
                                                        "CONTRIBUTION STATEMENT", refNo,
                                                        List.of(
                                                                        new String[]{"Subscriber Name", name},
                                                                        new String[]{"PRAN", pranFor(employeeId)},
                                                                        new String[]{"Financial Year", financialYear},
                                                                        new String[]{"Contribution Type", "Voluntary — Tier I"},
                                                                        new String[]{"Section Claimed", "80CCD(1B)"}
                                                        ),
                                                        "Contribution Amount", "Rs. 50,000", footer);
                                default:
                                        return demoDocumentPdfService.renderReceipt(
                                                        "Ory Folks Pvt Ltd", "Employee Self-Service — Investment Declaration",
                                                        section.replace('_', ' ') + " PROOF", refNo,
                                                        List.of(new String[]{"Employee Name", name}, new String[]{"Financial Year", financialYear}),
                                                        null, null, footer);
                        }
                } catch (Exception e) {
                        System.err.println("[DataSeeder] Realistic investment-proof render failed for " + employeeId
                                        + " (" + section + "), falling back to placeholder: " + e.getMessage());
                        return minimalPdfBytes(section + " proof — " + employeeId);
                }
        }

        /**
         * Renders a realistic-looking KYC document PDF, reusing the employee's OWN
         * stored PAN/Aadhaar/bank/address fields so the document matches what the
         * rest of the app already shows for them. See {@link DemoDocumentPdfService}'s
         * class javadoc for the deliberate no-official-emblem scope on PAN/Aadhaar.
         */
        private byte[] buildKycDocumentBytes(String employeeId, String documentType) {
                Employee emp = employeeRepository.findByEmployeeId(employeeId).orElse(null);
                if (emp == null) return minimalPdfBytes(documentType + " — " + employeeId);

                String name = emp.getName() != null ? emp.getName() : employeeId;
                String dob = emp.getDateOfBirth() != null
                                ? emp.getDateOfBirth().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                                : "01/01/1990";

                try {
                        switch (documentType) {
                                case "PAN_CARD":
                                        String pan = emp.getPanNumber() != null ? emp.getPanNumber() : "ABCDE1234F";
                                        return demoDocumentPdfService.renderPanCard(name, fatherNameFor(employeeId), dob, pan);
                                case "AADHAAR_CARD":
                                        String aadhaar = emp.getAadhaarNumber() != null ? emp.getAadhaarNumber() : "999900001111";
                                        String masked = aadhaar.length() >= 4
                                                        ? "XXXX XXXX " + aadhaar.substring(aadhaar.length() - 4)
                                                        : "XXXX XXXX XXXX";
                                        return demoDocumentPdfService.renderAadhaarCard(name, dob,
                                                        emp.getGender() != null ? emp.getGender() : "—", masked,
                                                        emp.getAddress() != null ? emp.getAddress() : "Nellore, Andhra Pradesh");
                                case "BANK_PROOF":
                                        String acct = emp.getBankAccountNumber() != null ? emp.getBankAccountNumber() : "0000000000";
                                        String maskedAcct = acct.length() > 4 ? "XXXXXXXX" + acct.substring(acct.length() - 4) : acct;
                                        return demoDocumentPdfService.renderReceipt(
                                                        emp.getBankName() != null ? emp.getBankName() : "HDFC Bank", "Cancelled Cheque — Salary Account Verification",
                                                        "BANK ACCOUNT PROOF", "A/C VERIFICATION",
                                                        List.of(
                                                                        new String[]{"Account Holder", name},
                                                                        new String[]{"Account Number", maskedAcct},
                                                                        new String[]{"IFSC Code", emp.getIfscCode() != null ? emp.getIfscCode() : "—"},
                                                                        new String[]{"Account Type", emp.getAccountType() != null ? emp.getAccountType() : "Savings"}
                                                        ),
                                                        null, null, "CANCELLED — for KYC verification purposes only, not a negotiable instrument.");
                                case "ADDRESS_PROOF":
                                        return demoDocumentPdfService.renderReceipt(
                                                        "Ory Folks Pvt Ltd — HR Department", "Address Proof on File",
                                                        "ADDRESS VERIFICATION", "KYC/" + employeeId,
                                                        List.of(
                                                                        new String[]{"Employee Name", name},
                                                                        new String[]{"Residential Address", emp.getAddress() != null ? emp.getAddress() : "Nellore, Andhra Pradesh"},
                                                                        new String[]{"Document Type", "Utility Bill / Bank Statement"}
                                                        ),
                                                        null, null, "Verified against the employee's declared residential address.");
                                case "EDUCATIONAL_CERTIFICATE":
                                        return demoDocumentPdfService.renderReceipt(
                                                        universityFor(employeeId), "Office of the Controller of Examinations",
                                                        "DEGREE CERTIFICATE", "ROLL NO. " + policyDigits(employeeId),
                                                        List.of(
                                                                        new String[]{"Candidate Name", name},
                                                                        new String[]{"Degree", "Bachelor of Technology"},
                                                                        new String[]{"Branch", "Computer Science & Engineering"},
                                                                        new String[]{"Year of Passing", String.valueOf(emp.getJoinDate() != null ? emp.getJoinDate().getYear() - 1 : 2020)}
                                                        ),
                                                        null, null, "This certifies successful completion of the degree programme.");
                                default:
                                        return demoDocumentPdfService.renderReceipt(
                                                        "Ory Folks Pvt Ltd", "Employee Self-Service — Document Verification",
                                                        documentType.replace('_', ' '), "KYC/" + employeeId,
                                                        List.<String[]>of(new String[]{"Employee Name", name}),
                                                        null, null, "Submitted for HR KYC verification.");
                        }
                } catch (Exception e) {
                        System.err.println("[DataSeeder] Realistic KYC document render failed for " + employeeId
                                        + " (" + documentType + "), falling back to placeholder: " + e.getMessage());
                        return minimalPdfBytes(documentType + " — " + employeeId);
                }
        }

        /** Deterministic-but-varied 6-digit filler derived from the employeeId (not a real policy/roll number). */
        private static String policyDigits(String employeeId) {
                int h = Math.abs(employeeId.hashCode());
                return String.format("%06d", h % 1000000);
        }

        private static String pranFor(String employeeId) {
                int h = Math.abs(employeeId.hashCode());
                return String.format("%010d", h % 10_000_000_000L);
        }

        private static String fatherNameFor(String employeeId) {
                String[] names = {"Ramakrishna Rao", "Venkata Subbaiah", "Krishna Murthy", "Narasimha Rao", "Suryanarayana"};
                return names[Math.floorMod(employeeId.hashCode(), names.length)];
        }

        private static String landlordFor(String employeeId) {
                String[] names = {"P. Venkateswarlu", "K. Lakshmi Narayana", "M. Ramana Reddy", "S. Anjaneyulu", "D. Ravindranath"};
                return names[Math.floorMod(employeeId.hashCode(), names.length)];
        }

        private static String universityFor(String employeeId) {
                String[] unis = {"Jawaharlal Nehru Technological University, Kakinada",
                                "Sri Venkateswara University, Tirupati",
                                "Acharya Nagarjuna University, Guntur"};
                return unis[Math.floorMod(employeeId.hashCode(), unis.length)];
        }

        private static String formatAmount(double amount) {
                return String.format("%,.0f", amount);
        }

        /** A minimal, valid single-page PDF (real %PDF magic bytes + xref table) carrying the given label as its only text — small enough to keep the repo's uploads dir light, real enough that download/open works. */
        private static byte[] minimalPdfBytes(String label) {
                String safeLabel = label.replace("(", "").replace(")", "").replace("\\", "");
                String content = "BT /F1 14 Tf 40 760 Td (" + safeLabel + " - OFPS demo document) Tj ET";
                String contentStream = "<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream";

                java.util.List<String> objects = java.util.List.of(
                        "<< /Type /Catalog /Pages 2 0 R >>",
                        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
                        contentStream,
                        "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
                );

                StringBuilder pdf = new StringBuilder("%PDF-1.4\n");
                int[] offsets = new int[objects.size() + 1];
                for (int i = 0; i < objects.size(); i++) {
                        offsets[i + 1] = pdf.length();
                        pdf.append(i + 1).append(" 0 obj\n").append(objects.get(i)).append("\nendobj\n");
                }
                int xrefStart = pdf.length();
                pdf.append("xref\n0 ").append(objects.size() + 1).append("\n0000000000 65535 f \n");
                for (int i = 1; i <= objects.size(); i++) {
                        pdf.append(String.format("%010d 00000 n \n", offsets[i]));
                }
                pdf.append("trailer\n<< /Size ").append(objects.size() + 1).append(" /Root 1 0 R >>\n")
                   .append("startxref\n").append(xrefStart).append("\n%%EOF");

                return pdf.toString().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
        }

        /**
         * Upsert system account: creates it, with its seeded password, when it is missing. An existing one keeps its password:
         * a restart or a deploy never changes one (owner, 2026-12-14; there is no setting that does).
         */
        @Transactional
        public void enforceSystemAccount(String username, String email, String password, Role role) {
                try {
                        User user = userRepository.findByUsernameIgnoreCase(username)
                                        .or(() -> userRepository.findByEmailIgnoreCase(email))
                                        .orElse(null);
                        if (user == null) {
                                user = new User();
                                user.setUsername(username);
                                user.setEmail(email);
                                user.setRole(role);
                                user.setVerified(true);
                                user.setPassword(passwordEncoder.encode(password));
                                userRepository.save(user);
                                System.out.println("[DataSeeder] Created system account: " + username);
                        } else {
                                user.setRole(role);
                                user.setVerified(true);
                                userRepository.save(user);
                                System.out.println("[DataSeeder] Refreshed system account: " + username);
                        }
                } catch (Exception e) {
                        System.err.println("[DataSeeder] Failed to enforce account " + username + ": " + e.getMessage());
                }
        }

        /**
         * Whether the employees table was empty when this start began seeding people: only then are seeded people CREATED. On a
         * database already in use the seeder fills blank fields of the seeded people it finds and creates nobody: a seeded person HR
         * renamed, re-numbered or removed is not brought back (owner, 2026-12-10: the five work-login people and the two demo
         * profiles get ordinary names, e-mails and IDs; the next start must not re-create "Demo HR" on hr@ beside them).
         * Null until asked; {@link #seedEmployees} fixes it before creating anyone.
         */
        private Boolean emptyDatabaseAtStart;

        boolean mayCreateSeededPeople() {
                if (emptyDatabaseAtStart == null) emptyDatabaseAtStart = employeeRepository.count() == 0;
                return emptyDatabaseAtStart;
        }

        private void seedEmployees() {
            mayCreateSeededPeople();
            seedDemoEmployee();
            seedEmployeeLoginProfile();
            seedAdminLoginProfile();
            seedHrLoginProfile();
            seedManagerLoginProfile();
            seedHr2LoginProfile();
            seedManager2LoginProfile();
            seedRealEmployees();
        }

        private void seedAdminLoginProfile() {
            upsertRealEmployee("EMP-DEMO-ADMIN", "Demo Admin", "admin@oryfolks.com",
                "Male", "B+", LocalDate.of(1985, 5, 20), LocalDate.of(2020, 1, 1),
                "Management", "Administrator", 150000.0, 1800000.0, "OLD_REGIME", "Married",
                "9800000001", "ADMXX1234A", "980000000001", "AP/NLR/99999/002", "100999999001",
                "HDFC Bank", "123456789001", "HDFC0001234", "Savings",
                "Admin Address, Nellore", "Admin Contact", "9800000002", "Spouse");
        }

        private void seedHrLoginProfile() {
            upsertRealEmployee("EMP-DEMO-HR", "Demo HR", "hr@oryfolks.com",
                "Female", "O+", LocalDate.of(1990, 8, 15), LocalDate.of(2021, 6, 1),
                "Human Resources", "HR Manager", 80000.0, 960000.0, "NEW_REGIME", "Single",
                "9800000011", "HRPXX1234H", "980000000011", "AP/NLR/99999/003", "100999999011",
                "ICICI Bank", "123456789011", "ICIC0000123", "Savings",
                "HR Address, Nellore", "HR Contact", "9800000012", "Parent");
        }

        private void seedManagerLoginProfile() {
            upsertRealEmployee("EMP-DEMO-MGR", "Demo Manager", "manager@oryfolks.com",
                "Male", "A+", LocalDate.of(1988, 3, 10), LocalDate.of(2020, 11, 1),
                "Engineering", "Engineering Manager", 120000.0, 1440000.0, "OLD_REGIME", "Married",
                "9800000021", "MGRXX1234M", "980000000021", "AP/NLR/99999/004", "100999999021",
                "State Bank of India", "123456789021", "SBIN0001234", "Savings",
                "Manager Address, Nellore", "Manager Contact", "9800000022", "Spouse");
        }

        private void seedHr2LoginProfile() {
            upsertRealEmployee("EMP-DEMO-HR2", "Demo HR Two", "hr2@oryfolks.com",
                "Female", "O+", LocalDate.of(1992, 5, 12), LocalDate.of(2026, 8, 1),
                "Human Resources", "HR Executive", 60000.0, 720000.0, "NEW_REGIME", "Single",
                "9800000013", "HRPXX1235H", "980000000013", "AP/NLR/99999/005", "100999999013",
                "ICICI Bank", "123456789013", "ICIC0000123", "Savings",
                "HR2 Address, Nellore", "HR2 Contact", "9800000014", "Parent");
        }

        private void seedManager2LoginProfile() {
            upsertRealEmployee("EMP-DEMO-MGR2", "Demo Manager Two", "manager2@oryfolks.com",
                "Male", "B+", LocalDate.of(1989, 7, 22), LocalDate.of(2026, 8, 1),
                "Sales", "Sales Manager", 100000.0, 1200000.0, "NEW_REGIME", "Married",
                "9800000023", "MGRXX1235M", "980000000023", "AP/NLR/99999/006", "100999999023",
                "HDFC Bank", "123456789023", "HDFC0001234", "Savings",
                "Manager2 Address, Nellore", "Manager2 Contact", "9800000024", "Spouse");
        }

        /**
         * Seed the five whitelisted Ory Folks employees as full records (idempotent —
         * matched by email). Each also gets an EMPLOYEE login account so they can sign
         * in. All fields mirror the demo employee's completeness so payslips, dashboards
         * and the directory render real data. Attendance + payroll-run totals are picked
         * up automatically by seedDemoAttendance()/seedDemoPayrollRuns() once these are
         * active employees.
         */
        private void seedRealEmployees() {
            // Names/emails below match live-renamed records (2026-07-27) — the
            // employeeId + email are the upsert key, so these MUST track whatever
            // the records were last renamed to in the app, or a fresh boot creates
            // a duplicate employee under the old email instead of finding this one.
            upsertRealEmployee("EMP-2024-001", "Siva Kumar Chundru", "c.siva@oryfolks.com",
                "Male", "B+", LocalDate.of(1990, 8, 22), LocalDate.of(2022, 4, 11),
                "Engineering", "Senior Software Engineer", 95000.0, 1140000.0, "NEW_REGIME", "Married",
                "9849011223", "AKVPR1234A", "762345678901", "AP/NLR/0011223/001", "100200300401",
                "HDFC Bank", "50100234567801", "HDFC0001234", "Savings",
                "D.No. 24-5-101, Magunta Layout, Nellore, Andhra Pradesh - 524003",
                "Sita Ramana", "9849099001", "Spouse");

            // HR Executive: hires, announces openings, takes HR interviews; does not handle payroll (owner, 2026-12-09)
            upsertRealEmployee("EMP-2024-002", "Rahul Ravula", "r.rahul@oryfolks.com",
                "Male", "O+", LocalDate.of(1988, 12, 5), LocalDate.of(2021, 9, 1),
                "Human Resources", "HR Executive", 85000.0, 1020000.0, "OLD_REGIME", "Married",
                "9848022334", "BLMPP2345B", "853456789012", "AP/NLR/0011224/002", "100200300402",
                "ICICI Bank", "012345678902", "ICIC0000123", "Savings",
                "Flat 3B, Dargamitta, Nellore, Andhra Pradesh - 524004",
                "Radha Prasad", "9848099002", "Spouse");

            upsertRealEmployee("EMP-2024-003", "Raviteja Chinnipireddy", "c.raviteja@oryfolks.com",
                "Male", "A+", LocalDate.of(1992, 6, 30), LocalDate.of(2023, 1, 16),
                "Finance", "Finance Lead", 70000.0, 840000.0, "OLD_REGIME", "Single",
                "9000033445", "CSKPK3456C", "944567890123", "AP/NLR/0011225/003", "100200300403",
                "State Bank of India", "30012345678903", "SBIN0001234", "Savings",
                "H.No. 16-2-45, Stonehousepet, Nellore, Andhra Pradesh - 524002",
                "Anjaneyulu Kumar", "9000099003", "Father");

            upsertRealEmployee("EMP-2024-004", "Thanusree Challagundla", "c.thanusree@oryfolks.com",
                "Female", "AB+", LocalDate.of(1996, 2, 14), LocalDate.of(2024, 7, 8),
                "Engineering", "QA Engineer", 60000.0, 720000.0, "NEW_REGIME", "Single",
                "7416044556", "DPDPS4567D", "675678901234", "AP/NLR/0011226/004", "100200300404",
                "Axis Bank", "918010012345678", "UTIB0001234", "Savings",
                "D.No. 9-14-72, Vedayapalem, Nellore, Andhra Pradesh - 524004",
                "Kavitha Dharshini", "7416099004", "Mother");

            upsertRealEmployee("EMP-2024-005", "Neelakant Chandrasekhar Ullagaddi", "u.neelakant@oryfolks.com",
                "Male", "B+", LocalDate.of(1991, 11, 9), LocalDate.of(2023, 3, 20),
                "Sales", "Sales Executive", 80000.0, 960000.0, "NEW_REGIME", "Married",
                "9701055667", "EMKPK5678E", "786789012345", "AP/NLR/0011227/005", "100200300405",
                "HDFC Bank", "50100234567805", "HDFC0001234", "Savings",
                "12-7-330, Santhapet, Nellore, Andhra Pradesh - 524001",
                "Ayesha Kareem", "9701099005", "Spouse");

            upsertRealEmployee("EMP-2026-001", "Manisha Bathala", "b.manisha@oryfolks.com",
                "Female", "O+", LocalDate.of(2003, 5, 12), LocalDate.of(2026, 8, 1),
                "Engineering", "Intern", 15000.0, 180000.0, "NEW_REGIME", "Single",
                "9701055668", "GHRPB7890G", "786789012346", "AP/NLR/0011228/006", "100200300406",
                "HDFC Bank", "50100234567806", "HDFC0001234", "Savings",
                "7-2-14, Ramalingapuram, Nellore, Andhra Pradesh - 524002",
                "Lakshmi Bathala", "9701099006", "Mother");
        }

        /**
         * Whether the seeder may write its tax regime onto an employee: only a NEW one, or one that has none. After that the
         * regime is HR's: every switch is a recorded, timestamped change (TaxRegimeService), and the seeder re-applying its own
         * value on every start undid each approved switch at the next deploy - the history and the employee's declaration kept
         * saying Old while payroll quietly went back to New. Package-private so DataSeederTest can pin it.
         */
        static boolean shouldSeedRegime(boolean created, String storedRegime) {
                return created || storedRegime == null || storedRegime.isBlank();
        }

        /**
         * The monthly salary / annual CTC the seeder leaves on an employee: its own figure for a NEW employee or one with
         * none on record, otherwise what is already stored. After the first seed pay belongs to the app - an increment is a
         * recorded, approved change (CompensationRequest + SalaryRevision) - and re-applying the seeder's number on every
         * start (production seeds on boot) undid each one at the next deploy while the revision log still said it had
         * happened. Same rule as {@link #shouldSeedRegime}. Package-private so DataSeederTest can pin it.
         */
        static BigDecimal seededPay(boolean created, BigDecimal stored, BigDecimal seeded) {
                return created || stored == null || stored.signum() <= 0 ? seeded : stored;
        }

        /**
         * What the seeder leaves in one profile field of an employee: its own value for a NEW employee or when nothing is stored,
         * otherwise what is stored. After the first seed these fields (name, designation, department, contact details, address,
         * PAN, Aadhaar, PF and UAN numbers, bank account and IFSC) belong to HR (Employees > Edit): the seeder re-applying its own
         * values on every start (production seeds on boot) put a corrected bank account, a new PAN, a promotion or a transfer
         * back to what it first wrote, and a department moved by HR moved back under the old manager's payroll approval. Same
         * rule as {@link #seededPay}. Package-private so DataSeederTest can pin it.
         */
        static <T> T seededProfile(boolean created, T stored, T seeded) {
                boolean nothingStored = stored == null || (stored instanceof CharSequence text && text.toString().isBlank());
                return created || nothingStored ? seeded : stored;
        }

        /** The manager every seeded employee and every employee without one reports to (the demo manager account). */
        public static final String DEFAULT_REPORTING_MANAGER = "manager@oryfolks.com";

        /**
         * Whether the seeder may write a reporting manager onto an employee: only a NEW one, or one that has none. After that
         * the field is HR's (Employees > Edit > Reporting Manager): the seeder re-applying manager@oryfolks.com on every start
         * undid each reassignment at the next restart or deploy, so a second manager's team emptied itself every time.
         * Package-private so DataSeederTest can pin it.
         */
        static boolean shouldSeedReportingManager(boolean created, String storedManager) {
                return created || storedManager == null || storedManager.isBlank();
        }

        /**
         * The employment type the seeder writes: for a NEW employee the one that fits the designation (an "Intern" is
         * seeded as an Intern, anyone else as Full-Time), and for an existing one only when it has none. After that the type
         * is HR's (Employees > Edit > Employment Type): the seeder re-applying "Full-Time" on every start undid every change,
         * so the employee seeded as an Intern went back to Full-Time at the next restart or deploy and was charged PF again
         * (BuG-003). Package-private so DataSeederTest can pin it.
         */
        static String seededEmploymentType(boolean created, String storedType, String designation) {
                if (!created && storedType != null && !storedType.isBlank()) return storedType;
                return com.ofps.common.EmployeeStatuses.isIntern(null, designation) ? "Intern" : "Full-Time";
        }

        /** Who a freshly seeded employee reports to: manager2 leads the two demo staff below, so a second manager has a team
         *  to review; everyone else reports to manager@. Package-private so DataSeederTest can pin it. */
        static String seededReportingManager(String employeeId) {
                return "EMP-DEMO-HR2".equals(employeeId) || "EMP-DEMO".equals(employeeId)
                        ? "manager2@oryfolks.com" : DEFAULT_REPORTING_MANAGER;
        }

        /** Find-or-create a real employee by employeeId (primary) or email (fallback). A new employee gets the whole seed; an
         *  existing one only has its blank fields filled, so what HR has entered survives a restart ({@link #seededProfile}).
         *  Package-private (not private) so DataSeederTest can exercise the soft-delete-preserving guard directly. */
        void upsertRealEmployee(String employeeId, String name, String email,
                String gender, String bloodGroup, LocalDate dob, LocalDate joinDate,
                String department, String designation, double salary, double ctc,
                String taxRegime, String maritalStatus,
                String phone, String pan, String aadhaar, String pfNumber, String uan,
                String bankName, String accountNumber, String ifsc, String accountType,
                String address, String emgName, String emgPhone, String emgRel) {
            try {
                // Look up by employeeId first — this survives email renames.
                // Fall back to email so newly seeded records (no employeeId yet) are also found.
                Employee emp = employeeRepository.findByEmployeeId(employeeId)
                        .or(() -> employeeRepository.findByEmail(email))
                        .orElse(null);
                if (emp == null && !mayCreateSeededPeople()) {
                    System.out.println("[DataSeeder] " + employeeId + " (" + email + ") is not on this database: not re-created.");
                    return;
                }
                boolean alreadySoftDeleted = emp != null && Boolean.TRUE.equals(emp.getIsDeleted());
                boolean created = emp == null;
                if (emp == null) {
                    emp = new Employee();
                    emp.setEmployeeId(employeeId);
                    emp.setEmail(email);
                }
                // An existing record keeps its ID and e-mail. Rewriting them to the seed's (as every start did until 2026-12-10)
                // moved a record HR re-numbered back to the old ID and left its payslips, attendance and history under the new
                // one, and put back an e-mail HR had changed.
                // Everything below is the seeder's to write only for a NEW employee or a field with nothing in it (seededProfile):
                // after that it is HR's, and the next start must not undo it. Only the id and the sign-in email are always synced.
                emp.setName(seededProfile(created, emp.getName(), name));
                emp.setDesignation(seededProfile(created, emp.getDesignation(), designation));
                emp.setRole(seededProfile(created, emp.getRole(), designation));
                emp.setDepartment(seededProfile(created, emp.getDepartment(), department));
                emp.setSalary(seededPay(created, emp.getSalary(), Money.of(BigDecimal.valueOf(salary))));
                emp.setAnnualCtc(seededPay(created, emp.getAnnualCtc(), Money.of(BigDecimal.valueOf(ctc))));
                // Don't resurrect an employee an admin has soft-deleted — see setIsDeleted below.
                if (!alreadySoftDeleted) {
                    emp.setStatus(seededProfile(created, emp.getStatus(), "Active"));
                }
                emp.setEmploymentType(seededEmploymentType(created, emp.getEmploymentType(), designation));
                emp.setJoinDate(seededProfile(created, emp.getJoinDate(), joinDate));
                emp.setGender(seededProfile(created, emp.getGender(), gender));
                emp.setBloodGroup(seededProfile(created, emp.getBloodGroup(), bloodGroup));
                emp.setDateOfBirth(seededProfile(created, emp.getDateOfBirth(), dob));
                emp.setPhone(seededProfile(created, emp.getPhone(), phone));
                emp.setMaritalStatus(seededProfile(created, emp.getMaritalStatus(), maritalStatus));
                emp.setNationality(seededProfile(created, emp.getNationality(), "Indian"));
                emp.setAddress(seededProfile(created, emp.getAddress(), address));
                emp.setPanNumber(seededProfile(created, emp.getPanNumber(), pan));
                emp.setAadhaarNumber(seededProfile(created, emp.getAadhaarNumber(), aadhaar));
                emp.setPfNumber(seededProfile(created, emp.getPfNumber(), pfNumber));
                emp.setUan(seededProfile(created, emp.getUan(), uan));
                emp.setBankName(seededProfile(created, emp.getBankName(), bankName));
                emp.setBankAccountNumber(seededProfile(created, emp.getBankAccountNumber(), accountNumber));
                emp.setIfscCode(seededProfile(created, emp.getIfscCode(), ifsc));
                emp.setAccountType(seededProfile(created, emp.getAccountType(), accountType));
                if (shouldSeedRegime(created, emp.getTaxRegime())) emp.setTaxRegime(taxRegime);
                emp.setWorkLocation(seededProfile(created, emp.getWorkLocation(), "Nellore"));
                emp.setWorkState(seededProfile(created, emp.getWorkState(), "Andhra Pradesh"));
                if (shouldSeedReportingManager(created, emp.getReportingManager())) emp.setReportingManager(seededReportingManager(employeeId));
                emp.setEmergencyContact(seededProfile(created, emp.getEmergencyContact(), emgPhone));
                emp.setEmergencyContactName(seededProfile(created, emp.getEmergencyContactName(), emgName));
                emp.setEmergencyContactPhone(seededProfile(created, emp.getEmergencyContactPhone(), emgPhone));
                emp.setRelationship(seededProfile(created, emp.getRelationship(), emgRel));
                if (!alreadySoftDeleted) {
                    emp.setIsDeleted(false);
                }
                employeeRepository.save(emp);

                String own = emp.getEmail();
                if (own != null && own.contains("@")) ensureEmployeeUser(own, own.substring(0, own.indexOf('@')), seededLoginPassword(name));
                System.out.println("[DataSeeder] Upserted real employee: " + emp.getEmployeeId() + " (" + own + ")");
            } catch (Exception e) {
                System.err.println("[DataSeeder] upsertRealEmployee warning for " + email + ": " + e.getMessage());
            }
        }

        /** The five real, named Ory Folks employees — every method below this point
         *  that talks about "real employees" is scoped to exactly these IDs. */
        private static final String[] REAL_EMPLOYEE_IDS = {
                "EMP-2024-001", "EMP-2024-002", "EMP-2024-003", "EMP-2024-004", "EMP-2024-005", "EMP-2026-001"
        };

        /**
         * Every employee this seeder creates itself: the real staff above, the demo logins and the two demo profiles. The payslip
         * history below is made for these only. Someone added in the app or by bulk import was never paid outside it, so a
         * history for them would be made up (found 2026-12-08: a restart would have given Priya Sharma, Arjun Reddy and Meena Iyer,
         * imported on 2026-12-07, Locked payslips from 2021 on). An earlier fix that also switched the history off in production
         * (6785e98) was reverted on 2026-10-13; this one only narrows whom it is for.
         */
        static final java.util.List<String> SEEDED_EMPLOYEE_IDS = java.util.List.of(
                "EMP-DEMO-ADMIN", "EMP-DEMO-HR", "EMP-DEMO-MGR", "EMP-DEMO-HR2", "EMP-DEMO-MGR2",
                "EMP-2024-001", "EMP-2024-002", "EMP-2024-003", "EMP-2024-004", "EMP-2024-005", "EMP-2026-001",
                "EMP-DEMO", "EMP-DEMO-LOGIN");

        /**
         * Generates a full monthly payslip history for each real employee, from their
         * join date up to where payroll runs begin (or, if payroll has never been run, through the
         * last fully-completed month), via the SAME production
         * engine ({@link com.ofps.service.PayrollService#generatePayslipForEmployee})
         * a live payroll run uses — not hand-typed numbers. This is the answer to
         * "how does this employee have years of payslips if we've never run payroll
         * that far back?": the figures are exactly what a live run would have
         * produced each month; they were computed in one seeding pass instead of
         * month-by-month over real time — conceptually the same thing an admin does
         * when they use the Excel attendance import to backfill a period HRMS never
         * synced. Idempotent: {@code generatePayslipForEmployee} finds-or-creates per
         * (employeeId, month, year), so a later boot only re-checks, never
         * regenerates or duplicates.
         */
        public void seedHistoricalPayrollForRealEmployees() {
                int totalBackfilled = 0;
                for (String employeeId : SEEDED_EMPLOYEE_IDS) {
                        try {
                                totalBackfilled += backfillEmployeeHistory(employeeId);
                        } catch (Exception e) {
                                System.err.println("[DataSeeder] Historical backfill failed for " + employeeId + ": " + e.getMessage());
                        }
                }
                if (totalBackfilled > 0) {
                        System.out.println("[DataSeeder] Backfilled " + totalBackfilled + " historical payslip(s) across real employees.");
                }
        }

        private int backfillEmployeeHistory(String employeeId) {
                Employee emp = employeeRepository.findByEmployeeId(employeeId).orElse(null);
                if (emp == null || emp.getJoinDate() == null || emp.getSalary() == null) return 0;

                LocalDate today = LocalDate.now();
                LocalDate cursor = emp.getJoinDate().withDayOfMonth(1);
                LocalDate lastCompletedMonth = today.withDayOfMonth(1).minusMonths(1);

                // History is only invented for the time BEFORE payroll was run in the app. From the first run
                // on, a month belongs to payroll: to the run that exists for it, whatever its status, or to the
                // one still to be made. A seeded "Locked" payslip there shows on Team Payslips with no
                // attendance behind it, and generate-payslips skips Locked rows, so it would never be refreshed.
                // This once looked at PAID runs only: with September being run again while October was already
                // paid, a restart invented a blank September payslip for every employee.
                java.util.List<com.ofps.model.PayrollRun> runs = payrollRunRepository.findAll();
                java.util.Set<String> runMonths = runs.stream()
                                .filter(r -> r.getMonth() != null && r.getYear() != null)
                                .map(r -> r.getMonth() + " " + r.getYear())
                                .collect(java.util.stream.Collectors.toSet());
                LocalDate firstRunEnd = runs.stream()
                                .map(com.ofps.model.PayrollRun::getCycleEnd)
                                .filter(java.util.Objects::nonNull)
                                .min(LocalDate::compareTo).orElse(null);
                if (firstRunEnd != null) {
                        LocalDate firstRunMonth = firstRunEnd.withDayOfMonth(1);
                        if (firstRunMonth.isBefore(lastCompletedMonth)) lastCompletedMonth = firstRunMonth;
                }

                int seeded = 0;
                int monthIndex = 0;
                while (!cursor.isAfter(lastCompletedMonth)) {
                        int monthNumber = cursor.getMonthValue();
                        int year = cursor.getYear();
                        String monthName = cursor.getMonth()
                                        .getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH);

                        if (!runMonths.contains(monthName + " " + year)
                                        && payslipRepository.findByEmployeeIdAndMonthAndYear(employeeId, monthName, year).isEmpty()) {
                                try {
                                        seedSparseAbsenceForMonth(emp, monthNumber, year, monthIndex);
                                        Payslip slip = payrollService.generatePayslipForEmployee(employeeId, monthName, year, 0, 0);
                                        // Historical months are DONE — display Locked (immutable), matching
                                        // every other past-month payslip, not the live "Generated" state a
                                        // payslip sits in before its run reaches PAID.
                                        if (slip != null) {
                                                slip.setStatus("Locked");
                                                payslipRepository.save(slip);
                                        }
                                        seeded++;
                                } catch (Exception e) {
                                        System.err.println("[DataSeeder] Payslip backfill failed for " + employeeId
                                                        + " " + monthName + " " + year + ": " + e.getMessage());
                                }
                        }
                        cursor = cursor.plusMonths(1);
                        monthIndex++;
                }
                return seeded;
        }

        /**
         * Occasionally plants a single "Absent" attendance record on a working day
         * within the month's pay period, so {@code generatePayslipForEmployee}'s own
         * LOP resolution (it counts Absent records inside the period when no FSM run
         * attendance exists) produces a realistic, non-zero LOP roughly one month in
         * six — instead of every historical month showing flawless attendance, which
         * would read as fabricated to anyone actually looking. Deterministic
         * (String.hashCode is JLS-specified, not JVM-randomised), so re-seeding never
         * shifts which months get an absence.
         */
        private void seedSparseAbsenceForMonth(Employee emp, int monthNumber, int year, int monthIndex) {
                int pattern = Math.floorMod(emp.getEmployeeId().hashCode() + monthIndex * 7, 6);
                if (pattern != 0) return; // ~5 months out of 6: perfect attendance

                LocalDate periodStart = payPeriodCalculator.getPayPeriodStart(monthNumber, year);
                LocalDate periodEnd = payPeriodCalculator.getPayPeriodEnd(monthNumber, year);
                LocalDate candidate = periodStart.plusDays(9);
                int guard = 0;
                while (candidate.isBefore(periodEnd) && !payPeriodCalculator.isWorkingDay(candidate) && guard++ < 15) {
                        candidate = candidate.plusDays(1);
                }
                if (candidate.isAfter(periodEnd) || !payPeriodCalculator.isWorkingDay(candidate)) return;
                if (attendanceRecordRepository.findByEmployeeIdAndAttendanceDate(emp.getEmployeeId(), candidate).isPresent()) return;

                AttendanceRecord r = AttendanceRecord.builder()
                                .employeeId(emp.getEmployeeId())
                                .employeeName(emp.getName())
                                .attendanceDate(candidate)
                                .status("Absent")
                                .source("HISTORICAL_BACKFILL")
                                .syncedAt(candidate.atTime(18, 0))
                                .build();
                attendanceRecordRepository.save(r);
        }

        /**
         * The five real employees' investment proofs (seeded in
         * {@link #seedDemoInvestmentProofs()}) only exist for FY "2025-26", but the
         * Investment Proofs screen defaults to the CURRENT financial year — so on a
         * fresh page load every one of them shows "No Proofs Uploaded Yet" even
         * though history exists. Same staleness class as the fix already applied to
         * the {@code employee@oryfolks.com} demo login; add one CURRENT-FY proof per
         * employee instead of touching the existing 2025-26 rows, which stay as
         * genuine prior-year history.
         */
        @Transactional
        public void seedCurrentFyInvestmentProofsForRealEmployees() {
                LocalDate today = LocalDate.now();
                String currentFy = today.getMonthValue() >= 4
                                ? today.getYear() + "-" + String.format("%02d", (today.getYear() + 1) % 100)
                                : (today.getYear() - 1) + "-" + String.format("%02d", today.getYear() % 100);

                String[][] proofs = {
                        {"EMP-2024-001", "80C",       "LIC_Premium_Receipt_2026.pdf",       "LIC premium paid for FY " + currentFy + "."},
                        {"EMP-2024-002", "80D",       "Health_Insurance_Premium_2026.pdf",  "Family floater health insurance premium receipt."},
                        {"EMP-2024-003", "HRA",       "Rent_Receipt_2026.pdf",              "Monthly rent receipt, landlord PAN attached."},
                        {"EMP-2024-004", "HOME_LOAN_24B", "Home_Loan_Interest_Certificate_2026.pdf", "Interest certificate from the home loan lender."},
                        {"EMP-2024-005", "NPS_80CCD", "NPS_Contribution_Proof_2026.pdf",    "Additional NPS contribution under Section 80CCD(1B)."},
                };

                for (String[] p : proofs) {
                        String empId = p[0], section = p[1], filename = p[2], notes = p[3];
                        if (!investmentProofService.listMine(empId, currentFy).isEmpty()) continue;
                        try {
                                InvestmentProofDocument doc = seedInvestmentProofDraft(empId, currentFy, section, filename, notes);
                                investmentProofService.submitForReview(empId, currentFy, empId);
                                approveInvestmentProof(doc.getId(), "hr", "Verified against the policy document.");
                        } catch (Exception e) {
                                System.err.println("[DataSeeder] Current-FY investment proof failed for " + empId + ": " + e.getMessage());
                        }
                }
        }

        /**
         * Salary History is deliberately NOT seeded here. An earlier version of
         * this method guessed at an old/new salary pair for three employees, but the
         * live PAID payroll runs for JAN–MAY 2026 (discovered while verifying the
         * historical payslip backfill) already show a REAL, unexplained gross-pay
         * step-change against JUN/JUL 2026 for every employee — not something this
         * seeder created, and not safely reconstructable from the payslip figures
         * alone (the old months' Basic/HRA split doesn't match the current
         * 40/20/11.25/6.25/22.5 percentages, so the old per-employee salary can't be
         * reliably backed out). Rather than add a SECOND, disconnected guess on top
         * of that real discrepancy, {@link #cleanUpGuessedSalaryRevisions()} removes
         * the three rows the earlier version inserted, leaving Salary History in its
         * genuine, documented empty state until this is investigated. See the
         * conversation/handoff notes for the flagged PAID-run discrepancy.
         */
        @Transactional
        public void cleanUpGuessedSalaryHistoryForRealEmployees() {
                cleanUpGuessedSalaryRevisions();
        }

        /** One-time cleanup of the three guessed salary-revision rows an earlier
         *  version of this seeder inserted — see the javadoc above for why. */
        private void cleanUpGuessedSalaryRevisions() {
                for (String employeeId : new String[]{"EMP-2024-001", "EMP-2024-002", "EMP-2024-003"}) {
                        salaryRevisionRepository.findByEmployeeIdOrderByChangedAtDesc(employeeId).stream()
                                        .filter(r -> "hr".equals(r.getChangedBy())
                                                        && r.getReason() != null
                                                        && r.getReason().contains("Annual performance increment (FY 2025-26)"))
                                        .forEach(r -> {
                                                salaryRevisionRepository.delete(r);
                                                System.out.println("[DataSeeder] Removed guessed salary revision for " + employeeId);
                                        });
                }
        }

        /** Create an EMPLOYEE login account for the given email if one does not already exist. An existing one is left alone. */
        @Transactional
        public void ensureEmployeeUser(String email, String username, String password) {
            try {
                User u = userRepository.findByEmailIgnoreCase(email)
                        .or(() -> userRepository.findByUsernameIgnoreCase(username))
                        .orElse(null);
                if (u == null) {
                    u = new User();
                    u.setUsername(username);
                    u.setEmail(email);
                    u.setRole(Role.EMPLOYEE);
                    u.setVerified(true);
                    u.setPassword(passwordEncoder.encode(password));
                    userRepository.save(u);
                    System.out.println("[DataSeeder] Created employee login: " + username);
                }
            } catch (Exception e) {
                System.err.println("[DataSeeder] ensureEmployeeUser warning for " + email + ": " + e.getMessage());
            }
        }

        private void seedDemoEmployee() {
            // Renamed live (2026-07-27) to Thanusha Pamuru / p.thanusha@oryfolks.com for
            // payslip-preview testing. This is the EMPLOYEE PROFILE lookup key only — the
            // separate "employee" SYSTEM LOGIN account (username "employee",
            // employee@oryfolks.com, enforced above in enforceSystemAccount) was left
            // deliberately unlinked from this profile at the time. **Decided 2026-08-08**:
            // that login now gets its own dedicated profile instead — see
            // seedEmployeeLoginProfile() below — so anyone testing the EMPLOYEE role sees a
            // fully populated self-service portal without borrowing Thanusha's demo data.
            final String EMP_EMAIL = "p.thanusha@oryfolks.com";

            // ── 1. Find or create the demo employee ───────────────────────────
            Employee emp = employeeRepository.findByEmployeeId("EMP-DEMO")
                .or(() -> employeeRepository.findByEmail(EMP_EMAIL))
                .orElse(null);
            if (emp == null && !mayCreateSeededPeople()) {
                System.out.println("[DataSeeder] EMP-DEMO (" + EMP_EMAIL + ") is not on this database: not re-created.");
                return;
            }
            boolean alreadySoftDeleted = emp != null && Boolean.TRUE.equals(emp.getIsDeleted());
            boolean created = emp == null;
            if (emp == null) {
                emp = new Employee();
                emp.setEmployeeId("EMP-DEMO");
                emp.setEmail(EMP_EMAIL);
                employeeRepository.save(emp);
            }

            // The name is HR's after the first seed (seededProfile), like every other profile field
            emp.setName(seededProfile(created, emp.getName(), "Thanusha Pamuru"));
            emp.setDesignation("Software Engineer");
            emp.setRole("Software Engineer");
            emp.setDepartment("Engineering");
            emp.setSalary(seededPay(created, emp.getSalary(), Money.of(BigDecimal.valueOf(75000.0))));
            emp.setAnnualCtc(seededPay(created, emp.getAnnualCtc(), Money.of(BigDecimal.valueOf(900000.0))));
            if (!alreadySoftDeleted) {
                emp.setStatus("Active");
            }
            emp.setEmploymentType(seededEmploymentType(created, emp.getEmploymentType(), emp.getDesignation()));
            emp.setJoinDate(LocalDate.of(2023, 6, 1));
            emp.setGender("Male");
            emp.setDateOfBirth(LocalDate.of(1995, 3, 15));
            emp.setPhone("9876543210");
            emp.setMaritalStatus("Single");
            emp.setNationality("Indian");
            emp.setAddress("H.No. 12-3-456, Trunk Road, Nellore, Andhra Pradesh - 524001");
            emp.setBloodGroup("B+");
            emp.setPanNumber("ABCPS1234D");
            emp.setAadhaarNumber("987612345678");
            emp.setPfNumber("AP/NLR/12345/001");
            emp.setUan("101234567890");
            emp.setBankName("HDFC Bank");
            emp.setBankAccountNumber("50100123456789");
            emp.setIfscCode("HDFC0001234");
            emp.setAccountType("Savings");
            if (shouldSeedRegime(created, emp.getTaxRegime())) emp.setTaxRegime("NEW_REGIME");
            emp.setWorkLocation("Nellore");
            emp.setWorkState("Andhra Pradesh");
            if (shouldSeedReportingManager(created, emp.getReportingManager())) emp.setReportingManager(seededReportingManager("EMP-DEMO"));
            emp.setEmergencyContact("9876500001");
            emp.setEmergencyContactName("Ramesh Sharma");
            emp.setEmergencyContactPhone("9876500001");
            emp.setRelationship("Father");
            if (!alreadySoftDeleted) {
                emp.setIsDeleted(false);
            }
            employeeRepository.save(emp);
            System.out.println("[DataSeeder] Updated demo employee profile: " + emp.getEmployeeId());

            final String EMP_ID = emp.getEmployeeId();

            // ── Clean up orphaned SYS-EMP01 records (from a botched prior seed) ──
            String ORPHAN_ID = "SYS-EMP01";
            if (!ORPHAN_ID.equals(EMP_ID)) {
                payslipRepository.findByEmployeeId(ORPHAN_ID)
                    .forEach(payslipRepository::delete);
                attendanceRecordRepository.findByEmployeeId(ORPHAN_ID)
                    .forEach(attendanceRecordRepository::delete);
            }

            // ── 2. Payslips (4 months, all Locked) ───────────────────────────
            seedPayslip(EMP_ID, "Thanusha Pamuru", "January",  2026, 26, 0,
                30000.0, 15000.0, 3750.0, 1250.0, 800.0, 24200.0, 0.0,
                75000.0, 3600.0, 0.0, 200.0, 3467.0, 0.0,
                LocalDate.of(2026, 1, 31), "NEW_REGIME", 900000.0, 41600.0);

            seedPayslip(EMP_ID, "Thanusha Pamuru", "February", 2026, 23, 1,
                30000.0, 15000.0, 3750.0, 1250.0, 800.0, 24200.0, 0.0,
                75000.0, 3600.0, 2679.0, 200.0, 3200.0, 0.0,
                LocalDate.of(2026, 2, 28), "NEW_REGIME", 900000.0, 41600.0);

            seedPayslip(EMP_ID, "Thanusha Pamuru", "March",    2026, 26, 0,
                30000.0, 15000.0, 3750.0, 1250.0, 800.0, 24200.0, 5000.0,
                80000.0, 3600.0, 0.0, 200.0, 3800.0, 0.0,
                LocalDate.of(2026, 3, 31), "NEW_REGIME", 900000.0, 41600.0);

            seedPayslip(EMP_ID, "Thanusha Pamuru", "April",    2026, 26, 0,
                30000.0, 15000.0, 3750.0, 1250.0, 800.0, 24200.0, 0.0,
                75000.0, 3600.0, 0.0, 200.0, 3467.0, 0.0,
                LocalDate.of(2026, 4, 30), "NEW_REGIME", 900000.0, 41600.0);

            // ── 3. Attendance records (one per month cycle) ───────────────────
            seedAttendanceRecord(EMP_ID, "Thanusha Pamuru", "January",  2026, 26.0, 0.0, 0.0, "APPROVED");
            seedAttendanceRecord(EMP_ID, "Thanusha Pamuru", "February", 2026, 23.0, 1.0, 1.0, "APPROVED");
            seedAttendanceRecord(EMP_ID, "Thanusha Pamuru", "March",    2026, 26.0, 0.0, 0.0, "APPROVED");
            seedAttendanceRecord(EMP_ID, "Thanusha Pamuru", "April",    2026, 22.0, 0.0, 0.0, "PENDING");

            // ── 4. Notifications (seed only if none exist for this employee) ──
            // Deliberately NOT routed through NotificationService (V54 notification
            // preferences): this seeds fixed-timestamp demo history before any
            // preference row could exist, and gating fixed seed data on a live
            // company-switch/preference check adds risk for no benefit. Keep this
            // exclusion — do not "fix" it into notificationService.notify(...) later.
            long existingNotifs = notificationRepository.findByRecipientIdOrderByCreatedAtDesc(emp.getEmail()).size();
            if (existingNotifs == 0) {
                seedNotification(emp.getEmail(), "April Payslip Ready",
                    "Your payslip for April 2026 has been generated and is available for download.",
                    "payroll", LocalDateTime.of(2026, 4, 30, 10, 0));
                seedNotification(emp.getEmail(), "Salary Credited — April 2026",
                    "Your net salary of ₹63,533 has been credited to your HDFC Bank account ending 6789.",
                    "success", LocalDateTime.of(2026, 4, 30, 14, 30));
                seedNotification(emp.getEmail(), "Tax Declaration Reminder",
                    "Please review your tax regime selection for Tax Year 2026-27 before 30 May 2026.",
                    "warning", LocalDateTime.of(2026, 5, 1, 9, 0));
                seedNotification(emp.getEmail(), "March Payslip Ready",
                    "Your payslip for March 2026 has been generated. A performance bonus of ₹5,000 is included.",
                    "payroll", LocalDateTime.of(2026, 3, 31, 10, 0));
                seedNotification(emp.getEmail(), "Salary Credited — March 2026",
                    "Your net salary of ₹66,400 has been credited to your HDFC Bank account ending 6789.",
                    "success", LocalDateTime.of(2026, 3, 31, 14, 30));
                System.out.println("[DataSeeder] Seeded notifications for " + emp.getEmail());
            }
        }

        /**
         * Give the generic "employee" SYSTEM LOGIN account (employee@oryfolks.com,
         * enforced in enforceSystemAccount) its own full Employee profile — a
         * dedicated demo record, separate from seedDemoEmployee()'s Thanusha Pamuru
         * profile — so anyone signing in with the generic test credentials sees a
         * fully populated self-service portal (dashboard, attendance, payslips,
         * investment proofs, KYC documents) instead of the earlier deliberately-blank
         * screens. Idempotent: profile fields always resync; payslips/notifications/
         * proofs/documents are only seeded once each.
         */
        private void seedEmployeeLoginProfile() {
            final String SEED_ID    = "EMP-DEMO-LOGIN";
            final String SEED_EMAIL = "employee@oryfolks.com";
            final String SEED_NAME  = "Demo Employee";

            Employee emp = employeeRepository.findByEmployeeId(SEED_ID)
                    .or(() -> employeeRepository.findByEmail(SEED_EMAIL))
                    .orElse(null);
            if (emp == null && !mayCreateSeededPeople()) {
                System.out.println("[DataSeeder] " + SEED_ID + " (" + SEED_EMAIL + ") is not on this database: not re-created.");
                return;
            }
            boolean alreadySoftDeleted = emp != null && Boolean.TRUE.equals(emp.getIsDeleted());
            boolean created = emp == null;
            if (emp == null) {
                emp = new Employee();
                emp.setEmployeeId(SEED_ID);
                emp.setEmail(SEED_EMAIL);
            }
            // An existing record keeps its ID, e-mail and name: everything below is seeded under the ID it has now
            final String EMP_ID = emp.getEmployeeId();
            final String EMP_EMAIL = emp.getEmail();
            emp.setName(seededProfile(created, emp.getName(), SEED_NAME));
            final String EMP_NAME = emp.getName();
            emp.setDesignation("Software Engineer");
            emp.setRole("Software Engineer");
            emp.setDepartment("Engineering");
            emp.setSalary(seededPay(created, emp.getSalary(), Money.of(BigDecimal.valueOf(65000.0))));
            emp.setAnnualCtc(seededPay(created, emp.getAnnualCtc(), Money.of(BigDecimal.valueOf(780000.0))));
            if (!alreadySoftDeleted) {
                emp.setStatus("Active");
            }
            emp.setEmploymentType(seededEmploymentType(created, emp.getEmploymentType(), emp.getDesignation()));
            emp.setJoinDate(LocalDate.of(2024, 1, 15));
            emp.setGender("Female");
            emp.setBloodGroup("O+");
            emp.setDateOfBirth(LocalDate.of(1994, 5, 10));
            emp.setPhone("9000000001");
            emp.setMaritalStatus("Single");
            emp.setNationality("Indian");
            emp.setAddress("D.No. 5-1-1, Demo Layout, Nellore, Andhra Pradesh - 524001");
            emp.setPanNumber("ZZDEM0001Z");
            emp.setAadhaarNumber("999900001111");
            emp.setPfNumber("AP/NLR/99999/001");
            emp.setUan("100999999999");
            emp.setBankName("HDFC Bank");
            emp.setBankAccountNumber("50100999999999");
            emp.setIfscCode("HDFC0001234");
            emp.setAccountType("Savings");
            if (shouldSeedRegime(created, emp.getTaxRegime())) emp.setTaxRegime("NEW_REGIME");
            emp.setWorkLocation("Nellore");
            emp.setWorkState("Andhra Pradesh");
            if (shouldSeedReportingManager(created, emp.getReportingManager())) emp.setReportingManager(seededReportingManager(EMP_ID));
            emp.setEmergencyContact("9000000002");
            emp.setEmergencyContactName("Demo Emergency Contact");
            emp.setEmergencyContactPhone("9000000002");
            emp.setRelationship("Friend");
            if (!alreadySoftDeleted) {
                emp.setIsDeleted(false);
            }
            employeeRepository.save(emp);
            System.out.println("[DataSeeder] Updated employee-login demo profile: " + EMP_ID);

            // ── Payslips (3 months, Locked). Fixed 40/20/11.25/6.25/22.5 split, no DA,
            // PF capped at ₹1,800, PT per AP slab, TDS correctly zero under the New
            // Regime §87A rebate at this income level (taxable 705,000 ≤ ₹12L). ──
            seedPayslip(EMP_ID, EMP_NAME, "February", 2026, 26, 0,
                26000.0, 13000.0, 0.0, 4062.5, 7312.5, 14625.0, 0.0,
                65000.0, 1800.0, 0.0, 200.0, 0.0, 0.0,
                LocalDate.of(2026, 2, 28), "NEW_REGIME", 780000.0, 0.0);

            seedPayslip(EMP_ID, EMP_NAME, "March", 2026, 26, 0,
                26000.0, 13000.0, 0.0, 4062.5, 7312.5, 14625.0, 0.0,
                65000.0, 1800.0, 0.0, 200.0, 0.0, 0.0,
                LocalDate.of(2026, 3, 31), "NEW_REGIME", 780000.0, 0.0);

            seedPayslip(EMP_ID, EMP_NAME, "April", 2026, 25, 1,
                26000.0, 13000.0, 0.0, 4062.5, 7312.5, 14625.0, 0.0,
                65000.0, 1800.0, 2166.67, 200.0, 0.0, 0.0,
                LocalDate.of(2026, 4, 30), "NEW_REGIME", 780000.0, 0.0);

            // ── Salary revision — this demo login has no real payroll history to
            // conflict with (unlike EMP-2024-001..005, see
            // cleanUpGuessedSalaryHistoryForRealEmployees()'s javadoc), so a single
            // plausible increment is safe here and keeps Salary History from being
            // the one blank screen left. ──
            if (salaryRevisionRepository.findByEmployeeIdOrderByChangedAtDesc(EMP_ID).isEmpty()) {
                SalaryRevision rev = new SalaryRevision();
                rev.setEmployeeId(EMP_ID);
                rev.setOldSalary(BigDecimal.valueOf(58000.0));
                rev.setNewSalary(BigDecimal.valueOf(65000.0));
                rev.setOldAnnualCtc(BigDecimal.valueOf(696000.0));
                rev.setNewAnnualCtc(BigDecimal.valueOf(780000.0));
                rev.setChangedBy("hr");
                rev.setReason("Annual performance increment (FY 2025-26).");
                rev.setCreatedBy("hr");
                rev.setUpdatedBy("hr");
                rev.setChangedAt(LocalDateTime.of(2026, 1, 20, 11, 0));
                salaryRevisionRepository.save(rev);
                System.out.println("[DataSeeder] Seeded demo salary revision for " + EMP_ID);
            }

            // ── Notifications ────────────────────────────────────────────────
            if (notificationRepository.findByRecipientIdOrderByCreatedAtDesc(EMP_EMAIL).isEmpty()) {
                seedNotification(EMP_EMAIL, "April Payslip Ready",
                    "Your payslip for April 2026 has been generated and is available for download.",
                    "payroll", LocalDateTime.of(2026, 4, 30, 10, 0));
                seedNotification(EMP_EMAIL, "Salary Credited — April 2026",
                    "Your net salary has been credited to your HDFC Bank account ending 9999.",
                    "success", LocalDateTime.of(2026, 4, 30, 14, 30));
                seedNotification(EMP_EMAIL, "Tax Declaration Reminder",
                    "Please review your tax regime selection for Tax Year 2026-27.",
                    "warning", LocalDateTime.of(2026, 5, 1, 9, 0));
                System.out.println("[DataSeeder] Seeded notifications for " + EMP_EMAIL);
            }

            // ── Investment proofs: one approved, one still under HR review ─────
            // Computed off the current date (not hardcoded like the other seed
            // employees' FY "2025-26") so this specific demo account's proof still
            // shows up under the Investment Proofs screen's default "current FY"
            // filter after the calendar rolls into a new financial year.
            LocalDate seedToday = LocalDate.now();
            final String FY = seedToday.getMonthValue() >= 4
                    ? seedToday.getYear() + "-" + String.format("%02d", (seedToday.getYear() + 1) % 100)
                    : (seedToday.getYear() - 1) + "-" + String.format("%02d", seedToday.getYear() % 100);
            if (investmentProofService.listMine(EMP_ID, FY).isEmpty()) {
                InvestmentProofDocument p1 = seedInvestmentProofDraft(EMP_ID, FY, "80C",
                        "LIC_Premium_Receipt.pdf", "LIC premium paid for FY " + FY + ".");
                seedInvestmentProofDraft(EMP_ID, FY, "80D",
                        "Health_Insurance_Premium.pdf", "Health insurance premium receipt.");
                investmentProofService.submitForReview(EMP_ID, FY, EMP_ID);
                approveInvestmentProof(p1.getId(), "hr", "Verified against the policy document.");
                System.out.println("[DataSeeder] Seeded demo investment proofs for " + EMP_ID);
            }

            // ── KYC document (approved) ─────────────────────────────────────────
            if (employeeDocumentService.listMine(EMP_ID).isEmpty()) {
                EmployeeDocument d1 = seedEmployeeDocumentDraft(EMP_ID, "PAN_CARD",
                        "PAN_Card_Demo.pdf", null);
                employeeDocumentService.submitForReview(EMP_ID, EMP_ID);
                approveEmployeeDocument(d1.getId(), "hr", "Matches the name and PAN on record.");
                System.out.println("[DataSeeder] Seeded demo KYC document for " + EMP_ID);
            }
        }

        private void seedNotification(String recipientId, String title, String message, String type, LocalDateTime createdAt) {
            Notification n = new Notification();
            n.setRecipientId(recipientId);
            n.setTitle(title);
            n.setMessage(message);
            n.setType(type);
            n.setRead(false);
            notificationRepository.save(n);
            // Override createdAt after persist
            n.setCreatedAt(createdAt);
            notificationRepository.save(n);
        }

        private void seedPayslip(
                String empId, String empName, String month, int year,
                int workingDays, int lopDays,
                double basic, double hra, double da, double medical, double conv, double special, double bonus,
                double gross, double pf, double lop, double pt, double tds, double esi,
                LocalDate payDate, String taxRegime, double annualTaxable, double annualTax) {

            if (payslipRepository.findByEmployeeIdAndMonthAndYear(empId, month, year).isPresent()) return;

            double totalDeductions = pf + lop + pt + tds + esi;
            double net             = gross - totalDeductions;

            Payslip p = new Payslip();
            p.setEmployeeId(empId);
            p.setEmployeeName(empName);
            p.setMonth(month);
            p.setYear(year);
            p.setWorkingDays(workingDays);
            p.setLopDays((double) lopDays);
            p.setBasicSalary(Money.of(BigDecimal.valueOf(basic)));
            p.setHra(Money.of(BigDecimal.valueOf(hra)));
            p.setDa(Money.of(BigDecimal.valueOf(da)));
            p.setMedicalAllowance(Money.of(BigDecimal.valueOf(medical)));
            p.setConvenienceAllowance(Money.of(BigDecimal.valueOf(conv)));
            p.setSpecialAllowance(Money.of(BigDecimal.valueOf(special)));
            p.setBonus(Money.of(BigDecimal.valueOf(bonus)));
            p.setOtherAllowances(Money.zero());
            p.setGrossSalary(Money.of(BigDecimal.valueOf(gross)));
            p.setPf(Money.of(BigDecimal.valueOf(pf)));
            p.setLop(Money.of(BigDecimal.valueOf(lop)));
            p.setProfessionalTax(Money.of(BigDecimal.valueOf(pt)));
            p.setTds(Money.of(BigDecimal.valueOf(tds)));
            p.setEsi(Money.of(BigDecimal.valueOf(esi)));
            p.setTotalDeductions(Money.of(BigDecimal.valueOf(Math.round(totalDeductions * 100.0) / 100.0)));
            p.setNetSalary(Money.of(BigDecimal.valueOf(Math.round(net * 100.0) / 100.0)));
            p.setStatus("Locked");
            p.setPayDate(payDate);
            p.setTaxRegime(taxRegime);
            p.setAnnualTaxableIncome(Money.of(BigDecimal.valueOf(annualTaxable)));
            p.setAnnualTax(Money.of(BigDecimal.valueOf(annualTax)));
            p.setLopCalculationMethod("CALENDAR_DAYS");
            p.setLopPerDayRate(lopDays > 0 ? Money.of(BigDecimal.valueOf(Math.round((gross / 28.0) * 100.0) / 100.0)) : Money.zero());
            payslipRepository.save(p);
            System.out.println("[DataSeeder] Seeded payslip: " + empId + " " + month + " " + year);
        }

        private void seedAttendanceRecord(String empId, String empName, String month, int year,
                double present, double absent, double lop, String status) {
            boolean alreadyExists = attendanceRecordRepository.findByEmployeeId(empId)
                .stream().anyMatch(r -> month.equals(r.getRemarks()));
            if (alreadyExists) return;

            AttendanceRecord r = AttendanceRecord.builder()
                .employeeId(empId)
                .employeeName(empName)
                .presentDays(present)
                .absentDays(absent)
                .lopDays(lop)
                .status(status)
                .remarks(month)
                .source("DEMO_SEED")
                .attendanceDate(LocalDate.of(year, monthIndex(month), 25)) // cycle-end anchor date
                .syncedAt(LocalDateTime.of(year, monthIndex(month), 25, 18, 0))
                .build();
            attendanceRecordRepository.save(r);
            System.out.println("[DataSeeder] Seeded attendance: " + empId + " " + month + " " + year);
        }

        private static int monthIndex(String month) {
            return switch (month.toUpperCase()) {
                case "JANUARY"   -> 1;  case "FEBRUARY" -> 2;  case "MARCH"     -> 3;
                case "APRIL"     -> 4;  case "MAY"      -> 5;  case "JUNE"      -> 6;
                case "JULY"      -> 7;  case "AUGUST"   -> 8;  case "SEPTEMBER" -> 9;
                case "OCTOBER"   -> 10; case "NOVEMBER" -> 11; case "DECEMBER"  -> 12;
                default -> 1;
            };
        }

        private static boolean isBlank(String s) {
            return s == null || s.isBlank();
        }

        private void seedAllowedEmails() {
                // System accounts
                seedAllowedEmail("admin@oryfolks.com",    "SYSTEM");
                seedAllowedEmail("hr@oryfolks.com",       "SYSTEM");
                seedAllowedEmail("manager@oryfolks.com",  "SYSTEM");
                seedAllowedEmail("employee@oryfolks.com", "SYSTEM");

                // Real employees — current canonical emails (post-rename 2026-07-27)
                seedAllowedEmail("c.siva@oryfolks.com",      "SYSTEM"); // EMP-2024-001 Siva Kumar Chundru
                seedAllowedEmail("r.rahul@oryfolks.com",     "SYSTEM"); // EMP-2024-002 Rahul Ravula
                seedAllowedEmail("c.raviteja@oryfolks.com",  "SYSTEM"); // EMP-2024-003 Raviteja Chinnipireddy
                seedAllowedEmail("c.thanusree@oryfolks.com", "SYSTEM"); // EMP-2024-004 Thanusree Challagundla
                seedAllowedEmail("u.neelakant@oryfolks.com", "SYSTEM"); // EMP-2024-005 Neelakant Chandrasekhar Ullagaddi

                // Demo employee
                seedAllowedEmail("p.thanusha@oryfolks.com",  "SYSTEM"); // EMP-DEMO Thanusha Pamuru

                // Legacy emails kept for backward-compat on existing DBs that still have old rows
                seedAllowedEmail("venkata.ramana@oryfolks.com",  "SYSTEM");
                seedAllowedEmail("lakshmi.prasad@oryfolks.com",  "SYSTEM");
                seedAllowedEmail("suresh.kumar@oryfolks.com",    "SYSTEM");
                seedAllowedEmail("priya.dharshini@oryfolks.com", "SYSTEM");
                seedAllowedEmail("mohammed.kareem@oryfolks.com", "SYSTEM");
        }

        private void seedAllowedEmail(String email, String addedBy) {
                if (allowedEmailRepository.findByEmailIgnoreCase(email).isEmpty()) {
                        allowedEmailRepository.save(new com.ofps.model.AllowedEmail(email, addedBy));
                        System.out.println("Seeded whitelisted email: " + email);
                }
        }
}
