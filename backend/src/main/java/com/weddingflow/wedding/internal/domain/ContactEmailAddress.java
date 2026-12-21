package com.weddingflow.wedding.internal.domain;

import java.util.regex.Pattern;

/**
 * The couple's contact email (D-85), sent as the {@code Reply-To} of guest emails (A-09). Stricter
 * than API.md §A4's general rule, because the SMTP transport parses {@code Reply-To} strictly and a
 * bad header would fail a guest's email: the HTML Standard's "valid email address" (what an
 * {@code <input type="email">} accepts: an ASCII dot-atom local part and a dotted host name), without
 * a leading, trailing or doubled dot in the local part, at most 320 characters. Case is kept.
 */
public final class ContactEmailAddress {

    public static final int MAX_LENGTH = 320;

    private static final String LABEL = "[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?";
    private static final Pattern SHAPE = Pattern.compile(
            "[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*@" + LABEL + "(?:\\." + LABEL + ")+");

    private ContactEmailAddress() {
    }

    /** {@code value} is already normalized (trimmed, NFC). */
    public static boolean isValid(String value) {
        return value != null && value.length() <= MAX_LENGTH && SHAPE.matcher(value).matches();
    }
}
