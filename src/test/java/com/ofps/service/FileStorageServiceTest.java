package com.ofps.service;

import com.ofps.util.FileValidationUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileStorageServiceTest {

    @TempDir
    Path tempDir;

    private FileStorageService newService() {
        return new FileStorageService(tempDir.toString(), new FileValidationUtil());
    }

    private static byte[] pdfBytes() {
        byte[] b = new byte[16];
        b[0] = 0x25; b[1] = 0x50; b[2] = 0x44; b[3] = 0x46;
        return b;
    }

    @Test
    void storeAndLoadRoundTrip() throws Exception {
        FileStorageService service = newService();
        MockMultipartFile file = new MockMultipartFile("file", "proof.pdf", "application/pdf", pdfBytes());

        FileStorageService.StoredFile stored = service.store(file, "investment-proofs");
        assertThat(stored.storedPath).isNotBlank();
        assertThat(stored.originalFilename).isEqualTo("proof.pdf");

        byte[] loaded = service.load(stored.storedPath);
        assertThat(loaded).isEqualTo(pdfBytes());
    }

    @Test
    void rejectsPathTraversalOnLoad() {
        FileStorageService service = newService();
        assertThatThrownBy(() -> service.load("../../../../etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void loadThrowsWhenFileMissing() {
        FileStorageService service = newService();
        assertThatThrownBy(() -> service.load("investment-proofs/does-not-exist.pdf"))
                .isInstanceOf(java.io.IOException.class);
    }

    @Test
    void storedFilenameIsNeverTheClientFilename() throws Exception {
        FileStorageService service = newService();
        MockMultipartFile file = new MockMultipartFile("file", "../evil.pdf", "application/pdf", pdfBytes());
        FileStorageService.StoredFile stored = service.store(file, "investment-proofs");
        assertThat(stored.storedPath).doesNotContain("evil");
        assertThat(stored.storedPath).doesNotContain("..");
    }
}
