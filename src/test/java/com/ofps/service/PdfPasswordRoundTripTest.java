package com.ofps.service;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Proves the encrypted payslip is a valid PDF that opens with the emailed password (BUG-003). */
class PdfPasswordRoundTripTest {

    private final PdfPasswordService svc = new PdfPasswordService();

    private byte[] plainPdf() throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(PDType1Font.HELVETICA, 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("Payslip");
                cs.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    @DisplayName("Encrypted payslip is a real PDF: needs the password, opens with it")
    void opensOnlyWithThePassword() throws Exception {
        byte[] encrypted = svc.encrypt(plainPdf(), "ABCDE1234F");

        assertThat(new String(encrypted, 0, 5)).isEqualTo("%PDF-");
        assertThatThrownBy(() -> PDDocument.load(encrypted).close()).isInstanceOf(IOException.class);
        try (PDDocument doc = PDDocument.load(encrypted, "ABCDE1234F")) {
            assertThat(doc.getNumberOfPages()).isEqualTo(1);
            assertThat(doc.isEncrypted()).isTrue();
            // AES, not RC4 — RC4 attachments fail in several viewers/previewers.
            assertThat(doc.getEncryption().getSecurityHandler().isAES()).isTrue();
        }
    }
}
