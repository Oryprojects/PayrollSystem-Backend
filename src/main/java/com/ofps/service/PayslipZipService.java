package com.ofps.service;

import com.ofps.model.Payslip;
import com.ofps.repository.PayslipRepository;
import lombok.AllArgsConstructor;
import lombok.Data;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.time.Month;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Bundles an employee's OWN stored payslip snapshots across a month range into a ZIP of
 * PDFs. Each PDF is rendered from the persisted Payslip via {@link PayslipPdfService}
 * (snapshot, never recomputed). Querying is scoped to a single employeeId, so the ZIP
 * can only ever contain that employee's payslips; the controller additionally enforces
 * ownership via {@code @authz.isSelf}. Months with no stored payslip are skipped.
 *
 * Rendering is bounded (the ESS range is capped at 12 months), so this is a per-download
 * operation — batch generation persists data only and does not render here.
 */
@Service
public class PayslipZipService {

    @Autowired private PayslipRepository payslipRepository;
    @Autowired private PayslipPdfService payslipPdfService;

    public ZipResult buildZip(String employeeId, YearMonth from, YearMonth to, boolean lockedOnly) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        List<String> included = new ArrayList<>();

        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            YearMonth ym = from;
            while (!ym.isAfter(to)) {
                String monthName = capitalize(ym.getMonth().name()); // JANUARY → January
                int year = ym.getYear();

                Optional<Payslip> slip = payslipRepository
                        .findByEmployeeIdAndMonthAndYear(employeeId, monthName, year);
                // Same "self-service is Locked-only" contract as PayslipController (found
                // 2026-08-21 during the Employee Payslips QA pass) — a self-service caller
                // must never receive a "Generated" (pre-payment) snapshot in the ZIP. HR/ADMIN
                // callers pass lockedOnly=false to keep their legitimate pre-lock preview access.
                if (slip.isPresent() && (!lockedOnly || com.ofps.model.Payslip.isEmployeeVisible(slip.get().getStatus()))) {
                    byte[] pdf = payslipPdfService.generatePayslipPdf(employeeId, monthName, year);
                    String entryName = String.format("Payslip_%s_%s_%d.pdf", employeeId, monthName, year);
                    zos.putNextEntry(new ZipEntry(entryName));
                    zos.write(pdf);
                    zos.closeEntry();
                    included.add(monthName + " " + year);
                }
                ym = ym.plusMonths(1);
            }
        }
        return new ZipResult(baos.toByteArray(), included.size(), included);
    }

    private static String capitalize(String monthEnumName) {
        return monthEnumName.charAt(0) + monthEnumName.substring(1).toLowerCase();
    }

    @Data
    @AllArgsConstructor
    public static class ZipResult {
        private byte[] bytes;
        private int count;          // number of payslips included
        private List<String> months;
    }

    /** Convenience: build a ZIP from a Month enum value (for callers holding month names). */
    public static Month monthOf(String name) {
        return Month.valueOf(name.toUpperCase());
    }
}
