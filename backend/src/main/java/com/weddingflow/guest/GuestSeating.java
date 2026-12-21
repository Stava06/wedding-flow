package com.weddingflow.guest;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * What {@code seating} (slice 7.8) needs from the guest module (LLD §3.3, §6.5; CONCURRENCY §2):
 * the guest's household for the L2 lock, the L4 seat-requirement lock, and the guests shown on the
 * seating canvas. Every method joins the caller's transaction and reads only the given wedding.
 * Seating never reads the guest tables itself (module rule, DATABASE_DESIGN §4.5).
 */
public interface GuestSeating {

    /** The guest's household, unlocked (CONCURRENCY §2 step 2); L4 below re-checks it. Empty when the guest is gone. */
    Optional<HouseholdId> householdOf(WeddingId wedding, GuestId guest);

    /**
     * CONCURRENCY §2 step 3: L4 {@code FOR SHARE} on the guest, then its household and
     * {@code needs_seat}. Requires an open transaction ({@code MANDATORY}): the lock has to last
     * until the seat is written. Empty when the guest is gone.
     */
    Optional<SeatRequirement> lockSeatRequirement(WeddingId wedding, GuestId guest);

    /** The listed guests that exist, with their household and tags, for the seating plan and its attention list. */
    Map<GuestId, SeatingGuest> seatingGuests(WeddingId wedding, Collection<GuestId> guests);

    /**
     * Seating v2, "create tables from a group" (D-96; CONCURRENCY §4a step 1): the live (not
     * erased) members of the listed households, unlocked, by household. Every listed household of
     * the wedding gets an entry, possibly empty; one that isn't the wedding's is absent.
     */
    Map<HouseholdId, List<GuestId>> householdMembers(WeddingId wedding, Collection<HouseholdId> households);

    /**
     * D-96: the tag's name and its live guests with their households, unlocked. Empty when the
     * wedding has no such tag.
     */
    Optional<TaggedGuests> taggedGuests(WeddingId wedding, UUID tag);

    /**
     * CONCURRENCY §4a step 3: L4 {@code FOR SHARE} on every listed guest in ascending id order (D-29),
     * then each one's household and {@code needs_seat}. Requires an open transaction
     * ({@code MANDATORY}). Guests that are gone are absent.
     */
    Map<GuestId, SeatRequirement> lockSeatRequirements(WeddingId wedding, Collection<GuestId> guests);

    /** The listed tags' current names; tags that are gone are absent (D-97 automatic names). */
    Map<UUID, String> tagNames(WeddingId wedding, Collection<UUID> tags);

    /**
     * The listed households' display names, unlocked; households that aren't the wedding's are
     * absent. The labels of the AI suggestion's rules and pins (SEAT-21); PII, never logged and
     * never sent to the AI (D-102).
     */
    Map<HouseholdId, String> householdNames(WeddingId wedding, Collection<HouseholdId> households);

    /**
     * D-116 (d): the guest links among the listed guests (both ends listed), unlocked, each pair
     * once with the lower id first. Labels are left out: seating only needs the pairs.
     */
    List<GuestLink> linksAmong(WeddingId wedding, Collection<GuestId> guests);

    /** D-116: the listed relation types' current names; types that are gone are absent. */
    Map<UUID, String> relationTypeNames(WeddingId wedding, Collection<UUID> types);

    /** Every live guest who takes a seat (D-19), unlocked: the table suggestion's head count (D-95). */
    Set<GuestId> seatTakingGuestIds(WeddingId wedding);

    /**
     * D-111 (an infant sits with its family): the live members of the listed households with
     * whether each is an infant, unlocked, by household. Every listed household of the wedding gets
     * an entry, possibly empty; one that isn't the wedding's is absent.
     */
    Map<HouseholdId, List<FamilyMember>> families(WeddingId wedding, Collection<HouseholdId> households);

    /**
     * D-111 amendment (2026-12-21, the {@code INFANT_WITHOUT_FAMILY} attention flag): the listed
     * guests' household and whether each is an infant, unlocked. Only live guests: an erased or
     * deleted guest is absent, so it neither needs family nor counts as family.
     */
    Map<GuestId, Membership> memberships(WeddingId wedding, Collection<GuestId> guests);

    /** @param infant the guest's age group is {@link AgeGroup#INFANT} (D-111), read with {@code needsSeat} */
    record SeatRequirement(GuestId guest, HouseholdId household, boolean needsSeat, boolean infant) {
    }

    /** A live guest's household and whether the guest is an infant (D-111 attention flag). */
    record Membership(GuestId guest, HouseholdId household, boolean infant) {
    }

    /** A household member for the D-111 rule: an infant, or a family member an infant can sit with. */
    record FamilyMember(GuestId guest, boolean infant) {
    }

    /** D-116: two linked guests, {@code a} the lower id. */
    record GuestLink(GuestId a, GuestId b) {
    }

    /**
     * D-116: a guest's side, effective relation (the built-in one or the type's category), the
     * owner-defined type if any, and closeness; every part may be null (not set).
     */
    record Relations(GuestSide side, RelationCategory relation, UUID relationTypeId, Closeness closeness) {

        public static final Relations NONE = new Relations(null, null, null, null);
    }

    record TaggedGuests(String tagName, Map<GuestId, HouseholdId> guests) {

        public TaggedGuests {
            guests = Map.copyOf(guests);
        }
    }

    /**
     * A guest as the seating canvas shows them (API.md §B9 {@code SeatingGuest}). PII: never logged.
     * {@code broughtBy} and {@code broughtByName}: D-106, a plus-one's bringer ("Dana Levi +1").
     * {@code relations}: D-116.
     */
    record SeatingGuest(GuestId id, String firstName, Optional<String> lastName, HouseholdId householdId,
                        String householdName, AgeGroup ageGroup, boolean needsSeat, List<TagRef> tags,
                        Optional<GuestId> broughtBy, Optional<String> broughtByName, Relations relations) {

        public SeatingGuest {
            Objects.requireNonNull(id, "id");
            tags = List.copyOf(tags);
            relations = relations == null ? Relations.NONE : relations;
        }

        public SeatingGuest(GuestId id, String firstName, Optional<String> lastName, HouseholdId householdId,
                            String householdName, AgeGroup ageGroup, boolean needsSeat, List<TagRef> tags,
                            Optional<GuestId> broughtBy, Optional<String> broughtByName) {
            this(id, firstName, lastName, householdId, householdName, ageGroup, needsSeat, tags, broughtBy,
                    broughtByName, Relations.NONE);
        }

        public SeatingGuest(GuestId id, String firstName, Optional<String> lastName, HouseholdId householdId,
                            String householdName, AgeGroup ageGroup, boolean needsSeat, List<TagRef> tags) {
            this(id, firstName, lastName, householdId, householdName, ageGroup, needsSeat, tags, Optional.empty(),
                    Optional.empty());
        }

        @Override
        public String toString() {
            return "SeatingGuest[id=" + id + "]";
        }
    }

    record TagRef(UUID id, String name) {
    }
}
