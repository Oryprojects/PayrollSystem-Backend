package com.ofps.service;

import com.ofps.model.NotificationPreference.Category;
import com.ofps.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells the Reporting Manager who approved their reports' pay that the approval has been withdrawn because a figure in it changed
 * ({@link DepartmentReopenedEvent}). Sent after the commit, in a transaction of its own, and never able to undo the change: a notice
 * is only a heads-up, the approval is back to PENDING whether or not it arrives. The title carries "approval", which is what the
 * manager's bell reads to open Payroll Approvals ({@code notificationNav.js}); both texts are cut to fit the 255-character columns
 * a Hibernate-built {@code notifications} table has.
 */
@Component
public class PayrollSignOffNotifier {

    @Autowired private NotificationService notifications;
    @Autowired private UserRepository users;
    @Autowired private PlatformTransactionManager transactionManager;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(DepartmentReopenedEvent event) {
        try {
            TransactionTemplate own = new TransactionTemplate(transactionManager);
            own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            own.executeWithoutResult(status -> tell(event));
        } catch (Exception e) {
            System.err.println("[PayrollSignOffNotifier] could not tell " + event.signedOffBy() + " that " + event.team()
                    + " was reopened: " + e.getMessage());
        }
    }

    void tell(DepartmentReopenedEvent event) {
        String email = users.findByUsername(event.signedOffBy()).map(u -> u.getEmail()).orElse(null);
        if (email == null || email.isBlank()) return;
        notifications.notifyByEmail(email, Category.PAYROLL_PROCESSED,
                CompensationNotifier.fit("Payroll approval reopened — " + event.periodLabel()),
                CompensationNotifier.fit(event.what() + " Your approval (" + event.team() + ") is back to Pending: please check it and approve again."),
                "warning", event.runId().toString());
    }
}
