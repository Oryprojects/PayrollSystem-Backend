package com.ofps.util;

import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * Manual magic-byte sniffing for uploaded files — no Tika/Commons-IO dependency exists
 * in this repo (pom.xml), so this hand-rolls the allow-list CLAUDE.md §12 asks for
 * (type/size/content-sniff) rather than trusting the client-declared content-type or
 * filename extension alone.
 */
@Component
public class FileValidationUtil {

    public static final long MAX_FILE_SIZE_BYTES = 5L * 1024 * 1024; // 5MB, mirrors application.properties

    private static final byte[] PDF_MAGIC = {0x25, 0x50, 0x44, 0x46}; // %PDF
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 0x50, 0x4E, 0x47};
    // .xlsx (OOXML) is a ZIP container; .xls (legacy) is OLE2 Compound File Binary.
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};
    private static final byte[] OLE2_MAGIC = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};

    public enum DetectedType { PDF, JPEG, PNG, XLSX, XLS, UNKNOWN }

    /** Throws IllegalArgumentException with a user-facing reason if the file fails validation. */
    public void validate(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("No file provided");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("File exceeds the 5MB size limit");
        }

        byte[] header = new byte[8];
        int read;
        try (var in = file.getInputStream()) {
            read = in.read(header);
        }
        if (read < 4) {
            throw new IllegalArgumentException("File is empty or too small to be a valid document");
        }

        DetectedType detected = sniff(header);
        if (detected == DetectedType.UNKNOWN) {
            throw new IllegalArgumentException("Unsupported file type — only PDF, JPEG and PNG are accepted");
        }

        String contentType = file.getContentType();
        String filename = file.getOriginalFilename() != null ? file.getOriginalFilename().toLowerCase() : "";
        boolean typeMatches = switch (detected) {
            case PDF -> (contentType == null || contentType.contains("pdf")) && (filename.isEmpty() || filename.endsWith(".pdf"));
            case JPEG -> (contentType == null || contentType.contains("jpeg") || contentType.contains("jpg"))
                    && (filename.isEmpty() || filename.endsWith(".jpg") || filename.endsWith(".jpeg"));
            case PNG -> (contentType == null || contentType.contains("png")) && (filename.isEmpty() || filename.endsWith(".png"));
            case XLSX, XLS, UNKNOWN -> false;
        };
        if (!typeMatches) {
            throw new IllegalArgumentException(
                    "Declared file type does not match its actual content — upload rejected");
        }
    }

    /**
     * QA bug found 2026-08-21 (Final Phase security review): the bulk employee-import,
     * payroll-import, and attendance-Excel-import endpoints all parsed the raw upload
     * stream directly (`WorkbookFactory.create(is)` / `new XSSFWorkbook(is)`) with none
     * of the magic-byte/size validation InvestmentProof and EmployeeDocument uploads
     * already have — an inconsistency in file-upload security controls across the app,
     * not just a missing feature. Mitigated somewhat by the global 5MB cap and these
     * endpoints already requiring HR/ADMIN auth, but a malicious/malformed file (zip-bomb,
     * a crafted OOXML package) still reaches Apache POI unchecked. This validates the
     * container-format magic bytes (ZIP for .xlsx, OLE2 for legacy .xls) before the file
     * is ever handed to POI — it can't verify the workbook's internal structure is sane
     * (that's POI's job, and still bounded by the size cap), only that the upload is
     * genuinely a spreadsheet container and not something else entirely.
     */
    public void validateExcel(MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("No file provided");
        }
        if (file.getSize() > MAX_FILE_SIZE_BYTES) {
            throw new IllegalArgumentException("File exceeds the 5MB size limit");
        }

        byte[] header = new byte[8];
        int read;
        try (var in = file.getInputStream()) {
            read = in.read(header);
        }
        if (read < 4) {
            throw new IllegalArgumentException("File is empty or too small to be a valid spreadsheet");
        }

        DetectedType detected = sniff(header);
        if (detected != DetectedType.XLSX && detected != DetectedType.XLS) {
            throw new IllegalArgumentException("Unsupported file type — only Excel (.xlsx/.xls) files are accepted");
        }
    }

    private DetectedType sniff(byte[] header) {
        if (startsWith(header, PDF_MAGIC)) return DetectedType.PDF;
        if (startsWith(header, JPEG_MAGIC)) return DetectedType.JPEG;
        if (startsWith(header, PNG_MAGIC)) return DetectedType.PNG;
        if (startsWith(header, ZIP_MAGIC)) return DetectedType.XLSX;
        if (startsWith(header, OLE2_MAGIC)) return DetectedType.XLS;
        return DetectedType.UNKNOWN;
    }

    private boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) return false;
        }
        return true;
    }
}
