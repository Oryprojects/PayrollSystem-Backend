package com.ofps.util;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileValidationUtilTest {

    private final FileValidationUtil util = new FileValidationUtil();

    private static byte[] pdfBytes() {
        byte[] b = new byte[16];
        b[0] = 0x25; b[1] = 0x50; b[2] = 0x44; b[3] = 0x46; // %PDF
        return b;
    }

    private static byte[] jpegBytes() {
        byte[] b = new byte[16];
        b[0] = (byte) 0xFF; b[1] = (byte) 0xD8; b[2] = (byte) 0xFF;
        return b;
    }

    private static byte[] pngBytes() {
        byte[] b = new byte[16];
        b[0] = (byte) 0x89; b[1] = 0x50; b[2] = 0x4E; b[3] = 0x47;
        return b;
    }

    @Test
    void acceptsValidPdf() {
        MockMultipartFile file = new MockMultipartFile("file", "proof.pdf", "application/pdf", pdfBytes());
        assertThatCode_doesNotThrow(file);
    }

    @Test
    void acceptsValidJpeg() {
        MockMultipartFile file = new MockMultipartFile("file", "proof.jpg", "image/jpeg", jpegBytes());
        assertThatCode_doesNotThrow(file);
    }

    @Test
    void acceptsValidPng() {
        MockMultipartFile file = new MockMultipartFile("file", "proof.png", "image/png", pngBytes());
        assertThatCode_doesNotThrow(file);
    }

    @Test
    void rejectsTextFileRenamedAsPdf() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "fake.pdf", "application/pdf", "not a real pdf".getBytes());
        assertThatThrownBy(() -> util.validate(file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported file type");
    }

    @Test
    void rejectsMismatchedDeclaredType() {
        // Real PDF bytes, but declared/named as a PNG — content-vs-declared mismatch.
        MockMultipartFile file = new MockMultipartFile("file", "proof.png", "image/png", pdfBytes());
        assertThatThrownBy(() -> util.validate(file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not match");
    }

    @Test
    void rejectsOversizedFile() {
        byte[] tooLarge = new byte[(int) FileValidationUtil.MAX_FILE_SIZE_BYTES + 1];
        tooLarge[0] = 0x25; tooLarge[1] = 0x50; tooLarge[2] = 0x44; tooLarge[3] = 0x46;
        MockMultipartFile file = new MockMultipartFile("file", "proof.pdf", "application/pdf", tooLarge);
        assertThatThrownBy(() -> util.validate(file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("5MB");
    }

    @Test
    void rejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]);
        assertThatThrownBy(() -> util.validate(file))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private void assertThatCode_doesNotThrow(MockMultipartFile file) {
        org.assertj.core.api.Assertions.assertThatCode(() -> util.validate(file)).doesNotThrowAnyException();
        assertThat(file.getSize()).isGreaterThan(0);
    }

    // ── validateExcel — QA bug found 2026-08-21 (Final Phase security review):
    // bulk employee import, payroll import, and attendance Excel import all parsed
    // the raw upload stream with no magic-byte validation at all, unlike
    // InvestmentProof/EmployeeDocument uploads. ──────────────────────────────────

    private static byte[] xlsxBytes() {
        byte[] b = new byte[16];
        b[0] = 0x50; b[1] = 0x4B; b[2] = 0x03; b[3] = 0x04; // ZIP/OOXML
        return b;
    }

    private static byte[] xlsBytes() {
        byte[] b = new byte[16];
        b[0] = (byte) 0xD0; b[1] = (byte) 0xCF; b[2] = 0x11; b[3] = (byte) 0xE0;
        b[4] = (byte) 0xA1; b[5] = (byte) 0xB1; b[6] = 0x1A; b[7] = (byte) 0xE1; // OLE2
        return b;
    }

    @Test
    void validateExcel_acceptsValidXlsx() {
        MockMultipartFile file = new MockMultipartFile("file", "employees.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsxBytes());
        org.assertj.core.api.Assertions.assertThatCode(() -> util.validateExcel(file)).doesNotThrowAnyException();
    }

    @Test
    void validateExcel_acceptsValidLegacyXls() {
        MockMultipartFile file = new MockMultipartFile("file", "employees.xls", "application/vnd.ms-excel", xlsBytes());
        org.assertj.core.api.Assertions.assertThatCode(() -> util.validateExcel(file)).doesNotThrowAnyException();
    }

    @Test
    void validateExcel_rejectsAPdfRenamedAsXlsx() {
        MockMultipartFile file = new MockMultipartFile("file", "fake.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", pdfBytes());
        assertThatThrownBy(() -> util.validateExcel(file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported file type");
    }

    @Test
    void validateExcel_rejectsATextFileRenamedAsXlsx() {
        MockMultipartFile file = new MockMultipartFile("file", "fake.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "not a real workbook".getBytes());
        assertThatThrownBy(() -> util.validateExcel(file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported file type");
    }

    @Test
    void validateExcel_rejectsOversizedFile() {
        byte[] tooLarge = new byte[(int) FileValidationUtil.MAX_FILE_SIZE_BYTES + 1];
        tooLarge[0] = 0x50; tooLarge[1] = 0x4B; tooLarge[2] = 0x03; tooLarge[3] = 0x04;
        MockMultipartFile file = new MockMultipartFile("file", "big.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", tooLarge);
        assertThatThrownBy(() -> util.validateExcel(file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("5MB");
    }

    @Test
    void validateExcel_rejectsEmptyFile() {
        MockMultipartFile file = new MockMultipartFile("file", "empty.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", new byte[0]);
        assertThatThrownBy(() -> util.validateExcel(file)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validate_stillRejectsAnXlsxSubmittedToTheImageDocPath() {
        // The PDF/JPEG/PNG-only validate() must not accidentally start accepting
        // spreadsheets now that DetectedType has XLSX/XLS cases.
        MockMultipartFile file = new MockMultipartFile("file", "employees.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsxBytes());
        assertThatThrownBy(() -> util.validate(file))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("does not match");
    }
}
