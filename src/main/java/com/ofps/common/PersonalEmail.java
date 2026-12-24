package com.ofps.common;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.regex.Pattern;

/** A person's own address, used once they have left and the company mailbox may be closed. Any provider is accepted. */
public final class PersonalEmail {

    private static final Pattern SHAPE = Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,}$");

    private PersonalEmail() {
    }

    /** Null for blank (nothing on record). Refuses a badly formed address and the work address itself. */
    public static String clean(String entered, String workEmail) {
        if (entered == null || entered.isBlank()) return null;
        String value = entered.trim().toLowerCase(Locale.ROOT);
        if (value.length() > 255 || !SHAPE.matcher(value).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid personal e-mail address.");
        }
        if (workEmail != null && value.equalsIgnoreCase(workEmail.trim())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The personal e-mail must be a different address from the work e-mail.");
        }
        return value;
    }
}
