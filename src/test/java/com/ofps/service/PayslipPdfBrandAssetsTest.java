package com.ofps.service;

import com.ofps.model.CompanySettings;
import com.ofps.model.Employee;
import com.ofps.model.Payslip;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The payslip's logo, ISO badge, watermark, contact icons and rupee font used to be read from
 * ../frontend/public relative to the working directory — present in a dev checkout, absent in the
 * Docker image, where the PDF silently lost all of them. They are now bundled in the jar
 * (resources/payslip-assets); these tests don't depend on the working directory.
 */
class PayslipPdfBrandAssetsTest {

    private static final String[] ASSETS = {
            "payslip-logo.png", "iso-certified.png", "payslip-watermark.png",
            "ic-location.png", "ic-phone.png", "ic-email.png", "DejaVuSans.ttf" };

    @Test
    @DisplayName("Every brand asset is bundled on the classpath and extractable")
    void allAssetsAreBundled() {
        for (String name : ASSETS) {
            assertThat(PayslipPdfService.extractAsset(name))
                    .as("asset %s", name).isNotNull().exists();
        }
        assertThat(PayslipPdfService.extractAsset("does-not-exist.png")).isNull();
    }

    @Test
    @DisplayName("Employer contributions are never printed on the payslip: it shows earnings, the employee's deductions and net")
    void employerContributionsAreNotPrinted() throws Exception {
        PayslipPdfService svc = new PayslipPdfService();
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode("HTML");
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        ReflectionTestUtils.setField(svc, "templateEngine", engine);

        Payslip p = new Payslip();
        p.setEmployeeId("EMP-1");
        p.setMonth("September");
        p.setYear(2026);
        p.setGrossSalary(BigDecimal.valueOf(30000));
        p.setPf(BigDecimal.valueOf(1440));
        p.setTotalDeductions(BigDecimal.valueOf(1640));
        p.setNetSalary(BigDecimal.valueOf(28360));
        p.setPfEmployer(new BigDecimal("1111.11"));
        p.setEsiEmployer(new BigDecimal("2222.22"));
        Employee e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setName("Asha");

        try (PDDocument doc = PDDocument.load(svc.render(svc.buildModel(p, e, new CompanySettings())))) {
            String text = new org.apache.pdfbox.text.PDFTextStripper().getText(doc);
            assertThat(text).contains("28,360.00", "1,440.00");
            assertThat(text).doesNotContain("Employer", "1,111.11", "2,222.22", "CTC");
        }
    }

    @Test
    @DisplayName("The rendered payslip PDF actually contains the logo image")
    void renderedPdfEmbedsTheLogo() throws Exception {
        PayslipPdfService svc = new PayslipPdfService();
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode("HTML");
        SpringTemplateEngine engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        ReflectionTestUtils.setField(svc, "templateEngine", engine);

        Payslip p = new Payslip();
        p.setEmployeeId("EMP-1");
        p.setMonth("September");
        p.setYear(2026);
        p.setNetSalary(BigDecimal.valueOf(50000));
        p.setGrossSalary(BigDecimal.valueOf(60000));
        Employee e = new Employee();
        e.setEmployeeId("EMP-1");
        e.setName("Asha");

        Map<String, Object> model = svc.buildModel(p, e, new CompanySettings());
        assertThat(model.get("logoUrl")).as("logoUrl").isNotNull();
        assertThat(model.get("isoUrl")).as("isoUrl").isNotNull();

        byte[] pdf = svc.render(model);
        try (PDDocument doc = PDDocument.load(pdf)) {
            PDResources res = doc.getPage(0).getResources();
            int images = 0;
            for (COSName n : res.getXObjectNames()) if (res.isImageXObject(n)) images++;
            assertThat(images).as("images embedded in page 1 (logo, ISO badge, watermark, icons)").isGreaterThanOrEqualTo(2);
            boolean dejavu = false;
            for (COSName f : res.getFontNames()) {
                if (String.valueOf(res.getFont(f).getName()).contains("DejaVu")) dejavu = true;
            }
            assertThat(dejavu).as("DejaVu (rupee glyph) font embedded").isTrue();
        }
    }
}
