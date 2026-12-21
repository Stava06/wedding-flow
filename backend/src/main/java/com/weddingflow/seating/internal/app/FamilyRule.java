package com.weddingflow.seating.internal.app;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.FamilyMember;
import com.weddingflow.seating.internal.domain.FamilySeating;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * D-111 (PRD SEAT-24) for every seating write path: an infant sits only where a non-infant member
 * of its household sits ({@link FamilySeating}). The one place assign, move, unassign, group
 * seating and the AI suggestion's apply ask; later bulk paths (reset/undo) should ask here too.
 * Reads the household through {@code guest}'s public {@link GuestSeating} and the seats from
 * {@code seating} itself; the caller holds L6 on every table the answer is about (CONCURRENCY §2a).
 */
@Component
public class FamilyRule {

    private final GuestSeating guests;
    private final SeatingSql sql;

    FamilyRule(GuestSeating guests, SeatingSql sql) {
        this.guests = guests;
        this.sql = sql;
    }

    /** The household's live members, unlocked; empty when the household is gone. */
    public List<FamilyMember> family(WeddingId wedding, HouseholdId household) {
        return guests.families(wedding, Set.of(household)).getOrDefault(household, List.of());
    }

    /** The households' live members, unlocked. */
    public Map<HouseholdId, List<FamilyMember>> families(WeddingId wedding, Collection<HouseholdId> households) {
        return guests.families(wedding, households);
    }

    /** The current table of each of the household's seated members. */
    public Map<GuestId, UUID> seatsOf(WeddingId wedding, Collection<FamilyMember> household) {
        Map<GuestId, UUID> seats = new HashMap<>();
        for (AssignmentRow a : sql.assignmentsOf(wedding.value(),
                household.stream().map(m -> m.guest().value()).toList())) {
            seats.put(GuestId.of(a.guestId()), a.tableId());
        }
        return seats;
    }

    /** Throws 409 {@code infant-without-family} unless the infant may sit at {@code table}. Under L6 on it. */
    public void requireFamilyAt(WeddingId wedding, GuestId infant, HouseholdId household, UUID table) {
        List<FamilyMember> family = family(wedding, household);
        if (!FamilySeating.infantMaySitAt(family, seatsOf(wedding, family), table)) {
            throw SeatingProblems.infantWithoutFamily(infant.value(), household.value(), table);
        }
    }

    /** The household's infants who leave {@code table} with {@code leaving}. Under L6 on it. */
    public List<GuestId> followers(WeddingId wedding, List<FamilyMember> family, GuestId leaving, UUID table) {
        return FamilySeating.followers(family, seatsOf(wedding, family), leaving, table);
    }
}
