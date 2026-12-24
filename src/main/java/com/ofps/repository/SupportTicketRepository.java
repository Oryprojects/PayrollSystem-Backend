package com.ofps.repository;

import com.ofps.model.SupportTicket;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SupportTicketRepository extends JpaRepository<SupportTicket, Long> {
    List<SupportTicket> findByEmployeeIdOrderByCreatedAtDesc(String employeeId);
    List<SupportTicket> findByEmployeeIdIgnoreCaseOrderByCreatedAtDesc(String employeeId);
    List<SupportTicket> findByStatusInOrderByCreatedAtDesc(List<String> statuses);
    List<SupportTicket> findByCategoryInOrderByCreatedAtDesc(List<String> categories);
    List<SupportTicket> findByStatusInAndCategoryInOrderByCreatedAtDesc(List<String> statuses, List<String> categories);
    List<SupportTicket> findAllByOrderByCreatedAtDesc();
}
