package com.ofps.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class EmployeeStatusSchedulerTest {

    @Test
    @DisplayName("the daily run opens the reviews that are due and closes the leavers; it confirms nobody by date")
    void dailyRun_opensReviewsAndClosesLeavers() {
        ProbationReviewService reviews = mock(ProbationReviewService.class);
        EmployeeStatusScheduler scheduler = new EmployeeStatusScheduler();
        ReflectionTestUtils.setField(scheduler, "probationReviews", reviews);
        LocalDate today = LocalDate.of(2026, 8, 20);

        scheduler.run(today);

        verify(reviews).openDue(today);
        verify(reviews).closeLeavers(today);
        verifyNoMoreInteractions(reviews);
    }
}
