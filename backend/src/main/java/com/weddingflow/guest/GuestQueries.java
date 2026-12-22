package com.weddingflow.guest;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * Read API of the guest module for other modules (LLD §3.3). Joins the caller's transaction and
 * reads only the given wedding. Grows with its consumers (the rest of LLD §3.3's list arrives
 * with slices 7.4, 7.5 and 7.8).
 */
public interface GuestQueries {

    /**
     * Every household of the wedding with its name, whether it has a contact email and its member
     * count (G-5; erased members excluded, D-84), for the invitation list (API.md §B6). With a name query, only the households
     * whose name contains it, matched as {@code searchHouseholds} does (2–100 characters,
     * accent-insensitive); an invalid query → 400 {@code validation-failed} at {@code /q}. The
     * contact address itself is not returned.
     */
    List<HouseholdSummary> householdSummaries(WeddingId wedding, Optional<String> nameQuery);

    /** One household's {@link #householdSummaries} entry, or empty when it doesn't exist. */
    Optional<HouseholdSummary> householdSummary(WeddingId wedding, HouseholdId household);

    /**
     * The households' names and contact emails (unlocked read), e.g. to queue their invitation
     * emails. Households that don't exist are left out.
     */
    Map<HouseholdId, HouseholdContact> contactsOf(WeddingId wedding, Collection<HouseholdId> households);

    /** The wedding's erased guests (PRV-3), e.g. to leave them out of counts as D-84 does. */
    java.util.Set<GuestId> erasedGuestIds(WeddingId wedding);

    /**
     * DSH-1 (slice 7.7): how many guests the wedding has (erased ones included: their answers stay
     * for the aggregates, PRV-3) and the age groups of the given attending guests, in one aggregate
     * query. Ids that aren't guests of the wedding are not counted.
     */
    GuestCounts guestCounts(WeddingId wedding, Collection<GuestId> attending);

    /** {@link #guestCounts}: every guest, and the attending ones by age group. */
    record GuestCounts(int guests, int attendingAdults, int attendingChildren, int attendingInfants) {
    }

    record HouseholdSummary(HouseholdId id, String displayName, boolean hasContactEmail, int memberCount) {
    }

    /** The email address is PII: {@code toString} never prints it. */
    record HouseholdContact(HouseholdId id, String displayName, Optional<String> email) {

        @Override
        public String toString() {
            return "HouseholdContact[id=" + id + ", hasEmail=" + email.isPresent() + "]";
        }
    }

    /**
     * D-106 (personal links): the members of the given households, unlocked, with what the
     * invitation module needs to decide who gets a personal link (an un-erased adult who isn't a
     * plus-one) and to address them. Households that don't exist are left out.
     */
    List<Member> members(WeddingId wedding, Collection<HouseholdId> households);

    /** D-106: one guest as {@link #members} returns it, or empty when it isn't a guest of the wedding. */
    Optional<Member> member(WeddingId wedding, GuestId guest);

    /** A household member for personal links (D-106). The email address is PII: {@code toString} never prints it. */
    record Member(GuestId id, HouseholdId householdId, String firstName, Optional<String> lastName, AgeGroup ageGroup,
                  GuestOrigin origin, boolean erased, Optional<String> email, int plusOneAllowance) {

        /** D-106: who may have a personal link: an un-erased adult who isn't somebody's plus-one. */
        public boolean personalLinkEligible() {
            return ageGroup == AgeGroup.ADULT && origin != GuestOrigin.PLUS_ONE && !erased;
        }

        public String fullName() {
            return lastName.map(l -> firstName + " " + l).orElse(firstName);
        }

        @Override
        public String toString() {
            return "Member[id=" + id + ", hasEmail=" + email.isPresent() + "]";
        }
    }

    /**
     * Every guest of the wedding with their household, for the GST-7 export, ordered by household
     * name, then household id, then last name, first name and id.
     */
    List<GuestExportRow> exportRows(WeddingId wedding);

    /**
     * One export line: the import template's columns (API.md §B5), so a round trip works. D-116:
     * {@code relation} is a built-in code ({@code FAMILY}…) or the relation type's name.
     */
    record GuestExportRow(GuestId guestId, HouseholdId householdId, String household, String firstName,
                          Optional<String> lastName, AgeGroup ageGroup, boolean needsSeat, Optional<String> email,
                          Optional<String> phone, List<String> tags, Optional<String> householdEmail,
                          Optional<String> householdPhone, int plusOneAllowance, Optional<String> notes,
                          GuestOrigin origin, int guestPlusOneAllowance, Optional<String> broughtBy,
                          Optional<GuestSide> side, Optional<String> relation, Optional<Closeness> closeness) {

        public GuestExportRow {
            tags = List.copyOf(tags);
        }

        public GuestExportRow(GuestId guestId, HouseholdId householdId, String household, String firstName,
                              Optional<String> lastName, AgeGroup ageGroup, boolean needsSeat, Optional<String> email,
                              Optional<String> phone, List<String> tags, Optional<String> householdEmail,
                              Optional<String> householdPhone, int plusOneAllowance, Optional<String> notes,
                              GuestOrigin origin, int guestPlusOneAllowance, Optional<String> broughtBy) {
            this(guestId, householdId, household, firstName, lastName, ageGroup, needsSeat, email, phone, tags,
                    householdEmail, householdPhone, plusOneAllowance, notes, origin, guestPlusOneAllowance, broughtBy,
                    Optional.empty(), Optional.empty(), Optional.empty());
        }
    }
}
