package com.weddingflow.guest.internal.domain;

import com.weddingflow.shared.FieldErrors;

/**
 * A household's editable fields (API.md §B4), normalized and validated: {@code displayName}
 * 1–200, {@code contactEmail} (§A4), {@code contactPhone} E.164, {@code plusOneAllowance} 0–10,
 * {@code notes} ≤ 2,000 (multi-line).
 */
public record HouseholdFields(String displayName, String contactEmail, String contactPhone, int plusOneAllowance,
                              String notes) {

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
