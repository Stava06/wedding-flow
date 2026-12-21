package com.weddingflow.seating.internal.app;

import java.util.Collection;
import java.util.Map;
import java.util.Set;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * Seating's port to the RSVP answers (LLD §3.4 {@code RsvpQueries}, §6.5; CONCURRENCY §2 step 2,
 * §6). The answers live in {@code invitation.rsvp_response} (V9, slice 7.5), which seating may
 * not read; the production bean is {@link RsvpAttendance}, the adapter onto {@code invitation}'s
 * {@code RsvpQueries}. Every method joins the caller's transaction and reads only the given wedding.
 */
public interface SeatingAttendance {

    /**
     * L2 {@code FOR SHARE} on the household's invitation, then the guest's answer read in a new
     * statement, so a concurrent RSVP (which holds L2 {@code FOR UPDATE}) is either fully seen or
     * waits for this transaction (the D-15 write skew, CONCURRENCY §6). Requires an open transaction.
     */
    RsvpStatus lockForSeating(WeddingId wedding, HouseholdId household, GuestId guest);

    /**
     * The bulk form (D-96, CONCURRENCY §4a step 2): L2 {@code FOR SHARE} on the listed households'
     * invitations in ascending id, then the listed guests' answers in a new statement. Requires an
     * open transaction.
     */
    Map<GuestId, RsvpStatus> lockForSeating(WeddingId wedding, Collection<HouseholdId> households,
                                            Collection<GuestId> guests);

    /** The listed guests' answers, unlocked; guests without an answer are {@code NO_ANSWER}. */
    Map<GuestId, RsvpStatus> statuses(WeddingId wedding, Collection<GuestId> guests);

    /** Every guest of the wedding whose answer is attending, unlocked. */
    Set<GuestId> attendingGuestIds(WeddingId wedding);
}
