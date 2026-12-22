package com.weddingflow.guest.internal.app;

import java.util.List;
import java.util.UUID;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.internal.domain.GuestRelations;

/**
 * Raw guest fields as the client sent them ({@code NewGuest}, API.md §B4). {@code ageGroup} null
 * → {@code ADULT}; {@code needsSeat} null → the D-19 default for the age group; {@code tagIds}
 * null → no tags (create) or unchanged (update); {@code plusOneAllowance} (D-106) null → 0 (create) or
 * unchanged (update); {@code relations} (D-116) null → none set (create) or unchanged (update).
 */
public record GuestInput(String firstName, String lastName, AgeGroup ageGroup, Boolean needsSeat, String email,
                         String phone, String notes, List<UUID> tagIds, Integer plusOneAllowance,
                         GuestRelations relations) {

    public GuestInput(String firstName, String lastName, AgeGroup ageGroup, Boolean needsSeat, String email,
                      String phone, String notes, List<UUID> tagIds, Integer plusOneAllowance) {
        this(firstName, lastName, ageGroup, needsSeat, email, phone, notes, tagIds, plusOneAllowance, null);
    }

    public GuestInput(String firstName, String lastName, AgeGroup ageGroup, Boolean needsSeat, String email,
                      String phone, String notes, List<UUID> tagIds) {
        this(firstName, lastName, ageGroup, needsSeat, email, phone, notes, tagIds, null, null);
    }

    /** Never the name, email, phone or notes (personal data, HLD §9.1): which of them are set only. */
    @Override
    public String toString() {
        return "GuestInput[firstName=" + Redacted.mark(firstName) + ", lastName=" + Redacted.mark(lastName)
                + ", ageGroup=" + ageGroup + ", needsSeat=" + needsSeat + ", email=" + Redacted.mark(email)
                + ", phone=" + Redacted.mark(phone) + ", notes=" + Redacted.mark(notes) + ", tagIds=" + tagIds
                + ", plusOneAllowance=" + plusOneAllowance + ", relations=" + relations + "]";
    }
}
