package com.weddingflow.guest.internal.domain;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The normalized keys of GST-6 (DATABASE_DESIGN §4.3): Unicode NFKD, combining marks (diacritics)
 * removed, whitespace collapsed to one space, trimmed, lower case; phone keys are the digits
 * only. Computed in Java because PostgreSQL's {@code unaccent} isn't {@code IMMUTABLE}. Used for
 * duplicate detection and the name search, so "Leví" finds "Levi".
 */
public final class NormalizedKeys {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\s]+");
    private static final Pattern NON_DIGITS = Pattern.compile("[^0-9]");

    private NormalizedKeys() {
    }

    /** Any text: NFKD, no marks, one space between words, lower case. {@code null} stays {@code null}. */
    public static String text(String value) {
        if (value == null) {
            return null;
        }
        String decomposed = Normalizer.normalize(value, Normalizer.Form.NFKD);
        String unmarked = MARKS.matcher(decomposed).replaceAll("");
        return SPACES.matcher(unmarked).replaceAll(" ").strip().toLowerCase(Locale.ROOT);
    }

    /** The full name key: first and last name, normalized together. */
    public static String name(String firstName, String lastName) {
        return text(lastName == null ? firstName : firstName + " " + lastName);
    }

    public static String email(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }

    /** Digits only; {@code null} when there are none. */
    public static String phone(String phone) {
        if (phone == null) {
            return null;
        }
        String digits = NON_DIGITS.matcher(phone).replaceAll("");
        return digits.isEmpty() ? null : digits;
    }
}
