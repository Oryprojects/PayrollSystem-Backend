package com.ofps.service;

import com.ofps.util.FileValidationUtil;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.UUID;

/**
 * Stores uploaded files on disk under a directory outside the app's static-serving
 * classpath (CLAUDE.md §12: "store outside web root"). Files are written with a random
 * generated name — the client-supplied filename is kept only as metadata, never used
 * to build the on-disk path, so a crafted filename can't escape the upload directory.
 */
@Service
public class FileStorageService {

    private final Path rootDir;
    private final FileValidationUtil fileValidationUtil;

    public FileStorageService(@Value("${app.upload.dir:./uploads}") String uploadDir,
                               FileValidationUtil fileValidationUtil) {
        this.rootDir = Paths.get(uploadDir).toAbsolutePath().normalize();
        this.fileValidationUtil = fileValidationUtil;
        try {
            Files.createDirectories(rootDir);
        } catch (IOException e) {
            throw new IllegalStateException("Could not create upload directory: " + rootDir, e);
        }
    }

    public static class StoredFile {
        public final String storedPath;   // relative to rootDir, safe to persist in DB
        public final String originalFilename;
        public final String contentType;
        public final long sizeBytes;

        public StoredFile(String storedPath, String originalFilename, String contentType, long sizeBytes) {
            this.storedPath = storedPath;
            this.originalFilename = originalFilename;
            this.contentType = contentType;
            this.sizeBytes = sizeBytes;
        }
    }

    /** Validates, then persists the file under {@code <rootDir>/<subDir>/<random>.<ext>}. */
    public StoredFile store(MultipartFile file, String subDir) throws IOException {
        fileValidationUtil.validate(file);

        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "upload";
        String extension = "";
        int dot = originalFilename.lastIndexOf('.');
        if (dot >= 0) extension = originalFilename.substring(dot);

        String generatedName = UUID.randomUUID() + extension;
        Path subDirPath = rootDir.resolve(subDir).normalize();
        if (!subDirPath.startsWith(rootDir)) {
            throw new IllegalArgumentException("Invalid storage subdirectory");
        }
        Files.createDirectories(subDirPath);

        Path target = subDirPath.resolve(generatedName);
        try (var in = file.getInputStream()) {
            Files.copy(in, target);
        }

        String relativePath = rootDir.relativize(target).toString().replace('\\', '/');
        return new StoredFile(relativePath, originalFilename, file.getContentType(), file.getSize());
    }

    /**
     * Same as {@link #store} but from raw bytes instead of a multipart upload — used by
     * {@code DataSeeder} to plant demo files without a real HTTP upload. Skips
     * {@link FileValidationUtil}: callers are trusted, fixed, in-process seed content.
     */
    public StoredFile storeBytes(byte[] content, String originalFilename, String contentType, String subDir) throws IOException {
        String extension = "";
        int dot = originalFilename.lastIndexOf('.');
        if (dot >= 0) extension = originalFilename.substring(dot);

        String generatedName = UUID.randomUUID() + extension;
        Path subDirPath = rootDir.resolve(subDir).normalize();
        if (!subDirPath.startsWith(rootDir)) {
            throw new IllegalArgumentException("Invalid storage subdirectory");
        }
        Files.createDirectories(subDirPath);

        Path target = subDirPath.resolve(generatedName);
        Files.write(target, content);

        String relativePath = rootDir.relativize(target).toString().replace('\\', '/');
        return new StoredFile(relativePath, originalFilename, contentType, content.length);
    }

    /** Overwrites the content at an EXISTING stored path in place — used by {@code DataSeeder}
     *  to upgrade already-seeded demo documents without changing their DB-recorded path/id. */
    public void overwrite(String storedPath, byte[] newContent) throws IOException {
        Path resolved = rootDir.resolve(storedPath).normalize();
        if (!resolved.startsWith(rootDir)) {
            throw new IllegalArgumentException("Invalid stored path");
        }
        Files.write(resolved, newContent);
    }

    /** Reads back a file previously stored via {@link #store}, guarding against path traversal. */
    public byte[] load(String storedPath) throws IOException {
        Path resolved = rootDir.resolve(storedPath).normalize();
        if (!resolved.startsWith(rootDir)) {
            throw new IllegalArgumentException("Invalid stored path");
        }
        if (!Files.exists(resolved)) {
            throw new IOException("File not found: " + storedPath);
        }
        return Files.readAllBytes(resolved);
    }

    /** Best-effort delete — never throws; the DB row's soft-delete is the source of truth. */
    public void delete(String storedPath) {
        try {
            Path resolved = rootDir.resolve(storedPath).normalize();
            if (resolved.startsWith(rootDir)) {
                Files.deleteIfExists(resolved);
            }
        } catch (IOException ignored) {
            // best-effort — the metadata row is already soft-deleted regardless
        }
    }
}
