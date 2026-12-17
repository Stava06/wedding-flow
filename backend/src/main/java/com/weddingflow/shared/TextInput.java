package com.weddingflow.shared;

import java.text.Normalizer;

/**
 * String input rules of API.md §A4: trimmed, NFC-normalized, and no C0/C1 control characters
 * except a line feed in the multi-line fields that allow one ({@code notes},
 * {@code dietaryNotes}, {@code invitationMessage}). CR LF is folded into LF first.
 */
public final class TextInput {

    private TextInput() {
    }

    /** Trimmed and NFC-normalized; {@code null} stays {@code null}. */
    public static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String folded = value.replace("\r\n", "\n");
        return Normalizer.normalize(folded, Normalizer.Form.NFC).strip();
    }

    /** True when the value holds a control character that the field doesn't allow. */
    public static boolean hasForbiddenControlCharacters(String value, boolean allowLineFeed) {
        if (value == null) {
            return false;
        }
        return value.codePoints().anyMatch(c -> Character.getType(c) == Character.CONTROL
                && !(allowLineFeed && c == '\n'));
    }
}
