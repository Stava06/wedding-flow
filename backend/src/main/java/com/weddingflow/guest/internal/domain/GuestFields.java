package com.weddingflow.guest.internal.domain;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.shared.FieldErrors;

/**
 * A guest's editable fields (API.md §B4), normalized and validated: {@code firstName} 1–100,
 * {@code lastName} ≤ 100, {@code ageGroup} (default {@code ADULT}), {@code needsSeat} (D-19),
 * {@code email} (§A4), {@code phone} E.164, {@code notes} ≤ 2,000 (multi-line).
 */
public record GuestFields(String firstName, String lastName, AgeGroup ageGroup, boolean needsSeat, String email,
                          String phone, String notes) {

    /** Validates raw input; problems go to {@code errors} under {@code prefix + "/field"}. */
    public static GuestFields of(String firstName, String lastName, AgeGroup ageGroup, Boolean needsSeat, String email,
                                 String phone, String notes, String prefix, FieldErrors errors) {
        AgeGroup age = ageGroup == null ? AgeGroup.ADULT : ageGroup;
        return new GuestFields(
                Fields.required(firstName, prefix + "/firstName", Fields.NAME_MAX, errors),
                Fields.optional(lastName, prefix + "/lastName", Fields.NAME_MAX, false, errors),
                age,
                Fields.needsSeat(age, needsSeat, prefix + "/needsSeat", errors),
                Fields.email(email, prefix + "/email", errors),
                Fields.phone(phone, prefix + "/phone", errors),
                Fields.optional(notes, prefix + "/notes", Fields.NOTES_MAX, true, errors));
    }
}
