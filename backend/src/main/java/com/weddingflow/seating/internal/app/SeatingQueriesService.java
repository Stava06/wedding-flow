package com.weddingflow.seating.internal.app;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.seating.SeatingQueries;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/** {@link SeatingQueries} (LLD §3.5): joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class SeatingQueriesService implements SeatingQueries {

    private final SeatingSql sql;

    SeatingQueriesService(SeatingSql sql) {
        this.sql = sql;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public SeatingProgress progress(WeddingId wedding, Set<GuestId> attendingGuests) {
        List<SeatingSql.TableRow> tables = sql.tables(wedding.value());
        List<SeatingSql.AssignmentRow> seats = sql.assignments(wedding.value());
        Set<GuestId> seated = seats.stream().map(a -> GuestId.of(a.guestId())).collect(Collectors.toSet());
        int attendingSeated = (int) attendingGuests.stream().filter(seated::contains).count();
        return new SeatingProgress(attendingSeated, attendingGuests.size() - attendingSeated,
                (int) seats.stream().filter(SeatingSql.AssignmentRow::needsAttention).count(),
                tables.stream().mapToInt(SeatingSql.TableRow::seatsTaken).sum(),
                tables.stream().mapToInt(SeatingSql.TableRow::capacity).sum());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Set<GuestId> seatedGuestIds(WeddingId wedding) {
        return sql.seatedGuestIds(wedding.value()).stream().map(GuestId::of).collect(Collectors.toSet());
    }
}
