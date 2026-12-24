package com.ofps.repository;

import com.ofps.model.SalaryRevision;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface SalaryRevisionRepository extends JpaRepository<SalaryRevision, Long> {
    List<SalaryRevision> findByEmployeeIdOrderByChangedAtDesc(String employeeId);

    /** The log row an approved increment wrote (source INCREMENT, request_id = the increment), if it is still there. */
    Optional<SalaryRevision> findFirstByRequestIdAndSourceOrderByIdDesc(Long requestId, String source);

    /** The first change of the given source that takes effect in a pay month after {@code cycleStart}, if any. */
    Optional<SalaryRevision> findFirstByEmployeeIdAndSourceAndDeletedAtIsNullAndEffectiveFromAfterOrderByEffectiveFromAsc(
            String employeeId, String source, java.time.LocalDate cycleStart);

    /** The earliest change of the given source for anyone: when the company's re-working took effect. */
    Optional<SalaryRevision> findFirstBySourceAndEffectiveFromIsNotNullOrderByEffectiveFromAsc(String source);
}
