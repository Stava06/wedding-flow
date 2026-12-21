package com.weddingflow.guest.internal.domain;

import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.TextInput;

/**
 * A household's editable fields (API.md §B4), normalized and validated: {@code displayName}
 * 1–200, {@code contactEmail} (§A4), {@code contactPhone} E.164, {@code plusOneAllowance} 0–10,
 * {@code notes} ≤ 2,000 (multi-line).
 */
public record HouseholdFields(String displayName, String contactEmail, String contactPhone, int plusOneAllowance,
                              String notes) {

    /**
     * D-112: the automatic name of a solo guest's household, "First Last" (or the first name
     * alone), from the guest's names as stored (trimmed, NFC). Two 100-character names can exceed
     * the 200-character limit: the name is then cut at 200, never between a surrogate pair. Creating
     * a household for one guest without a name uses it, and renaming that guest renames the
     * household while it still carries it and has no other member. {@code null} without a first name.
     */
    public static String nameFor(String firstName, String lastName) {
        String first = TextInput.normalize(firstName);
        if (first == null || first.isEmpty()) {
            return null;
        }
        String last = TextInput.normalize(lastName);
        String name = last == null || last.isEmpty() ? first : first + " " + last;
        if (name.length() <= Fields.HOUSEHOLD_NAME_MAX) {
            return name;
        }
        int end = Fields.HOUSEHOLD_NAME_MAX;
        if (Character.isHighSurrogate(name.charAt(end - 1))) {
            end--;
        }
        return name.substring(0, end).strip();
    }

    /** The same fields with another display name. */
    public HouseholdFields withDisplayName(String name) {
        return new HouseholdFields(name, contactEmail, contactPhone, plusOneAllowance, notes);
    }

    /** Validates raw input; problems go to {@code errors} under {@code prefix + "/field"}. */
    public static HouseholdFields of(String displayName, String contactEmail, String contactPhone,
                                     Integer plusOneAllowance, String notes, String prefix, FieldErrors errors) {
        return new HouseholdFields(
                Fields.required(displayName, prefix + "/displayName", Fields.HOUSEHOLD_NAME_MAX, errors),
                Fields.email(contactEmail, prefix + "/contactEmail", errors),
                Fields.phone(contactPhone, prefix + "/contactPhone", errors),
                Fields.allowance(plusOneAllowance, prefix + "/plusOneAllowance", errors),
                Fields.optional(notes, prefix + "/notes", Fields.NOTES_MAX, true, errors));
    }
}
