package com.ofps.service;

import com.ofps.common.Money;
import com.ofps.model.CompensationRequest;
import com.ofps.model.CompensationRequest.Kind;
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
 * The in-app notifications around a compensation request: HR is told when one needs a decision, and the person who made it is told
 * how it was decided. Nobody else: not the employee it is about (HR decides when and how a raise is communicated). Every request
 * needs HR's decision, whatever its size, so HR is told of every one.
 *
 * <p>Sent after the commit of the transaction that caused them ({@link CompensationNotice}), in a transaction of their own: a
 * notification is only a heads-up, so one that cannot be saved must not be able to undo a decision. (A listener that runs after
 * the commit would otherwise join the transaction that has just finished, and what it wrote might never be committed; and one that
 * throws would surface as an error to a caller whose decision HAS been saved. So it opens its own transaction and swallows
 * whatever goes wrong.) Every title starts
 * "Compensation request", which is what the bell dropdown reads to open the right screen ({@code notificationNav.js}); title and
 * message are cut to fit the 255-character columns a Hibernate-built {@code notifications} table has.
 */
@Component
public class CompensationNotifier {

    /** The width of the title and message columns in a notifications table that Hibernate created, less room for the ellipsis. */
    static final int FITS = 250;

    @Autowired private NotificationService notifications;
    @Autowired private UserRepository users;
    @Autowired private PlatformTransactionManager transactionManager;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(CompensationNotice notice) {
        try {
            TransactionTemplate own = new TransactionTemplate(transactionManager);
            own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            own.executeWithoutResult(status -> {
                switch (notice.type()) {
                    case NEEDS_DECISION -> needsDecision(notice.request());
                    case APPROVED -> decided(notice.request(), true);
                    case REJECTED -> decided(notice.request(), false);
                    case WITHDRAWN -> withdrawn(notice.request(), notice.actor());
                }
            });
        } catch (Exception e) {
            System.err.println("[CompensationNotifier] could not send the " + notice.type() + " notice for request #"
                    + notice.request().getId() + ": " + e.getMessage());
        }
    }

    /** The company's compensation pay structure was changed in Settings. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void on(CompensationStructureChange change) {
        try {
            TransactionTemplate own = new TransactionTemplate(transactionManager);
            own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            own.executeWithoutResult(status -> structureChanged(change));
        } catch (Exception e) {
            System.err.println("[CompensationNotifier] could not announce the change to the pay structure: " + e.getMessage());
        }
    }

    /**
     * Tells HR and the other Admins that the pay structure managers' requests are checked against was changed, with who, what and
     * why. Not the person who changed it, who knows. The catch-all category on purpose: no company switch can silence it, because
     * the point is that this change cannot happen unseen. The title starts "Compensation request" so HR's bell opens the queue,
     * where the structure and the last change are shown. The title carries what changed and the message carries who and why, so that
     * the reason is not what gets cut when both have to fit a 255-character column (the queue shows the whole reason).
     */
    public void structureChanged(CompensationStructureChange change) {
        try {
            String actorEmail = users.findByUsername(change.actor()).map(u -> u.getEmail()).orElse(null);
            java.util.Set<String> to = new java.util.LinkedHashSet<>();
            to.addAll(notifications.hrTeamEmails());
            to.addAll(notifications.adminEmails());
            to.remove(normal(actorEmail));
            to.remove("");
            String summary = change.summary().replace(" -> ", " → ");
            String by = change.actor() == null || change.actor().isBlank() ? "An admin" : change.actor();
            for (String email : to) {
                notifications.notifyByEmail(email, Category.GENERAL,
                        fit("Compensation request pay structure changed — " + summary),
                        fit(by + " changed the pay structure that managers' requests are checked against. Reason: " + change.reason()),
                        "warning", null);
            }
        } catch (Exception e) {
            System.err.println("[CompensationNotifier] could not tell HR about the change to the pay structure: " + e.getMessage());
        }
    }

    private static String normal(String email) {
        return email == null ? "" : email.trim().toLowerCase();
    }

    /** A request is waiting for HR/Admin to decide. */
    public void needsDecision(CompensationRequest r) {
        try {
            notifications.notifyHrTeam(Category.APPROVAL_REQUESTS,
                    fit("Compensation request needs approval — " + what(r) + " for " + r.getEmployeeName()),
                    fit(who(r.getCreatedBy()) + " asked for " + describe(r) + " Reason: " + r.getReason()),
                    "info", String.valueOf(r.getId()));
        } catch (Exception e) {
            System.err.println("[CompensationNotifier] could not tell HR about request #" + r.getId() + ": " + e.getMessage());
        }
    }

    /** HR/Admin decided; tell whoever asked. {@code reviewNote} is the rejection reason, or HR's note on an approval. */
    public void decided(CompensationRequest r, boolean approved) {
        try {
            String email = users.findByUsername(r.getCreatedBy()).map(u -> u.getEmail()).orElse(null);
            if (email == null || email.isBlank()) return;
            String note = r.getReviewNote() == null || r.getReviewNote().isBlank() ? "" : " " + (approved ? "Note: " : "Reason: ") + r.getReviewNote();
            notifications.notifyByEmail(email, Category.APPROVAL_REQUESTS,
                    fit("Compensation request " + (approved ? "approved" : "rejected") + " — " + what(r) + " for " + r.getEmployeeName()),
                    fit((approved ? "Approved: " : "Rejected: ") + describe(r) + note),
                    approved ? "success" : "warning", String.valueOf(r.getId()));
        } catch (Exception e) {
            System.err.println("[CompensationNotifier] could not tell the proposer about request #" + r.getId() + ": " + e.getMessage());
        }
    }

    /**
     * The person who asked for a payment took it back after HR had approved it (cancelled it before a run took it, or removed its line
     * from the run). HR answers for everything that is paid, so HR is told that something it approved will not be.
     */
    public void withdrawn(CompensationRequest r, String actor) {
        try {
            notifications.notifyHrTeam(Category.APPROVAL_REQUESTS,
                    fit("Compensation request withdrawn after approval — " + what(r) + " for " + r.getEmployeeName()),
                    fit(who(actor) + " withdrew " + describe(r) + " HR had approved it, so it will not be paid. Asked for because: "
                            + r.getReason()),
                    "warning", String.valueOf(r.getId()));
        } catch (Exception e) {
            System.err.println("[CompensationNotifier] could not tell HR that request #" + r.getId() + " was withdrawn: " + e.getMessage());
        }
    }

    private static String what(CompensationRequest r) {
        return r.getKind() == Kind.INCREMENT ? "raise" : r.getKind().label().toLowerCase();
    }

    private static String describe(CompensationRequest r) {
        String month = PayPeriodCalculator.payMonthLabel(r.getEffectiveFrom());
        if (r.getKind() == Kind.INCREMENT) {
            return "a raise for " + r.getEmployeeName() + " (" + r.getEmployeeId() + ") from ₹" + Money.inr(r.getOldAnnualCtc())
                    + " to ₹" + Money.inr(r.getNewAnnualCtc()) + " a year, from " + month + " pay.";
        }
        return "a " + r.getKind().label().toLowerCase() + " of ₹" + Money.inr(r.getAmount()) + " for " + r.getEmployeeName()
                + " (" + r.getEmployeeId() + ") in " + month + " pay.";
    }

    /** The text cut to fit a 255-character column, ending in an ellipsis when something was left out. */
    static String fit(String text) {
        return text.length() <= FITS ? text : text.substring(0, FITS - 1).stripTrailing() + "…";
    }

    private static String who(String username) {
        return username == null || username.isBlank() ? "A manager" : username;
    }
}
