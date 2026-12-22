package com.weddingflow.invitation.internal.app;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.guest.GuestOrigin;
import com.weddingflow.wedding.PublicWeddingDetails;

/**
 * The public RSVP page (API.md §B7 {@code RsvpPage}): built only from the resolved household (RSVP-2).
 * No contact details, notes of the couple or other households; ids are the members' guest ids
 * and the meal option ids only. {@code plusOneAllowance} is what the form may still use (erased
 * plus-ones keep their slot). {@code confirmationEmailSent} is empty on {@code GET} (G-7).
 */
public record RsvpPage(PublicWeddingDetails wedding, boolean closed, Optional<LocalDate> deadline,
                       String householdName, int plusOneAllowance, long rsvpVersion, List<Member> members,
                       List<MealOption> mealOptions, Optional<Boolean> confirmationEmailSent, Scope scope) {

    /**
     * D-106: {@code HOUSEHOLD} = the household's link (everyone); {@code PERSONAL} = one adult's own
     * link: {@code members} are that person and the plus-ones they brought, {@code householdName}
     * is the person's own name (the household's name may name other members), and
     * {@code plusOneAllowance} and {@code rsvpVersion} are the person's.
     */
    public enum Scope { HOUSEHOLD, PERSONAL }

    /**
     * {@code plusOneAllowance}: D-106, how many plus-ones this member may bring (still free slots
     * counting erased ones as used); {@code broughtByGuestId}: a plus-one's bringer, empty for the
     * household pool's plus-ones and for everyone else.
     */
    public record Member(UUID guestId, String firstName, Optional<String> lastName, AgeGroup ageGroup,
                         GuestOrigin origin, Optional<Answer> answer, int plusOneAllowance,
                         Optional<UUID> broughtByGuestId) {

        /** Never the name (personal data, HLD §9.1). */
        @Override
        public String toString() {
            return "Member[guestId=" + guestId + ", ageGroup=" + ageGroup + ", origin=" + origin + ", answer="
                    + answer + ", plusOneAllowance=" + plusOneAllowance + ", broughtByGuestId=" + broughtByGuestId
                    + "]";
        }
    }

    public record Answer(boolean attending, Optional<UUID> mealOptionId, Optional<String> dietaryNotes) {

        /** Never the dietary notes (health-adjacent personal data, D-57). */
        @Override
        public String toString() {
            return "Answer[attending=" + attending + ", mealOptionId=" + mealOptionId + ", dietaryNotes="
                    + (dietaryNotes.isPresent() ? "[redacted]" : "[none]") + "]";
        }
    }

    /** {@code retired}: no longer offered, listed only because a member's saved answer keeps it (WED-5). */
    public record MealOption(UUID id, String name, boolean retired) {
    }

    /** Never the household's name (it names the guests) or the members' names (HLD §9.1). */
    @Override
    public String toString() {
        return "RsvpPage[closed=" + closed + ", deadline=" + deadline + ", householdName=[redacted]"
                + ", plusOneAllowance=" + plusOneAllowance + ", rsvpVersion=" + rsvpVersion + ", members=" + members
                + ", mealOptions=" + mealOptions.size() + ", confirmationEmailSent=" + confirmationEmailSent
                + ", scope=" + scope + "]";
    }

    RsvpPage withConfirmation(boolean sent) {
        return new RsvpPage(wedding, closed, deadline, householdName, plusOneAllowance, rsvpVersion, members,
                mealOptions, Optional.of(sent), scope);
    }
}
