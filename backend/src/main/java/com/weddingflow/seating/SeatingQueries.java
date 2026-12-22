package com.weddingflow.seating;

import java.util.List;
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
     * SEAT-10, the seating-chart export: every table in number order with its effective name (D-97;
     * "Table &lt;number&gt;" for a table named by its number only), its capacity and its seats.
     */
    List<ChartTable> chart(WeddingId wedding);

    /** One table of {@link #chart}; {@code seats} in guest-id order (the caller sorts for display). */
    record ChartTable(int number, String name, int capacity, List<ChartSeat> seats) {

        public ChartTable {
            seats = List.copyOf(seats);
        }
    }

    /** A seated guest; {@code takesSeat} is false only for an infant on a lap (D-19). */
    record ChartSeat(GuestId guestId, boolean takesSeat) {
    }

    /**
     * @param attendingSeated   attending guests with a seat
     * @param attendingUnseated attending guests without one
     * @param needsAttention    D-15 flags (seated, declined)
     * @param seatsTaken        seat-taking assignments, flagged ones included (SEAT-5, D-19)
     * @param totalCapacity     the sum of every table's capacity
     */
    record SeatingProgress(int attendingSeated, int attendingUnseated, int needsAttention, int seatsTaken,
                           int totalCapacity) {
    }
}
