package com.ofps.service;

import com.ofps.model.Employee;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.time.format.DateTimeFormatter;

/**
 * Password-protects payslip PDFs before they leave the building (PII over email), and
 * resolves the per-employee password from the configured scheme. Encryption uses Apache
 * PDFBox (Flying Saucer renders the PDF; PDFBox encrypts it).
 */
@Service
public class PdfPasswordService {

    private static final DateTimeFormatter DOB_FMT = DateTimeFormatter.ofPattern("ddMMyyyy");

    /**
     * Resolves the document-open password for an employee under the given scheme.
     *   PAN       → PAN in uppercase (default)
     *   EMPID_DOB → employeeId + DOB(ddMMyyyy)
     * Falls back to the employeeId if the scheme's inputs are missing, so a payslip is
     * never sent unprotected.
     */
    public String resolvePassword(Employee emp, String scheme) {
        String s = scheme == null ? "PAN" : scheme.trim().toUpperCase();
        switch (s) {
            case "EMPID_DOB":
                if (emp.getEmployeeId() != null && emp.getDateOfBirth() != null) {
                    return emp.getEmployeeId() + emp.getDateOfBirth().format(DOB_FMT);
                }
                break;
            case "PAN":
            default:
                if (emp.getPanNumber() != null && !emp.getPanNumber().isBlank()) {
                    return emp.getPanNumber().trim().toUpperCase();
                }
                break;
        }
        // Never ship an unprotected PDF — fall back to a stable, employee-specific secret.
        return emp.getEmployeeId() != null ? emp.getEmployeeId().toUpperCase() : "OFPS";
    }

    /**
     * The human wording that goes in the payslip email, mirroring
     * {@link #resolvePassword}'s branches exactly — including its fallbacks — so the
     * hint always describes the password the PDF was ACTUALLY encrypted with.
     */
    public String passwordHint(Employee emp, String scheme) {
        String s = scheme == null ? "PAN" : scheme.trim().toUpperCase();
        switch (s) {
            case "EMPID_DOB":
                if (emp.getEmployeeId() != null && emp.getDateOfBirth() != null) {
                    return "your Employee ID (" + emp.getEmployeeId()
                         + ") immediately followed by your date of birth as DDMMYYYY";
                }
                break;
            case "PAN":
            default:
                if (emp.getPanNumber() != null && !emp.getPanNumber().isBlank()) {
                    return "your PAN in UPPERCASE (e.g., ABCDE1234F)";
                }
                break;
        }
        return emp.getEmployeeId() != null
                ? "your Employee ID in UPPERCASE (" + emp.getEmployeeId().toUpperCase() + ")"
                : "the code OFPS";
    }

    /**
     * Returns a copy of the PDF encrypted with {@code userPassword} as the document-open
     * password (AES-128). The owner password is distinct so the document is genuinely
     * locked, while still allowing the recipient to print.
     */
    public byte[] encrypt(byte[] pdfBytes, String userPassword) {
        try (PDDocument doc = PDDocument.load(pdfBytes)) {
            AccessPermission ap = new AccessPermission();
            ap.setCanModify(false);
            ap.setCanModifyAnnotations(false);
            ap.setCanPrint(true);

            String ownerPassword = userPassword + "::owner";
            StandardProtectionPolicy policy =
                    new StandardProtectionPolicy(ownerPassword, userPassword, ap);
            // AES-128 (PDF 1.6 / Acrobat 7+). PDFBox 2.x otherwise falls back to 128-bit RC4,
            // which is deprecated and rejected by several mail previewers / mobile viewers /
            // security scanners — the attachment "won't open" before any password prompt
            // (BUG-003). AES-128 is opened by every current viewer.
            policy.setEncryptionKeyLength(128);
            policy.setPreferAES(true);
            doc.protect(policy);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException("Payslip PDF encryption failed: " + e.getMessage(), e);
        }
    }
}
