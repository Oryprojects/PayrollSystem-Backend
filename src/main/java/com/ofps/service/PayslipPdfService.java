package com.ofps.service;

import com.ofps.common.AmountToWords;
import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import com.ofps.repository.CompanySettingsRepository;
import com.ofps.repository.EmployeeRepository;
import com.ofps.repository.PayslipRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.xhtmlrenderer.pdf.ITextRenderer;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

@Service
public class PayslipPdfService {

    @Autowired
    private PayslipRepository payslipRepository;

    @Autowired
    private EmployeeRepository employeeRepository;

    @Autowired
    private CompanySettingsRepository companySettingsRepository;

    @Autowired
    private TemplateEngine templateEngine;

    private Payslip requirePayslip(String employeeId, String month, int year) {
        return payslipRepository.findByEmployeeIdAndMonthAndYear(employeeId, month, year)
                .or(() -> payslipRepository.findByEmployeeIdAndMonthIgnoreCaseAndYear(employeeId, month, year))
                .orElseThrow(() -> new RuntimeException(
                        "Payslip not found for employee " + employeeId + " in " + month + " " + year));
    }

    /**
     * Renders the stored Payslip SNAPSHOT to PDF. Reads the persisted Payslip row — it
     * never recomputes from the current salary structure, so a later hike cannot rewrite
     * an already-generated payslip (immutability).
     */
    public byte[] generatePayslipPdf(String employeeId, String month, int year) throws Exception {
        return render(buildModelFor(employeeId, month, year));
    }

    /**
     * Fetches the stored snapshot (+ employee + company) and builds the template model —
     * WITHOUT rendering. Proves the re-render path reads the persisted Payslip row, never
     * recomputing from the current salary structure.
     */
    public Map<String, Object> buildModelFor(String employeeId, String month, int year) {
        Payslip payslip = requirePayslip(employeeId, month, year);

        Employee employee = employeeRepository.findByEmployeeId(employeeId)
                .orElseThrow(() -> new RuntimeException("Employee not found with ID " + employeeId));

        CompanySettings company = companySettingsRepository.findFirstByOrderByIdDesc()
                .orElse(new CompanySettings());

        return buildModel(payslip, employee, company);
    }

    /**
     * Builds the exact variable model passed to the Thymeleaf template. Extracted so the
     * data binding (reconciled BigDecimal net, entity-mapped earnings like conveyance →
     * {@code convenienceAllowance}, amount-in-words) can be asserted without rendering a PDF.
     * Pure: reads only the snapshot + employee + company (no DB, no recompute).
     */
    public Map<String, Object> buildModel(Payslip payslip, Employee employee, CompanySettings company) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("payslip", payslip);
        model.put("employee", employee);

        model.put("companyName", company.getCompanyName() != null ? company.getCompanyName() : "OryFolks");
        // Letterhead address, two lines (QA follow-up to SET-001 — line 2 and the
        // pincode were dropped): street = line1 + line2; locality = city, state -
        // pincode, country. Each part is optional; blanks collapse cleanly.
        String addr1 = company.getAddress();
        String addr2 = company.getAddressLine2();
        if ((addr1 == null || addr1.isBlank()) && (addr2 == null || addr2.isBlank())) {
            addr1 = "D.No 25/11/123, Savithri Nagar 3rd Street";
            addr2 = "Vedayapalem";
        }
        model.put("companyAddress", joinParts(addr1, addr2));
        model.put("companyLocality", joinParts(
                company.getCity(),
                joinStatePin(company.getStateName(), company.getPincode()),
                company.getCountry()));
        model.put("companyCity", company.getCity());
        model.put("companyState", company.getStateName());
        model.put("companyCountry", company.getCountry());
        model.put("companyPhone", company.getPhone());
        model.put("companyEmail", company.getEmail());

        // Mask account number server-side
        String maskedAccount = "";
        if (employee.getBankAccountNumber() != null && !employee.getBankAccountNumber().trim().isEmpty()) {
            String acc = employee.getBankAccountNumber().trim();
            maskedAccount = acc.length() <= 4 ? acc : "XXXXXXXXX" + acc.substring(acc.length() - 4);
        }
        model.put("maskedAccountNumber", maskedAccount);

        // Brand assets — bundled in the jar (resources/payslip-assets) and extracted to a temp
        // dir, so they exist in Docker too. These used to be read from ../frontend/public
        // relative to the working directory, which only exists in a dev checkout: in the
        // container every asset was null and the PDF silently lost its logo, ISO badge,
        // watermark, contact icons and the rupee font (BUG-003 follow-up).
        model.put("logoUrl", assetUri("payslip-logo.png", "company_logo_final.png"));
        model.put("isoUrl", assetUri("iso-certified.png"));
        model.put("watermarkUrl", assetUri("payslip-watermark.png"));
        // Contact-line icons (address / phone / email) — small navy PNGs; Flying
        // Saucer cannot render SVG or emoji, so these are raster icons read off disk.
        model.put("iconLocation", assetUri("ic-location.png"));
        model.put("iconPhone",    assetUri("ic-phone.png"));
        model.put("iconEmail",    assetUri("ic-email.png"));

        // Net pay in words — derived from the SAME stored net that is printed (CLAUDE.md §6.4).
        model.put("netSalaryInWords", AmountToWords.inRupees(payslip.getNetSalary()));

        // Days: Paid Days + LOP Days = the cycle's calendar days, the same divisor the LOP deduction uses (BUG-008).
        // A joiner's (or leaver's) Paid Days start at the joining date: days before it are not paid (2026-12-10).
        Double paidDays = com.ofps.common.PayslipDays.paidDays(payslip, employee);
        model.put("paidDaysText", paidDays != null ? com.ofps.common.PayslipDays.text(paidDays) : "—");
        model.put("lopDaysText", com.ofps.common.PayslipDays.text(payslip.getLopDays() != null ? payslip.getLopDays() : 0.0));
        return model;
    }

    private static final Object ASSET_LOCK = new Object();
    private static java.nio.file.Path assetDir;

    /** First bundled asset that exists, extracted from the classpath to a temp dir once and
     *  returned as a file URI (Flying Saucer needs a real URI; a nested-jar URL is unreliable).
     *  Null when none of the names is bundled, so the template still degrades gracefully. */
    private String assetUri(String... names) {
        for (String name : names) {
            java.nio.file.Path p = extractAsset(name);
            if (p != null) return p.toAbsolutePath().toUri().toString();
        }
        return null;
    }

    static java.nio.file.Path extractAsset(String name) {
        synchronized (ASSET_LOCK) {
            try {
                if (assetDir == null) {
                    assetDir = java.nio.file.Files.createTempDirectory("ofps-payslip-assets");
                    assetDir.toFile().deleteOnExit();
                }
                java.nio.file.Path target = assetDir.resolve(name);
                if (java.nio.file.Files.exists(target)) return target;
                try (java.io.InputStream in = PayslipPdfService.class
                        .getResourceAsStream("/payslip-assets/" + name)) {
                    if (in == null) return null;
                    java.nio.file.Files.copy(in, target);
                    target.toFile().deleteOnExit();
                    return target;
                }
            } catch (java.io.IOException e) {
                return null;
            }
        }
    }

    /** Renders the model through the payslip template into PDF bytes. */
    public byte[] render(Map<String, Object> model) throws Exception {
        Context context = new Context();
        model.forEach(context::setVariable);

        String htmlContent = templateEngine.process("payslip", context);

        ByteArrayOutputStream outputStream = new ByteArrayOutputStream();
        ITextRenderer renderer = new ITextRenderer();
        // Register DejaVu Sans (embedded) so the ₹ (U+20B9) glyph renders — the base
        // PDF Helvetica/Arial has no rupee sign. The template applies font-family
        // 'DejaVu Sans' only to the .rupee spans, so the rest stays Arial.
        try {
            java.nio.file.Path fontPath = extractAsset("DejaVuSans.ttf");
            if (fontPath != null) {
                renderer.getFontResolver().addFont(fontPath.toString(),
                        com.lowagie.text.pdf.BaseFont.IDENTITY_H,
                        com.lowagie.text.pdf.BaseFont.EMBEDDED);
            }
        } catch (Exception e) {
            // Font missing/unreadable → fall back to "Rs." rendering; never block the PDF.
        }
        renderer.setDocumentFromString(htmlContent);
        renderer.layout();
        renderer.createPDF(outputStream);
        return outputStream.toByteArray();
    }

    /** Comma-join the non-blank parts: joinParts("a", null, "b") → "a, b". */
    private static String joinParts(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p == null || p.isBlank()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(p.trim());
        }
        return sb.toString();
    }

    /** "State - Pincode", degrading to whichever half is present. */
    private static String joinStatePin(String state, String pincode) {
        boolean hasState = state != null && !state.isBlank();
        boolean hasPin   = pincode != null && !pincode.isBlank();
        if (hasState && hasPin) return state.trim() + " - " + pincode.trim();
        if (hasState) return state.trim();
        if (hasPin)   return pincode.trim();
        return "";
    }
}
