package com.ofps.common;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/**
 * One length rule for free-text notes and reasons (rejection reasons, approval notes, flag notes, regime-change reasons...).
 * The screens stop typing at the same number; this is the server side, so a direct API call cannot store a 50,000-character
 * "note". Over the limit it throws a 400 {@link ResponseStatusException}, which GlobalValidationExceptionHandler turns into
 * {@code {"success":false,"message":...}} in every profile.
 *
 * Call it where the text is read off the request, before any {@code try} that catches broad exceptions.
 */
public final class NoteText {

    /** Notes and reasons. Keep in step with frontend/src/utils/textLimits.js (NOTE_MAX_LENGTH). */
    public static final int MAX = 500;
    /** Longer descriptions, such as a support-ticket message. Keep in step with TICKET_MAX_LENGTH in textLimits.js. */
    public static final int LONG_MAX = 2000;

    private NoteText() {}

    /** The trimmed text (null stays null); 400 if it is longer than {@link #MAX}. {@code what} starts the message: "The note". */
    public static String limit(String text, String what) {
        return limit(text, what, MAX);
    }

    public static String limit(String text, String what, int max) {
        if (text == null) return null;
        String t = text.trim();
        if (t.length() > max) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    what + " must be " + max + " characters or fewer (it is " + t.length() + ").");
        }
        return t;
    }
}
