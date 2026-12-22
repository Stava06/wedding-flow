package com.weddingflow.guest.internal.app;

/**
 * Raw household fields as the client sent them (API.md §B4); {@link HouseholdService} validates
 * them. For a merge patch the web layer fills the absent members from the current household.
 */
public record HouseholdInput(String displayName, String contactEmail, String contactPhone,
                             Integer plusOneAllowance, String notes) {

    /** Never the name, contact or notes (personal data, HLD §9.1): which of them are set only. */
    @Override
    public String toString() {
        return "HouseholdInput[displayName=" + Redacted.mark(displayName) + ", contactEmail="
                + Redacted.mark(contactEmail) + ", contactPhone=" + Redacted.mark(contactPhone)
                + ", plusOneAllowance=" + plusOneAllowance + ", notes=" + Redacted.mark(notes) + "]";
    }
}
