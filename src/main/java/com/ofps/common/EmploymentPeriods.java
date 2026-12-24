package com.ofps.common;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;

/**
 * The lengths an internship and a probation can have, in months. One list for the screens to offer and the server to accept, so a
 * direct call cannot store a length the dropdown never shows.
 *
 * <p>An internship is 1, 2, 3, 6, 9 or 12 months and is 3 unless someone chooses otherwise. Probation is the same list plus 0, which
 * means "not applicable" (the person goes straight to Active), and is 6 unless someone chooses otherwise. The probation of an intern
 * starts the day they are made Full-Time; before that there is none.
 */
public final class EmploymentPeriods {

    private EmploymentPeriods() {}

    public static final List<Integer> INTERNSHIP_MONTHS = List.of(1, 2, 3, 6, 9, 12);
    public static final List<Integer> PROBATION_MONTHS = List.of(0, 1, 2, 3, 6, 9, 12);

    public static final int DEFAULT_INTERNSHIP_MONTHS = 3;
    public static final int DEFAULT_PROBATION_MONTHS = 6;

    /** {@code months} when it is a length an internship can have; null stays null (nothing chosen); anything else is a 400. */
    public static Integer checkInternship(Integer months) {
        if (months == null) return null;
        if (!INTERNSHIP_MONTHS.contains(months)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An internship can be 1, 2, 3, 6, 9 or 12 months.");
        }
        return months;
    }

    /** {@code months} when it is a length a probation can have (0 is "not applicable"); null stays null; anything else is a 400. */
    public static Integer checkProbation(Integer months) {
        if (months == null) return null;
        if (!PROBATION_MONTHS.contains(months)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Probation can be not applicable, 1, 2, 3, 6, 9 or 12 months.");
        }
        return months;
    }

    /** The day a period of {@code months} that starts on {@code start} ends; a day the month lacks falls back to its last day. */
    public static LocalDate endOf(LocalDate start, int months) {
        return start == null ? null : start.plusMonths(months);
    }
}
