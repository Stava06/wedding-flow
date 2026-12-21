package com.weddingflow.guest;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import com.weddingflow.guest.internal.domain.Fields;
import com.weddingflow.shared.FieldErrorCode;
import com.weddingflow.shared.FieldErrors;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * What the public RSVP (slice 7.5, {@code invitation}) needs from the guest module (LLD §3.3,
 * CONCURRENCY §5 and §7): the household's members, the household lock (L3), and the plus-one
 * commands (L4). Every method joins the caller's transaction ({@code MANDATORY}) and reads only the
 * given wedding.
 */
public interface GuestRsvp {

    /** The household and its members, unlocked (the {@code GET} of the RSVP page). Empty when it doesn't exist. */
    Optional<RsvpHousehold> household(WeddingId wedding, HouseholdId household);

    /**
     * CONCURRENCY §5 step 5: L3 {@code FOR NO KEY UPDATE} on the household, then its members read in
     * a new statement, so they reflect every committed edit, move and deletion. Empty when it
     * doesn't exist.
     */
    Optional<RsvpHousehold> lockHousehold(WeddingId wedding, HouseholdId household);

    /**
     * RSVP-4: a new guest with origin {@code PLUS_ONE} in the household (L4, a new row). The caller
     * holds the household's L3 and has checked the allowance and that the household isn't anonymized
     * (D-78).
     */
    GuestId addPlusOne(WeddingId wedding, HouseholdId household, PlusOneDetails details);

    /**
     * D-106: as {@link #addPlusOne(WeddingId, HouseholdId, PlusOneDetails)}, brought by
     * {@code broughtBy} (a member of the same household; empty = the household's pool). The caller
     * has checked the bringer's own allowance under the same L3.
     */
    GuestId addPlusOne(WeddingId wedding, HouseholdId household, PlusOneDetails details, Optional<GuestId> broughtBy);

    /**
     * Updates a {@code PLUS_ONE} member's name and age group (L4 {@code FOR NO KEY UPDATE}, the
     * household re-checked). {@code false} when it is no longer a plus-one of this household. An
     * infant keeps its seat requirement; anyone else needs a seat (D-19).
     */
    boolean updatePlusOne(WeddingId wedding, HouseholdId household, GuestId guest, PlusOneDetails details);

    /**
     * CONCURRENCY §7: L4 {@code FOR UPDATE} on a {@code PLUS_ONE} member of this household, then
     * {@link GuestDeleted} ({@code PLUS_ONE_REMOVED}: the answer and the seat go with it), then the
     * delete. {@code false} when it is no longer a plus-one of this household.
     */
    boolean removePlusOne(WeddingId wedding, HouseholdId household, GuestId guest);

    /**
     * D-106: a member's own email address (the RSVP confirmation of a personal link goes to the
     * person). Empty without one, or when the guest isn't a member of the wedding.
     */
    Optional<String> contactOf(WeddingId wedding, GuestId guest);

    /** The contact address is PII: {@code toString} never prints it. */
    record RsvpHousehold(HouseholdId id, String displayName, int plusOneAllowance, Optional<String> contactEmail,
                         boolean anonymized, List<RsvpMember> members) {

        public RsvpHousehold {
            members = List.copyOf(members);
        }

        /**
         * D-112: the invitation is for one person: exactly one member who is neither a plus-one nor
         * erased. Guest-facing text (the RSVP page, the emails) then speaks to that person ("you")
         * and never says "household"; the plus-ones they name are their guests.
         */
        public boolean solo() {
            return members.stream().filter(m -> !m.erased() && m.origin() != GuestOrigin.PLUS_ONE).count() == 1;
        }

        @Override
        public String toString() {
            return "RsvpHousehold[id=" + id + ", members=" + members.size() + "]";
        }
    }

    /**
     * {@code erased}: anonymized by an erasure (PRV-3); the RSVP form leaves such members alone.
     * {@code plusOneAllowance} and {@code broughtBy} are D-106's (the member's own allowance; the
     * bringer of a plus-one, empty for the household pool's plus-ones and for everyone else).
     */
    record RsvpMember(GuestId id, String firstName, Optional<String> lastName, AgeGroup ageGroup, GuestOrigin origin,
                      boolean erased, int plusOneAllowance, Optional<GuestId> broughtBy) {

        public RsvpMember(GuestId id, String firstName, Optional<String> lastName, AgeGroup ageGroup,
                          GuestOrigin origin, boolean erased) {
            this(id, firstName, lastName, ageGroup, origin, erased, 0, Optional.empty());
        }

        @Override
        public String toString() {
            return "RsvpMember[id=" + id + ", origin=" + origin + "]";
        }
    }

    /** A plus-one's name and age group, validated as guest names are (API.md §B4: first 1–100, last ≤ 100). */
    record PlusOneDetails(String firstName, Optional<String> lastName, AgeGroup ageGroup) {

        public PlusOneDetails {
            Objects.requireNonNull(firstName, "firstName");
            Objects.requireNonNull(lastName, "lastName");
            Objects.requireNonNull(ageGroup, "ageGroup");
        }

        /**
         * Normalizes and validates raw input (API.md §A4); problems go to {@code errors} under
         * {@code pointer + "/firstName"} and so on. Returns empty when anything is invalid.
         */
        public static Optional<PlusOneDetails> of(String firstName, String lastName, AgeGroup ageGroup, String pointer,
                                                  FieldErrors errors) {
            int before = errors.items().size();
            String first = Fields.required(firstName, pointer + "/firstName", Fields.NAME_MAX, errors);
            String last = Fields.optional(lastName, pointer + "/lastName", Fields.NAME_MAX, false, errors);
            if (ageGroup == null) {
                errors.add(pointer + "/ageGroup", FieldErrorCode.REQUIRED);
            }
            if (errors.items().size() != before) {
                return Optional.empty();
            }
            return Optional.of(new PlusOneDetails(first, Optional.ofNullable(last), ageGroup));
        }

        @Override
        public String toString() {
            return "PlusOneDetails[ageGroup=" + ageGroup + "]";
        }
    }
}
