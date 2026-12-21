package com.weddingflow.guest;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * In-transaction event (LLD §4.2, §6.6; GST-8, D-27): guests are about to move to
 * {@code targetHouseholdId}. Published <b>first</b>, before {@code guest} locks any guest, and
 * carrying every move of one request, so {@code invitation} can lock the invitations of all source
 * households and the target in one ascending pass (L2), bump their {@code rsvp_version}, and
 * re-attach the moved guests' answers to the target household in the end-of-transaction phase
 * (D-100: the answer goes with the guest; the D-32 FK holds at commit).
 */
public record GuestHouseholdChanged(WeddingId weddingId, HouseholdId targetHouseholdId, List<Move> moves,
                                    Instant occurredAt) {

    public GuestHouseholdChanged {
        moves = List.copyOf(Objects.requireNonNull(moves, "moves"));
    }

    /** End-of-transaction order of {@code invitation}'s answer move (D-100). */
    public static final int INVITATION_END_PHASE_ORDER = 1;

    public record Move(GuestId guestId, HouseholdId fromHouseholdId) {
    }
}
