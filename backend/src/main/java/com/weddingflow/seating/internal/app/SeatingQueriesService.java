package com.weddingflow.seating.internal.app;

import java.util.HashMap;
import java.util.Map;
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
        return sql.progress(wedding.value(), attendingGuests.stream().map(GuestId::value).toList());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Set<GuestId> seatedGuestIds(WeddingId wedding) {
        return sql.seatedGuestIds(wedding.value()).stream().map(GuestId::of).collect(Collectors.toSet());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<GuestId, String> tableNames(WeddingId wedding) {
        Map<GuestId, String> result = new HashMap<>();
        sql.tableNamesBySeatedGuest(wedding.value()).forEach((guest, table) -> result.put(GuestId.of(guest), table));
        return result;
    }
}
