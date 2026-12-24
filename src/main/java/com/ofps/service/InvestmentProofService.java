package com.ofps.service;

import com.ofps.model.InvestmentProofDocument;
import com.ofps.repository.InvestmentProofDocumentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.List;

@Service
public class InvestmentProofService {

    private static final List<String> VALID_SECTIONS =
            List.of("80C", "80D", "HRA", "NPS_80CCD", "HOME_LOAN_24B", "80E", "OTHER");

    @Autowired private InvestmentProofDocumentRepository repository;
    @Autowired private FileStorageService fileStorageService;
    @Autowired(required = false) private NotificationService notifications;
    /** Used only to read a proof again once its row is locked ({@link #getForUpdate}). Null in a unit test. */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;


    public InvestmentProofDocument upload(String employeeId, String financialYear, String section,
                                           MultipartFile file, String notes, String actor) throws IOException {
        if (financialYear == null || financialYear.isBlank()) {
            throw new IllegalArgumentException("financialYear is required");
        }
        if (section == null || !VALID_SECTIONS.contains(section.toUpperCase())) {
            throw new IllegalArgumentException("section must be one of " + VALID_SECTIONS);
        }

        FileStorageService.StoredFile stored = fileStorageService.store(file, "investment-proofs");

        InvestmentProofDocument doc = new InvestmentProofDocument();
        doc.setEmployeeId(employeeId);
        doc.setFinancialYear(financialYear);
        doc.setSection(section.toUpperCase());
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

    public List<InvestmentProofDocument> listMine(String employeeId, String financialYear) {
        return repository.findByEmployeeIdAndFinancialYearAndDeletedAtIsNullOrderByCreatedAtDesc(
                employeeId, financialYear);
    }

    public List<InvestmentProofDocument> listForHr(String employeeId, String financialYear) {
        return repository.findByEmployeeIdAndFinancialYearAndDeletedAtIsNullOrderByCreatedAtDesc(
                employeeId, financialYear);
    }

    /** Returns the document only if owned by employeeId; throws otherwise (never leak existence). */
    public InvestmentProofDocument getOwned(Long id, String employeeId) {
        return repository.findByIdAndEmployeeIdAndDeletedAtIsNull(id, employeeId)
                .orElseThrow(() -> new IllegalArgumentException("Document not found"));
    }

    public byte[] download(Long id, String employeeId) throws IOException {
        InvestmentProofDocument doc = getOwned(id, employeeId);
        return fileStorageService.load(doc.getStoredPath());
    }

    public void deleteMine(Long id, String employeeId) {
        InvestmentProofDocument doc = getOwned(id, employeeId);
        if (!"DRAFT".equals(doc.getStatus()) && !"REJECTED".equals(doc.getStatus())) {
            throw new IllegalStateException("Only DRAFT or REJECTED proofs can be deleted");
        }
        doc.setDeletedAt(LocalDateTime.now());
        repository.save(doc);
    }

    /** Locks every DRAFT proof for this employee/FY so HR can review them. */
    public List<InvestmentProofDocument> submitForReview(String employeeId, String financialYear, String actor) {
        List<InvestmentProofDocument> drafts = repository
                .findByEmployeeIdAndFinancialYearAndDeletedAtIsNullOrderByCreatedAtDesc(employeeId, financialYear)
                .stream().filter(d -> "DRAFT".equals(d.getStatus())).toList();
        if (drafts.isEmpty()) {
            throw new IllegalStateException("No draft proofs to submit for FY " + financialYear);
        }
        LocalDateTime now = LocalDateTime.now();
        for (InvestmentProofDocument d : drafts) {
            d.setStatus("SUBMITTED");
            d.setUpdatedBy(actor);
            d.setUpdatedAt(now);
        }
        List<InvestmentProofDocument> saved = repository.saveAll(drafts);
        if (notifications != null) {
            notifications.notifyHrTeam(com.ofps.model.NotificationPreference.Category.APPROVAL_REQUESTS,
                    "Investment proofs submitted for review — " + notifications.nameAndId(employeeId),
                    notifications.nameAndId(employeeId) + " submitted " + saved.size() + " investment proof"
                            + (saved.size() == 1 ? "" : "s") + " for FY " + financialYear + " to verify.",
                    "info", null);
        }
        return saved;
    }

    // ── HR review ─────────────────────────────────────────────────────────────

    /** Returns the document regardless of owner — HR is not scoped to one employee. */
    public InvestmentProofDocument getAny(Long id) {
        return repository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new IllegalArgumentException("Document not found"));
    }

    public List<InvestmentProofDocument> listForHrQueue(String status) {
        if (status == null || status.isBlank()) {
            return repository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc("SUBMITTED");
        }
        if ("all".equalsIgnoreCase(status)) {
            return repository.findByDeletedAtIsNullOrderByCreatedAtDesc();
        }
        return repository.findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc(status.toUpperCase());
    }

    public byte[] downloadAny(Long id) throws IOException {
        InvestmentProofDocument doc = getAny(id);
        return fileStorageService.load(doc.getStoredPath());
    }

    /**
     * The proof, row-locked and read again: a decision that waited for another on the same proof then sees what it did
     * (Hibernate would otherwise hand back a copy read before the wait) and is refused, not repeated.
     */
    private InvestmentProofDocument getForUpdate(Long id) {
        InvestmentProofDocument r = repository.lockById(id)
                .orElseThrow(() -> new IllegalArgumentException("Document not found"));
        if (entityManager != null) entityManager.refresh(r);
        return r;
    }

    @Transactional
    public InvestmentProofDocument approve(Long id, String reviewer, String note) {
        InvestmentProofDocument doc = getForUpdate(id);
        if (!"SUBMITTED".equals(doc.getStatus())) {
            throw new IllegalStateException("Only SUBMITTED proofs can be approved");
        }
        doc.setStatus("APPROVED");
        doc.setReviewedBy(reviewer);
        doc.setReviewedAt(LocalDateTime.now());
        doc.setReviewNote(note);
        doc.setUpdatedBy(reviewer);
        return repository.save(doc);
    }

    @Transactional
    public InvestmentProofDocument reject(Long id, String reviewer, String reason) {
        InvestmentProofDocument doc = getForUpdate(id);
        if (!"SUBMITTED".equals(doc.getStatus())) {
            throw new IllegalStateException("Only SUBMITTED proofs can be rejected");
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
