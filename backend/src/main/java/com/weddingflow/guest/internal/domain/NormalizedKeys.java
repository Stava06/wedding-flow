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

    /** {@code ck_guest_name_key} and {@code ck_guest_email_key} (DATABASE_DESIGN §4.3), in characters. */
    public static final int NAME_KEY_MAX = 1000;
    public static final int EMAIL_KEY_MAX = 320;

    /**
     * The full name key: first and last name, normalized together. NFKD can expand a character
     * into many (U+FDFA becomes 18), so a valid 100 + 100 character name could pass the column's
     * 1,000-character CHECK; the key is cut to {@value #NAME_KEY_MAX} characters. Two names that
     * differ only after that point share a key, which only affects duplicate warnings and search.
     */
    public static String name(String firstName, String lastName) {
        return cut(text(lastName == null ? firstName : firstName + " " + lastName), NAME_KEY_MAX);
    }

    /** Lower-casing can lengthen a string too (U+0130 becomes two characters), so the key is cut likewise. */
    public static String email(String email) {
        return email == null ? null : cut(email.strip().toLowerCase(Locale.ROOT), EMAIL_KEY_MAX);
    }

    /** At most {@code max} code points (PostgreSQL's {@code char_length}), never splitting a surrogate pair. */
    static String cut(String value, int max) {
        if (value == null || value.codePointCount(0, value.length()) <= max) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, max));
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
