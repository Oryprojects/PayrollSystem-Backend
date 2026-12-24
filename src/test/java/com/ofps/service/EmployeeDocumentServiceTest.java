package com.ofps.service;

import com.ofps.model.EmployeeDocument;
import com.ofps.repository.EmployeeDocumentRepository;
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
class EmployeeDocumentServiceTest {

    @Mock private EmployeeDocumentRepository repository;
    @Mock private FileStorageService fileStorageService;

    @InjectMocks private EmployeeDocumentService service;

    @Test
    void uploadPersistsMetadataFromStorage() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "pan.pdf", "application/pdf", new byte[]{1});
        when(fileStorageService.store(eq(file), eq("employee-documents")))
                .thenReturn(new FileStorageService.StoredFile("employee-documents/abc.pdf", "pan.pdf", "application/pdf", 1L));
        when(repository.save(any(EmployeeDocument.class))).thenAnswer(inv -> inv.getArgument(0));

        EmployeeDocument saved = service.upload("EMP-001", "pan_card", file, "primary PAN", "emp1");

        assertThat(saved.getEmployeeId()).isEqualTo("EMP-001");
        assertThat(saved.getDocumentType()).isEqualTo("PAN_CARD");
        assertThat(saved.getStatus()).isEqualTo("DRAFT");
        verify(fileStorageService).store(file, "employee-documents");
    }

    @Test
    void uploadRejectsInvalidDocumentType() {
        MockMultipartFile file = new MockMultipartFile("file", "x.pdf", "application/pdf", new byte[]{1});
        assertThatThrownBy(() -> service.upload("EMP-001", "NOT_A_TYPE", file, null, "emp1"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(fileStorageService);
    }

    @Test
    void deleteMineRejectedOnceSubmitted() {
        EmployeeDocument doc = new EmployeeDocument();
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
        EmployeeDocument doc = new EmployeeDocument();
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
        when(repository.findByEmployeeIdAndDeletedAtIsNullOrderByCreatedAtDesc("EMP-001"))
                .thenReturn(List.of());

        assertThatThrownBy(() -> service.submitForReview("EMP-001", "emp1"))
                .isInstanceOf(IllegalStateException.class);
        verify(repository, never()).saveAll(any());
    }

    @Test
    void submitForReviewTransitionsDraftsToSubmitted() {
        EmployeeDocument draft = new EmployeeDocument();
        draft.setId(1L);
        draft.setStatus("DRAFT");
        when(repository.findByEmployeeIdAndDeletedAtIsNullOrderByCreatedAtDesc("EMP-001"))
                .thenReturn(List.of(draft));
        when(repository.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));

        List<EmployeeDocument> result = service.submitForReview("EMP-001", "emp1");

        assertThat(result).hasSize(1);
        assertThat(draft.getStatus()).isEqualTo("SUBMITTED");
    }

    @Test
    void approveRequiresSubmittedStatus() {
        EmployeeDocument doc = new EmployeeDocument();
        doc.setId(1L);
        doc.setStatus("DRAFT");
        when(repository.lockById(1L)).thenReturn(Optional.of(doc));

        assertThatThrownBy(() -> service.approve(1L, "hr1", "ok"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void approveSetsReviewFields() {
        EmployeeDocument doc = new EmployeeDocument();
        doc.setId(1L);
        doc.setStatus("SUBMITTED");
        when(repository.lockById(1L)).thenReturn(Optional.of(doc));
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        EmployeeDocument approved = service.approve(1L, "hr1", "ok");

        assertThat(approved.getStatus()).isEqualTo("APPROVED");
        assertThat(approved.getReviewedBy()).isEqualTo("hr1");
        assertThat(approved.getReviewedAt()).isNotNull();
    }

    @Test
    void rejectRejectsBlankReasonWithoutMutatingStatus() {
        EmployeeDocument doc = new EmployeeDocument();
        doc.setId(1L);
        doc.setStatus("SUBMITTED");
        when(repository.lockById(1L)).thenReturn(Optional.of(doc));

        assertThatThrownBy(() -> service.reject(1L, "hr1", null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(doc.getStatus()).isEqualTo("SUBMITTED");
        verify(repository, never()).save(any());
    }

    @Test
    void rejectSetsReviewFields() {
        EmployeeDocument doc = new EmployeeDocument();
        doc.setId(1L);
        doc.setStatus("SUBMITTED");
        when(repository.lockById(1L)).thenReturn(Optional.of(doc));
        when(repository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        EmployeeDocument rejected = service.reject(1L, "hr1", "blurry scan");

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
}
