package com.weddingflow.guest.internal.app;

import java.util.List;
import java.util.UUID;

import com.weddingflow.guest.AgeGroup;

/**
 * Raw guest fields as the client sent them ({@code NewGuest}, API.md §B4). {@code ageGroup} null
 * → {@code ADULT}; {@code needsSeat} null → the D-19 default for the age group; {@code tagIds}
 * null → no tags (create) or unchanged (update); {@code plusOneAllowance} (D-106) null → 0 (create) or
 * unchanged (update).
 */
public record GuestInput(String firstName, String lastName, AgeGroup ageGroup, Boolean needsSeat, String email,
                         String phone, String notes, List<UUID> tagIds, Integer plusOneAllowance) {

    public GuestInput(String firstName, String lastName, AgeGroup ageGroup, Boolean needsSeat, String email,
                      String phone, String notes, List<UUID> tagIds) {
        this(firstName, lastName, ageGroup, needsSeat, email, phone, notes, tagIds, null);
    }
}
