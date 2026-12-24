package com.ofps.repository;

import com.ofps.model.NotificationPreference;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface NotificationPreferenceRepository extends JpaRepository<NotificationPreference, Long> {
    List<NotificationPreference> findByEmployeeId(String employeeId);
    Optional<NotificationPreference> findByEmployeeIdAndCategory(String employeeId, NotificationPreference.Category category);
    List<NotificationPreference> findByEmployeeIdInAndCategory(java.util.Collection<String> employeeIds, NotificationPreference.Category category);
}
