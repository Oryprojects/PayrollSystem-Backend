package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.dto.payroll.PayslipBatchResultDTO;
import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.model.PayrollRecord;
import com.ofps.model.PayrollRun;
import com.ofps.model.PayrollRunStatus;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayrollRecordRepository;
import com.ofps.repository.PayrollRunRepository;
import com.ofps.repository.PayslipRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Batch payslip generation (register→payslip SNAPSHOT) + immutability + PDF binding.
 * Pure unit tests (no Spring/DB). The batch service COPIES the run's approved
 * register rows into Payslip snapshots — it must NOT recompute anything.
 */
class PayslipGenerationTest {

    private static final UUID RUN = UUID.randomUUID();

    private PayrollPayslipBatchService batchService(PayrollRunRepository runRepo,
                                                    PayrollRecordRepository recordRepo,
                                                    PayslipRepository payslipRepo,
                                                    EmployeeRepository employeeRepo) {
        PayrollPayslipBatchService svc = new PayrollPayslipBatchService();
        ReflectionTestUtils.setField(svc, "runRepository", runRepo);
        ReflectionTestUtils.setField(svc, "recordRepository", recordRepo);
        ReflectionTestUtils.setField(svc, "payslipRepository", payslipRepo);
        ReflectionTestUtils.setField(svc, "employeeRepository", employeeRepo);
        return svc;
    }

    private PayrollRun run(PayrollRunStatus status) {
        PayrollRun r = new PayrollRun();
        r.setId(RUN);
        r.setStatus(status);
        r.setMonth("March");
        r.setYear(2026);
        return r;
    }

    /** Register row with the workflow's results folded in (incl. a manager bonus). */
    private PayrollRecord record(String empId, String gross, String deductions, String net, String bonus) {
        PayrollRecord rec = new PayrollRecord();
        rec.setEmployeeId(empId);
        rec.setGrossEarnings(Money.of(gross));
        rec.setTotalDeductions(Money.of(deductions));
        rec.setNetPay(Money.of(net));
        rec.setBonus(Money.of(bonus));
        return rec;
    }

    private Payslip slip(String empId, String net) {
        Payslip p = new Payslip();
        p.setEmployeeId(empId);
        p.setMonth("March");
        p.setYear(2026);
        p.setNetSalary(Money.of(net));
        return p;
    }

    /** What the service wrote with its single saveAll. */
    @SuppressWarnings("unchecked")
    private List<Payslip> savedInOneBatch(PayslipRepository payslipRepo) {
        org.mockito.ArgumentCaptor<List<Payslip>> captor = org.mockito.ArgumentCaptor.forClass((Class<List<Payslip>>) (Class<?>) List.class);
        verify(payslipRepo, times(1)).saveAll(captor.capture());
        return captor.getValue();
    }

    // ── Generation from an approved run ────────────────────────────────────────
    @Test
    @DisplayName("snapshots one Payslip per register row; net + adjustments come from the register")
    void generatesOnePerEmployee() {
        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        PayrollRecordRepository recordRepo = mock(PayrollRecordRepository.class);
        PayslipRepository payslipRepo = mock(PayslipRepository.class);
        EmployeeRepository employeeRepo = mock(EmployeeRepository.class);

        when(runRepo.findById(RUN)).thenReturn(Optional.of(run(PayrollRunStatus.APPROVED)));
        when(recordRepo.findByRunId(RUN)).thenReturn(List.of(
                record("EMP-1", "90000.00", "12288.33", "77711.67", "5000.00"),
                record("EMP-2", "60000.00",  "5679.00", "54321.00", "0.00")));
        // nothing exists for the month yet (the service reads the month's payslips once, not one lookup per employee)
        when(payslipRepo.findByMonthIgnoreCaseAndYear("March", 2026)).thenReturn(List.of());
        when(employeeRepo.findByEmployeeIdIn(any())).thenReturn(List.of());

        PayslipBatchResultDTO result = batchService(runRepo, recordRepo, payslipRepo, employeeRepo)
                .generateForRun(RUN, "admin");

        assertThat(result.getTotal()).isEqualTo(2);
        assertThat(result.getGenerated()).isEqualTo(2);
        assertThat(result.getFailed()).isZero();
        assertThat(result.getSkippedLocked()).isZero();
        assertThat(result.getStatuses()).allMatch(s -> "GENERATED".equals(s.getStatus()));
        assertThat(result.getStatuses().get(0).getNet()).isEqualByComparingTo("77711.67"); // register value

        // The snapshots are written in ONE batch (one round trip, not one per employee), and they carry the register's
        // figures — including the manager bonus.
        List<Payslip> saved = savedInOneBatch(payslipRepo);
        assertThat(saved).hasSize(2);
        verify(payslipRepo, never()).save(any());
        Payslip emp1 = saved.get(0);
        assertThat(emp1.getGrossSalary()).isEqualByComparingTo("90000.00");
        assertThat(emp1.getBonus()).isEqualByComparingTo("5000.00");
        assertThat(emp1.getNetSalary()).isEqualByComparingTo("77711.67");
        assertThat(emp1.getStatus()).isEqualTo("Generated");
    }

    // ── Guard ───────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("generating from a non-approved run is rejected")
    void nonApprovedRunRejected() {
        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        PayslipRepository payslipRepo = mock(PayslipRepository.class);
        when(runRepo.findById(RUN)).thenReturn(Optional.of(run(PayrollRunStatus.MANAGER_REVIEW)));

        PayrollPayslipBatchService svc = batchService(
                runRepo, mock(PayrollRecordRepository.class), payslipRepo, mock(EmployeeRepository.class));

        assertThatThrownBy(() -> svc.generateForRun(RUN, "admin"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("APPROVED");
        verify(payslipRepo, never()).save(any());
        verify(payslipRepo, never()).saveAll(any());
    }

    // ── Immutability of a locked run ─────────────────────────────────────────────
    @Test
    @DisplayName("a LOCKED run's existing snapshot is never regenerated")
    void lockedRunSkipsExistingSnapshot() {
        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        PayrollRecordRepository recordRepo = mock(PayrollRecordRepository.class);
        PayslipRepository payslipRepo = mock(PayslipRepository.class);

        when(runRepo.findById(RUN)).thenReturn(Optional.of(run(PayrollRunStatus.PAYMENT_INITIATED)));
        when(recordRepo.findByRunId(RUN)).thenReturn(List.of(
                record("EMP-1", "90000.00", "12288.33", "77711.67", "0.00")));
        when(payslipRepo.findByMonthIgnoreCaseAndYear("March", 2026)).thenReturn(List.of(slip("EMP-1", "77711.67")));

        PayslipBatchResultDTO result = batchService(runRepo, recordRepo, payslipRepo,
                mock(EmployeeRepository.class)).generateForRun(RUN, "admin");

        assertThat(result.getSkippedLocked()).isEqualTo(1);
        assertThat(result.getGenerated()).isZero();
        assertThat(result.getStatuses()).extracting(PayslipBatchResultDTO.EmployeeStatus::getStatus).containsExactly("SKIPPED_LOCKED");
        verify(payslipRepo, never()).saveAll(any());
    }

    @Test
    @DisplayName("a LOCKED run still creates a snapshot for someone who has none, and leaves the others exactly as they are")
    void lockedRunStillCreatesWhatIsMissing() {
        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        PayrollRecordRepository recordRepo = mock(PayrollRecordRepository.class);
        PayslipRepository payslipRepo = mock(PayslipRepository.class);
        when(runRepo.findById(RUN)).thenReturn(Optional.of(run(PayrollRunStatus.PAYMENT_INITIATED)));
        when(recordRepo.findByRunId(RUN)).thenReturn(List.of(
                record("EMP-1", "90000.00", "12288.33", "77711.67", "0.00"),
                record("EMP-2", "60000.00", "5679.00", "54321.00", "0.00")));
        Payslip kept = slip("EMP-1", "11111.11");                     // whatever it says, a locked run does not touch it
        when(payslipRepo.findByMonthIgnoreCaseAndYear("March", 2026)).thenReturn(List.of(kept));

        PayslipBatchResultDTO result = batchService(runRepo, recordRepo, payslipRepo, mock(EmployeeRepository.class))
                .generateForRun(RUN, "admin");

        assertThat(result.getSkippedLocked()).isEqualTo(1);
        assertThat(result.getGenerated()).isEqualTo(1);
        List<Payslip> saved = savedInOneBatch(payslipRepo);
        assertThat(saved).extracting(Payslip::getEmployeeId).containsExactly("EMP-2");
        assertThat(kept.getNetSalary()).isEqualByComparingTo("11111.11");
    }

    // ── An approved (not yet locked) run refreshes what exists, in place ───────────────────────────────────────────────
    @Test
    @DisplayName("before the run is locked, an existing snapshot is refreshed in place from the register, found whatever the case or spacing of the employee id")
    void existingSnapshotIsRefreshedInPlace() {
        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        PayrollRecordRepository recordRepo = mock(PayrollRecordRepository.class);
        PayslipRepository payslipRepo = mock(PayslipRepository.class);
        when(runRepo.findById(RUN)).thenReturn(Optional.of(run(PayrollRunStatus.APPROVED)));
        when(recordRepo.findByRunId(RUN)).thenReturn(List.of(record("EMP-1", "90000.00", "12288.33", "77711.67", "5000.00")));
        Payslip existing = slip(" emp-1 ", "50000.00");                 // an earlier snapshot, typed differently
        when(payslipRepo.findByMonthIgnoreCaseAndYear("March", 2026)).thenReturn(List.of(existing));

        PayslipBatchResultDTO result = batchService(runRepo, recordRepo, payslipRepo, mock(EmployeeRepository.class))
                .generateForRun(RUN, "admin");

        assertThat(result.getGenerated()).isEqualTo(1);
        assertThat(result.getSkippedLocked()).isZero();
        List<Payslip> saved = savedInOneBatch(payslipRepo);
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0)).as("the same row is updated, not a second one added").isSameAs(existing);
        assertThat(existing.getNetSalary()).isEqualByComparingTo("77711.67");
        assertThat(existing.getBonus()).isEqualByComparingTo("5000.00");
    }

    // ── PAID cascade: locking makes payslips visible to self-service ────────────
    @Test
    @DisplayName("lockForRun sets every run payslip to Locked (the self-service filter)")
    void lockForRunLocksSnapshots() {
        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        PayrollRecordRepository recordRepo = mock(PayrollRecordRepository.class);
        PayslipRepository payslipRepo = mock(PayslipRepository.class);

        when(runRepo.findById(RUN)).thenReturn(Optional.of(run(PayrollRunStatus.PAID)));
        when(payslipRepo.lockAllForMonthAndYear("March", 2026)).thenReturn(3);

        int locked = batchService(runRepo, recordRepo, payslipRepo, mock(EmployeeRepository.class))
                .lockForRun(RUN);

        // one bulk UPDATE for the run's month and year (not a load and a save per payslip), and its count is what is returned
        assertThat(locked).isEqualTo(3);
        verify(payslipRepo).lockAllForMonthAndYear("March", 2026);
        verify(payslipRepo, never()).save(any());
    }

    @Test
    @DisplayName("the bulk update sets status Locked for the run's month and year, whatever the case of the month name")
    void theLockQueryLocksTheWholeMonth() throws Exception {
        String jpql = PayslipRepository.class.getMethod("lockAllForMonthAndYear", String.class, Integer.class)
                .getAnnotation(org.springframework.data.jpa.repository.Query.class).value();

        assertThat(jpql).contains("UPDATE Payslip p SET p.status = 'Locked'")
                .contains("LOWER(p.month) = LOWER(:month)").contains("p.year = :year");
    }

    @Test
    @DisplayName("locking the payslips of a run that does not exist is a 404, and locks nothing")
    void lockForAnUnknownRun() {
        PayrollRunRepository runRepo = mock(PayrollRunRepository.class);
        PayslipRepository payslipRepo = mock(PayslipRepository.class);
        when(runRepo.findById(RUN)).thenReturn(Optional.empty());

        PayrollPayslipBatchService svc = batchService(runRepo, mock(PayrollRecordRepository.class), payslipRepo, mock(EmployeeRepository.class));

        assertThatThrownBy(() -> svc.lockForRun(RUN)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("not found");
        verify(payslipRepo, never()).lockAllForMonthAndYear(any(), any());
    }

    // ── PDF data binding ─────────────────────────────────────────────────────────
    @Test
    @DisplayName("PDF model carries the reconciled BigDecimal net and a non-zero conveyance")
    void pdfModelCarriesNetAndConveyance() {
        Payslip p = new Payslip();
        p.setEmployeeId("EMP-1");
        p.setConvenienceAllowance(Money.of("9675"));   // entity column convenience_allowance
        p.setBasicSalary(Money.of("34400"));
        p.setGrossSalary(Money.of("86000"));
        p.setTotalDeductions(Money.of("14022.33"));
        p.setNetSalary(Money.of("71977.67"));          // reconciled to the paise

        Map<String, Object> model = new PayslipPdfService().buildModel(p, new Employee(), new CompanySettings());

        Payslip bound = (Payslip) model.get("payslip");
        assertThat(bound.getConvenienceAllowance()).isEqualByComparingTo("9675");  // NOT ₹0
        assertThat(bound.getNetSalary()).isEqualByComparingTo("71977.67");
        assertThat(model.get("netSalaryInWords")).asString().contains("Rupees");
    }

    @Test
    @DisplayName("PDF letterhead: name rendered, address = street + line2, locality = City, State - Pincode, Country")
    void pdfModelComposesFullLetterheadAddress() {
        CompanySettings company = new CompanySettings();
        company.setCompanyName("OryFolks Pvt. Ltd.");
        company.setAddress("D.No 25/11/123, Savithri Nagar 3rd Street");
        company.setAddressLine2("Vedayapalem");
        company.setCity("Nellore");
        company.setStateName("Andhra Pradesh");
        company.setPincode("524004");
        company.setCountry("India");

        Map<String, Object> model = new PayslipPdfService()
                .buildModel(new Payslip(), new Employee(), company);

        assertThat(model.get("companyName")).isEqualTo("OryFolks Pvt. Ltd.");
        // Street line keeps Address Line 2 (used to be dropped entirely)
        assertThat(model.get("companyAddress"))
                .isEqualTo("D.No 25/11/123, Savithri Nagar 3rd Street, Vedayapalem");
        // Locality line carries City, State - Pincode, Country (pincode used to be dropped)
        assertThat(model.get("companyLocality"))
                .isEqualTo("Nellore, Andhra Pradesh - 524004, India");
    }

    @Test
    @DisplayName("PDF letterhead address degrades cleanly when parts are missing")
    void pdfModelAddressDegradesCleanly() {
        CompanySettings company = new CompanySettings();
        company.setAddress("Street 1");
        company.setAddressLine2(null);
        company.setCity("");            // entity has non-null defaults — blank them
        company.setStateName("");
        company.setPincode("524004");
        company.setCountry("India");

        Map<String, Object> model = new PayslipPdfService()
                .buildModel(new Payslip(), new Employee(), company);

        assertThat(model.get("companyAddress")).isEqualTo("Street 1");
        assertThat(model.get("companyLocality")).isEqualTo("524004, India"); // no dangling " - "
    }

    @Test
    @DisplayName("IMMUTABILITY: re-render reads the stored snapshot, not the (changed) salary")
    void reRenderReadsSnapshotNotCurrentSalary() {
        Payslip frozen = new Payslip();
        frozen.setEmployeeId("EMP-1");
        frozen.setMonth("March");
        frozen.setYear(2026);
        frozen.setConvenienceAllowance(Money.of("9675"));
        frozen.setNetSalary(Money.of("71977.67"));

        Employee afterHike = new Employee();
        afterHike.setEmployeeId("EMP-1");
        afterHike.setSalary(BigDecimal.valueOf(250000.0)); // salary structure changed AFTER the payslip was generated

        PayslipRepository payslipRepo = mock(PayslipRepository.class);
        EmployeeRepository employeeRepo = mock(EmployeeRepository.class);
        CompanySettingsRepository companyRepo = mock(CompanySettingsRepository.class);
        when(payslipRepo.findByEmployeeIdAndMonthAndYear("EMP-1", "March", 2026)).thenReturn(Optional.of(frozen));
        when(employeeRepo.findByEmployeeId("EMP-1")).thenReturn(Optional.of(afterHike));
        when(companyRepo.findFirstByOrderByIdDesc()).thenReturn(Optional.empty());

        PayslipPdfService pdf = new PayslipPdfService();
        ReflectionTestUtils.setField(pdf, "payslipRepository", payslipRepo);
        ReflectionTestUtils.setField(pdf, "employeeRepository", employeeRepo);
        ReflectionTestUtils.setField(pdf, "companySettingsRepository", companyRepo);

        Payslip rendered = (Payslip) pdf.buildModelFor("EMP-1", "March", 2026).get("payslip");

        // Numbers come from the frozen snapshot — the hike does NOT rewrite the old payslip.
        assertThat(rendered.getNetSalary()).isEqualByComparingTo("71977.67");
        assertThat(rendered.getConvenienceAllowance()).isEqualByComparingTo("9675");
    }
}
