package com.ofps.common;

/**
 * An employee's name is kept as a first name and a last name (surname), with the full name beside them for every screen,
 * sheet and payslip that prints one. A new employee's ID is made from the two initials.
 *
 * <p>A last name of one letter is a surname initial: kept as the last name, and left out of the full name (owner: names are
 * printed without initials).
 */
public final class PersonName {

    private PersonName() {}

    /** A first and a last name; either may be "". */
    public record Parts(String first, String last) {}

    /** Stray spaces removed; "" for none. */
    public static String clean(String s) {
        return s == null ? "" : s.trim().replaceAll("\\s+", " ");
    }

    public static String full(String first, String last) {
        return isInitial(last) && !clean(first).isEmpty() ? clean(first) : clean(clean(first) + " " + clean(last));
    }

    /** One letter: an initial rather than a surname written out. */
    public static boolean isInitial(String last) {
        String s = clean(last);
        return s.length() == 1 && Character.isLetter(s.charAt(0));
    }

    /** A name typed as one: the last word is the last name; a single word is a first name only. */
    public static Parts split(String fullName) {
        String full = clean(fullName);
        int cut = full.lastIndexOf(' ');
        return cut < 0 ? new Parts(full, "") : new Parts(full.substring(0, cut), full.substring(cut + 1));
    }

    /**
     * The parts of a full name that was changed as one: the last name on record stays if the new name still ends with it,
     * otherwise the whole of it is the first name, rather than guessing which word is the surname.
     */
    public static Parts follow(String fullName, String lastOnRecord) {
        String full = clean(fullName);
        String last = clean(lastOnRecord);
        if (!last.isEmpty() && full.toLowerCase().endsWith(" " + last.toLowerCase())) {
            int cut = full.length() - last.length();
            return new Parts(full.substring(0, cut - 1), full.substring(cut));
        }
        // an initial is never part of the full name, so a changed name cannot be expected to end with it
        return new Parts(full, isInitial(last) ? last : "");
    }

    /** The first letter of a name, as a capital; "" when it has none. */
    public static String initial(String name) {
        return clean(name).chars()
                .filter(c -> (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z'))
                .findFirst().stream()
                .mapToObj(c -> String.valueOf(Character.toUpperCase((char) c)))
                .findFirst().orElse("");
    }
}
