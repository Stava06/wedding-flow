package com.weddingflow.guest.internal.app;

/**
 * Raw household fields as the client sent them (API.md §B4); {@link HouseholdService} validates
 * them. For a merge patch the web layer fills the absent members from the current household.
 */
public record HouseholdInput(String displayName, String contactEmail, String contactPhone,
                             Integer plusOneAllowance, String notes) {
}
