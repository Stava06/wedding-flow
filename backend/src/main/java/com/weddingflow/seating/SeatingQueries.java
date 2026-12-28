package com.weddingflow.seating;

import java.util.Map;
import java.util.Set;

import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * Read API of the seating module for other modules (LLD §3.5): the dashboard's seating progress
 * (DSH-4, slice 7.7), who is seated, and at which table for the guest-list export (GST-7). Joins the caller's transaction and reads only the given
 * wedding.
 */
public interface SeatingQueries {

    /** DSH-4: {@code attendingGuests} comes from the RSVP answers, which seating doesn't own. */
    SeatingProgress progress(WeddingId wedding, Set<GuestId> attendingGuests);

    Set<GuestId> seatedGuestIds(WeddingId wedding);

    /**
     * GST-7, the export's {@code table} column: each seated guest's table as the chart labels it,
     * "&lt;number&gt; · &lt;name&gt;" (D-98; the name is the effective one, D-97), or "Table &lt;number&gt;"
     * for a table named by its number only.
     */
    Map<GuestId, String> tableNames(WeddingId wedding);

    /**
     * @param attendingSeated   attending guests with a seat
     * @param attendingUnseated attending guests without one
     * @param needsAttention    D-15 flags (seated, declined)
     * @param seatsTaken        seat-taking assignments, flagged ones included (SEAT-5, D-19)
     * @param totalCapacity     the sum of every table's capacity
     * @param waitingForSeat    D-124: attending unseated guests whose family is seated (a non-infant member
     *                          of their household has a seat), the seating page's "Waiting for a seat"
     */
    record SeatingProgress(int attendingSeated, int attendingUnseated, int needsAttention, int seatsTaken,
                           int totalCapacity, int waitingForSeat) {

        public SeatingProgress(int attendingSeated, int attendingUnseated, int needsAttention, int seatsTaken,
                               int totalCapacity) {
            this(attendingSeated, attendingUnseated, needsAttention, seatsTaken, totalCapacity, 0);
        }

        public SeatingProgress withWaitingForSeat(int waiting) {
            return new SeatingProgress(attendingSeated, attendingUnseated, needsAttention, seatsTaken, totalCapacity,
                    waiting);
        }
    }
}
