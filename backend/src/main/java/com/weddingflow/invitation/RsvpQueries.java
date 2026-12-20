package com.weddingflow.invitation;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/**
 * Read API of the stored RSVP answers for other modules (LLD §3.4): seating's attendance checks
 * (SEAT-7, D-15, CONCURRENCY §2 step 2, §6) and the dashboard's totals (DSH-1/2, slice 7.7). The
 * export's answers ({@code answersForExport}) and {@code attendingCounts} follow with their
 * consumers. Every method joins the caller's transaction ({@code MANDATORY}) and reads only the
 * given wedding.
 */
public interface RsvpQueries {

    /** A guest's current answer; no stored answer is {@code NO_ANSWER}. */
    enum Attendance { ATTENDING, DECLINED, NO_ANSWER }

    /** The listed guests' answers, unlocked; every listed guest gets an entry. */
    Map<GuestId, Attendance> attendance(WeddingId wedding, Collection<GuestId> guests);

    /**
     * L2 {@code FOR SHARE} on the household's invitation, then the guest's answer read in a new
     * statement (CONCURRENCY §2 step 2, §6). A concurrent RSVP holds L2 {@code FOR UPDATE}, so its
     * answer is either fully seen or waits for the caller's transaction (the D-15 write skew). The
     * first lock of seating's order (D-29): call it before any guest (L4) or seating lock. A
     * household without an invitation takes no lock and has no answer.
     */
    Attendance lockAttendanceForSeating(WeddingId wedding, HouseholdId household, GuestId guest);

    /** Every guest of the wedding whose current answer is attending, unlocked. */
    Set<GuestId> attendingGuestIds(WeddingId wedding);

    /** DSH-1/DSH-2: the guests' answers, aggregated in SQL. */
    RsvpTotals totals(WeddingId wedding);

    /**
     * @param attending            guests whose answer is attending
     * @param declined             guests whose answer is declined
     * @param attendingByMeal      attending guests per chosen meal option (options nobody chose are absent)
     * @param attendingWithoutMeal attending guests with no meal choice
     */
    record RsvpTotals(int attending, int declined, Map<UUID, Integer> attendingByMeal, int attendingWithoutMeal) {

        public RsvpTotals {
            attendingByMeal = Map.copyOf(attendingByMeal);
        }
    }
}
