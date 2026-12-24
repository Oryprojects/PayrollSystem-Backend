package com.ofps.repository;

import com.ofps.model.Notification;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface NotificationRepository extends JpaRepository<Notification, Long> {
    List<Notification> findByRecipientIdOrderByCreatedAtDesc(String recipientId);
    List<Notification> findByRecipientIdIgnoreCaseOrderByCreatedAtDesc(String recipientId);
    List<Notification> findByRecipientIdIgnoreCaseAndTypeAndIsReadFalse(String recipientId, String type);
    List<Notification> findByRecipientIdIgnoreCaseAndTypeAndRelatedEntityIdAndIsReadFalse(
            String recipientId, String type, String relatedEntityId);
}
