package com.ofps.service;

import com.ofps.model.InvestmentProofDocument;
import com.ofps.repository.InvestmentProofDocumentRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class InvestmentProofServiceTest {

    @Mock
    private InvestmentProofDocumentRepository repository;
    @Mock
    private FileStorageService fileStorageService;

    @InjectMocks
    private InvestmentProofService service;

    @Test
    void uploadPersistsMetadataFromStorage() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "80c.pdf", "application/pdf", new byte[] { 1 });
        when(fileStorageService.store(eq(file), eq("investment-proofs")))
                .thenReturn(new FileStorageService.StoredFile("investment-proofs/abc.pdf", "80c.pdf", "application/pdf",
                        1L));
        when(repository.save(any(InvestmentProofDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        InvestmentProofDocument saved = service.upload("EMP-001", "2025-26", "80c", file, "LIC receipt", "emp1");

        assertThat(saved.getEmployeeId()).isEqualTo("EMP-001");
        assertThat(saved.getSection()).isEqualTo("80C");
        assertThat(saved.getStatus()).isEqualTo("DRAFT");
        assertThat(saved.getStoredPath()).isEqualTo("investment-proofs/abc.pdf");
        verify(fileStorageService).store(file, "investment-proofs");
    }

    @Test
    void uploadRejectsInvalidSection() {
        MockMultipartFile file = new MockMultipartFile("file", "x.pdf", "application/pdf", new byte[] { 1 });
        assertThatThrownBy(() -> service.upload("EMP-001", "2025-26", "NOT_A_SECTION", file, null, "emp1"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(fileStorageService);
    }

    @Test
    void deleteMineRejectedOnceSubmitted() {
        InvestmentProofDocument doc = new InvestmentProofDocument();
        doc.setId(1L);
        doc.setEmployeeId("EMP-001");
        doc.setStatus("SUBMITTED");
        when(repository.findByIdAndEmployeeIdAndDeletedAtIsNull(1L, "EMP-001")).thenReturn(Optional.of(doc));

        assertThatThrownBy(() -> service.deleteMine(1L, "EMP-001"))
                .isInstanceOf(IllegalStateException.class);
        verify(repository, never()).save(any());
    }

    @Test
    void deleteMineAllowedWhenRejected() {
        InvestmentProofDocument doc = new InvestmentProofDocument();
        doc.setId(1L);
        doc.setEmployeeId("EMP-001");
        doc.setStatus("REJECTED");
        when(repository.findByIdAndEmployeeIdAndDeletedAtIsNull(1L, "EMP-001")).thenReturn(Optional.of(doc));

        service.deleteMine(1L, "EMP-001");

        assertThat(doc.getDeletedAt()).isNotNull();
        verify(repository).save(doc);
    }

    @Test
    void submitForReviewThrowsWhenNoDrafts() {
        when(repository.findByEmployeeIdAndFinancialYearAndDeletedAtIsNullOrderByCreatedAtDesc("EMP-001", "2025-26"))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.submitForReview("EMP-001", "2025-26", "emp1"))
                .isInstanceOf(IllegalStateException.class);
        verify(repository, never()).saveAll(any());
    }

    @Test
    void submitForReviewTransitionsDraftsToSubmitted() {
        InvestmentProofDocument draft = new InvestmentProofDocument();
        draft.setId(1L);
        draft.setStatus("DRAFT");
        InvestmentProofDocument alreadySubmitted = new InvestmentProofDocument();
        alreadySubmitted.setId(2L);
        alreadySubmitted.setStatus("SUBMITTED");
        when(repository.findByEmployeeIdAndFinancialYearAndDeletedAtIsNullOrderByCreatedAtDesc("EMP-001", "2025-26"))
                .thenReturn(List.of(draft, alreadySubmitted));
        when(repository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));

        List<InvestmentProofDocument> result = service.submitForReview("EMP-001", "2025-26", "emp1");

        assertThat(result).hasSize(1);
        assertThat(draft.getStatus()).isEqualTo("SUBMITTED");
        assertThat(alreadySubmitted.getStatus()).isEqualTo("SUBMITTED"); // untouched, already was
    }

    @Test
    void approveRequiresSubmittedStatus() {
        InvestmentProofDocument doc = new InvestmentProofDocument();
        doc.setId(1L);
        doc.setStatus("DRAFT");
        when(repository.lockById(1L)).thenReturn(Optional.of(doc));

        assertThatThrownBy(() -> service.approve(1L, "hr1", "looks good"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void approveSetsReviewFields() {
        InvestmentProofDocument doc = new InvestmentProofDocument();
        doc.setId(1L);
        doc.setStatus("SUBMITTED");
        when(repository.lockById(1L)).thenReturn(Optional.of(doc));
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        InvestmentProofDocument approved = service.approve(1L, "hr1", "looks good");

        assertThat(approved.getStatus()).isEqualTo("APPROVED");
        assertThat(approved.getReviewedBy()).isEqualTo("hr1");
        assertThat(approved.getReviewedAt()).isNotNull();
        assertThat(approved.getReviewNote()).isEqualTo("looks good");
    }

    @Test
    void rejectRejectsBlankReasonWithoutMutatingStatus() {
        InvestmentProofDocument doc = new InvestmentProofDocument();
        doc.setId(1L);
        doc.setStatus("SUBMITTED");
        when(repository.lockById(1L)).thenReturn(Optional.of(doc));

        assertThatThrownBy(() -> service.reject(1L, "hr1", "  "))
                .isInstanceOf(IllegalStateException.class);
        // Must still be SUBMITTED — a rejected-with-no-reason document must remain
        // reviewable, not get stuck REJECTED with no recorded reason (see the bug this
        // pins: ApprovalHistoryService's own reason check ran too late, after the
        // service had already flipped status to REJECTED).
        assertThat(doc.getStatus()).isEqualTo("SUBMITTED");
        verify(repository, never()).save(any());
    }

    @Test
    void rejectSetsReviewFields() {
        InvestmentProofDocument doc = new InvestmentProofDocument();
        doc.setId(1L);
        doc.setStatus("SUBMITTED");
        when(repository.lockById(1L)).thenReturn(Optional.of(doc));
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        InvestmentProofDocument rejected = service.reject(1L, "hr1", "blurry scan");

        assertThat(rejected.getStatus()).isEqualTo("REJECTED");
        assertThat(rejected.getReviewNote()).isEqualTo("blurry scan");
    }

    @Test
    void listForHrQueueDefaultsToSubmitted() {
        service.listForHrQueue(null);
        verify(repository).findByStatusAndDeletedAtIsNullOrderByCreatedAtDesc("SUBMITTED");
    }

    @Test
    void listForHrQueueAllReturnsEverything() {
        service.listForHrQueue("all");
        verify(repository).findByDeletedAtIsNullOrderByCreatedAtDesc();
    }

    @Test
    void deleteMineSoftDeletesDraft() {
        InvestmentProofDocument doc = new InvestmentProofDocument();
        doc.setId(1L);
        doc.setEmployeeId("EMP-001");
        doc.setStatus("DRAFT");
        when(repository.findByIdAndEmployeeIdAndDeletedAtIsNull(1L, "EMP-001")).thenReturn(Optional.of(doc));

        service.deleteMine(1L, "EMP-001");

        assertThat(doc.getDeletedAt()).isNotNull();
        verify(repository).save(doc);
    }

    @Test
    void getOwnedThrowsWhenNotOwner() {
        when(repository.findByIdAndEmployeeIdAndDeletedAtIsNull(1L, "EMP-002")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getOwned(1L, "EMP-002"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
