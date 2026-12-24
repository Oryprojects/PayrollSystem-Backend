package com.ofps.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;
import org.xhtmlrenderer.pdf.ITextRenderer;

import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Renders realistic-looking PDFs for the demo/seed investment-proof and KYC
 * documents planted by {@link com.ofps.config.DataSeeder} — using the SAME
 * Thymeleaf + Flying Saucer pipeline {@link PayslipPdfService} uses for real
 * payslips, not a one-line placeholder PDF.
 *
 * <p><b>Scope decision (2026-08-09):</b> the two government-ID-format documents
 * (PAN Card, Aadhaar Card) are rendered with correct field layout and realistic
 * styling, but deliberately WITHOUT the actual Income Tax Department / UIDAI
 * emblems, logos, or any scannable QR/security feature — this is fictional demo
 * data for made-up employees, and reproducing real government ID visual
 * security features isn't something to do even for that. Every other document
 * (LIC/insurance/rent receipts, loan interest certificates, NPS proof, bank
 * proof, address proof, educational certificate) is a plain business
 * receipt/letter, not a security document, so gets a fuller letterhead-style
 * treatment.
 */
@Service
public class DemoDocumentPdfService {

    @Autowired
    private TemplateEngine templateEngine;

    /**
     * Generic letterhead receipt/certificate — covers LIC premium receipts, health
     * insurance premium receipts, rent receipts, home loan interest certificates,
     * NPS contribution proofs, bank proof (cancelled cheque style), address proof,
     * and educational certificates. {@code amountValue} is optional (null hides the
     * highlighted amount box — e.g. an educational certificate has none).
     */
    public byte[] renderReceipt(String issuerName, String issuerTagline, String docTitle, String docMeta,
                                 List<String[]> fields, String amountLabel, String amountValue,
                                 String footerNote) throws Exception {
        Context context = new Context();
        context.setVariable("issuerName", issuerName);
        context.setVariable("issuerTagline", issuerTagline);
        context.setVariable("docTitle", docTitle);
        context.setVariable("docMeta", docMeta);
        context.setVariable("fields", fields);
        context.setVariable("amountLabel", amountLabel);
        context.setVariable("amountValue", amountValue);
        context.setVariable("footerNote", footerNote);
        return render("demo-doc-receipt", context);
    }

    /** PAN card — see class javadoc for the no-official-emblem scope decision. */
    public byte[] renderPanCard(String name, String fatherName, String dob, String panNumber) throws Exception {
        Context context = new Context();
        context.setVariable("deptLine1", "INCOME TAX DEPARTMENT");
        context.setVariable("deptLine2", "GOVT. OF INDIA");
        context.setVariable("cardTitle", "PERMANENT ACCOUNT NUMBER CARD");
        context.setVariable("idNumber", panNumber);
        context.setVariable("fields", List.of(
                new String[]{"Name", name},
                new String[]{"Father's Name", fatherName},
                new String[]{"Date of Birth", dob}
        ));
        return render("demo-doc-idcard", context);
    }

    /** Aadhaar card — masked number, no UIDAI logo/QR. See class javadoc. */
    public byte[] renderAadhaarCard(String name, String dob, String gender, String maskedAadhaar, String address) throws Exception {
        Context context = new Context();
        context.setVariable("deptLine1", "UNIQUE IDENTIFICATION AUTHORITY");
        context.setVariable("deptLine2", "GOVT. OF INDIA");
        context.setVariable("cardTitle", "AADHAAR — PROOF OF IDENTITY");
        context.setVariable("idNumber", maskedAadhaar);
        context.setVariable("fields", List.of(
                new String[]{"Name", name},
                new String[]{"Date of Birth", dob},
                new String[]{"Gender", gender},
                new String[]{"Address", address}
        ));
        return render("demo-doc-idcard", context);
    }

    private byte[] render(String templateName, Context context) throws Exception {
        String html = templateEngine.process(templateName, context);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ITextRenderer renderer = new ITextRenderer();
        renderer.setDocumentFromString(html);
        renderer.layout();
        renderer.createPDF(out);
        return out.toByteArray();
    }
}
