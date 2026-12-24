package com.ofps.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDate;

/**
 * The daily probation sweep. Nobody is confirmed by a date any more (owner, 2026-12-13): the sweep opens the review form for
 * whoever is due, and marks as Terminated those let go at a review once their last working day has passed. Every other status
 * change stays manual.
 */
@Component
public class EmployeeStatusScheduler {

    @Autowired private ProbationReviewService probationReviews;

    @Autowired private InternCompletionService internCompletion;

    /** Daily at 00:15. */
    @Scheduled(cron = "0 15 0 * * ?")
    public void runDaily() {
        run(LocalDate.now());
    }

    /** Testable core: pass the date explicitly. */
    public void run(LocalDate today) {
        if (internCompletion != null) internCompletion.completeDue(today);
        probationReviews.openDue(today);
        probationReviews.closeLeavers(today);
    }
}
