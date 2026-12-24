package com.ofps.service;

import com.ofps.model.EmployeeDocument;
import com.ofps.repository.EmployeeDocumentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class EmployeeDocumentService {

    private static final List<String> VALID_TYPES = List.of(
            "PAN_CARD", "AADHAAR_CARD", "BANK_PROOF", "ADDRESS_PROOF",
            "EDUCATIONAL_CERTIFICATE", "RELIEVING_LETTER", "PHOTOGRAPH", "OTHER");

    /** What HR may give a person, as opposed to what the person uploads about themselves. */
    private static final List<String> ISSUED_TYPES = List.of(
            "FORM_16", "SETTLEMENT_LETTER", "RELIEVING_LETTER", "EXPERIENCE_LETTER", "OTHER");

    @Autowired private EmployeeDocumentRepository repository;
    @Autowired private FileStorageService fileStorageService;
    @Autowired(required = false) private NotificationService notifications;
    /** Used only to read a document again once its row is locked ({@link #getForUpdate}). Null in a unit test. */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;


    public EmployeeDocument upload(String employeeId, String documentType,
                                    MultipartFile file, String notes, String actor) throws IOException {
        if (documentType == null || !VALID_TYPES.contains(documentType.toUpperCase())) {
            throw new IllegalArgumentException("documentType must be one of " + VALID_TYPES);
        }

        FileStorageService.StoredFile stored = fileStorageService.store(file, "employee-documents");

        EmployeeDocument doc = new EmployeeDocument();
        doc.setEmployeeId(employeeId);
        doc.setDocumentType(documentType.toUpperCase());
        doc.setOriginalFilename(stored.originalFilename);
        doc.setStoredPath(stored.storedPath);
        doc.setContentType(stored.contentType);
        doc.setFileSizeBytes(stored.sizeBytes);
        doc.setStatus("DRAFT");
        doc.setNotes(notes);
        doc.setCreatedBy(actor);
        doc.setUpdatedBy(actor);

        return repository.save(doc);
    }

    /** A PDF from HR for one person, kept in the database so both server instances have it. */
    public EmployeeDocument issue(String employeeId, String documentType, MultipartFile file, String actor) throws IOException {
        String type = documentType == null ? "" : documentType.trim().toUpperCase(java.util.Locale.ROOT);
        if (!ISSUED_TYPES.contains(type)) throw new IllegalArgumentException("documentType must be one of " + ISSUED_TYPES);
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("Choose a PDF file.");
        byte[] bytes = file.getBytes();
        if (bytes.length < 5 || !"%PDF-".equals(new String(bytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII))) {
            throw new IllegalArgumentException("Only a PDF file can be issued.");
        }
        String name = file.getOriginalFilename() == null || file.getOriginalFilename().isBlank()
                ? type.toLowerCase(java.util.Locale.ROOT) + ".pdf" : file.getOriginalFilename();

        EmployeeDocument doc = new EmployeeDocument();
        doc.setEmployeeId(employeeId);
        doc.setDocumentType(type);
        doc.setOriginalFilename(name.length() > 200 ? name.substring(name.length() - 200) : name);
        doc.setStoredPath("database");
        doc.setContent(bytes);
        doc.setContentType("application/pdf");
        doc.setFileSizeBytes((long) bytes.length);
        doc.setStatus("ISSUED");
        doc.setCreatedAt(LocalDateTime.now());
        doc.setUpdatedAt(LocalDateTime.now());
        doc.setCreatedBy(actor);
        doc.setUpdatedBy(actor);
        return repository.save(doc);
    }

    public List<EmployeeDocument> listIssued(String employeeId) {
        return listMine(employeeId).stream().filter(d -> "ISSUED".equals(d.getStatus())).toList();
    }

    /** Takes back a document HR issued; nothing a person uploaded can be removed this way. */
    public EmployeeDocument withdraw(Long id, String actor) {
        EmployeeDocument doc = getAny(id);
        if (!"ISSUED".equals(doc.getStatus())) throw new IllegalArgumentException("Document not found");
        doc.setDeletedAt(LocalDateTime.now());
        doc.setUpdatedBy(actor);
        return repository.save(doc);
    }

    public List<EmployeeDocument> listMine(String employeeId) {
        return repository.findByEmployeeIdAndDeletedAtIsNullOrderByCreatedAtDesc(employeeId);
    }

    /** Returns the document only if owned by employeeId; throws otherwise (never leak existence). */
    public EmployeeDocument getOwned(Long id, String employeeId) {
        return repository.findByIdAndEmployeeIdAndDeletedAtIsNull(id, employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Document not found"));
    }

    public byte[] download(Long id, String employeeId) throws IOException {
        EmployeeDocument doc = getOwned(id, employeeId);
        return doc.getContent() != null ? doc.getContent() : fileStorageService.load(doc.getStoredPath());
    }

    public void deleteMine(Long id, String employeeId) {
        EmployeeDocument doc = getOwned(id, employeeId);
        if (!"DRAFT".equals(doc.getStatus()) && !"REJECTED".equals(doc.getStatus())) {
            throw new IllegalStateException("Only DRAFT or REJECTED documents can be deleted");
        }
        doc.setDeletedAt(LocalDateTime.now());
        repository.save(doc);
    }

    /** Locks every DRAFT document for this employee so HR can review them. */
    public List<EmployeeDocument> submitForReview(String employeeId, String actor) {
        List<EmployeeDocument> drafts = repository
                .findByEmployeeIdAndDeletedAtIsNullOrderByCreatedAtDesc(employeeId)
                .stream().filter(d -> "DRAFT".equals(d.getStatus())).toList();
        if (drafts.isEmpty()) {
            throw new IllegalStateException("No draft documents to submit");
        }
        LocalDateTime now = LocalDateTime.now();
        for (EmployeeDocument d : drafts) {
            d.setStatus("SUBMITTED");
            d.setUpdatedBy(actor);
            d.setUpdatedAt(now);
        }
        List<EmployeeDocument> saved = repository.saveAll(drafts);
        if (notifications != null) {
            notifications.notifyHrTeam(com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS,
                    "Document upload submitted for verification — " + notifications.nameAndId(employeeId),
                    notifications.nameAndId(employeeId) + " submitted " + saved.size() + " document"
                            + (saved.size() == 1 ? "" : "s") + " to verify.",
                    "info", null);
        }
        return saved;
    }

    // ── HR review ─────────────────────────────────────────────────────────────

    /** Returns the document regardless of owner — HR is not scoped to one employee. */
    public EmployeeDocument getAny(Long id) {
        return repository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new IllegalArgumentException("Document not found"));
    }

    public List<EmployeeDocument> listForHrQueue(String status) {
        if (status == null || status.isBlank()) {
            return repository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc("SUBMITTED");
        }
        if ("all".equalsIgnoreCase(status)) {
            return repository.findByDeletedAtIsNullOrderByCreatedAtDesc();
        }
        return repository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(status.toUpperCase());
    }

    public byte[] downloadAny(Long id) throws IOException {
        EmployeeDocument doc = getAny(id);
        return doc.getContent() != null ? doc.getContent() : fileStorageService.load(doc.getStoredPath());
    }

    /**
     * The document, row-locked and read again: a decision that waited for another on the same document then sees what it did
     * (Hibernate would otherwise hand back a copy read before the wait) and is refused, not repeated.
     */
    private EmployeeDocument getForUpdate(Long id) {
        EmployeeDocument r = repository.lockById(id)
                .orElseThrow(() -> new IllegalArgumentException("Document not found"));
        if (entityManager != null) entityManager.refresh(r);
        return r;
    }

    @Transactional
    public EmployeeDocument approve(Long id, String reviewer, String note) {
        EmployeeDocument doc = getForUpdate(id);
        if (!"SUBMITTED".equals(doc.getStatus())) {
            throw new IllegalStateException("Only SUBMITTED documents can be approved");
        }
        doc.setStatus("APPROVED");
        doc.setReviewedBy(reviewer);
        doc.setReviewedAt(LocalDateTime.now());
        doc.setReviewNote(note);
        doc.setUpdatedBy(reviewer);
        return repository.save(doc);
    }

    @Transactional
    public EmployeeDocument reject(Long id, String reviewer, String reason) {
        EmployeeDocument doc = getForUpdate(id);
        if (!"SUBMITTED".equals(doc.getStatus())) {
            throw new IllegalStateException("Only SUBMITTED documents can be rejected");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalStateException("A rejection reason is required");
        }
        doc.setStatus("REJECTED");
        doc.setReviewedBy(reviewer);
        doc.setReviewedAt(LocalDateTime.now());
        doc.setReviewNote(reason);
        doc.setUpdatedBy(reviewer);
        return repository.save(doc);
    }
}
