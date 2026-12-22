package com.weddingflow.seating.internal.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.seating.SeatingQueries;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/** {@link SeatingQueries} (LLD §3.5): joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class SeatingQueriesService implements SeatingQueries {

    private final SeatingSql sql;
    private final TableNaming naming;

    SeatingQueriesService(SeatingSql sql, TableNaming naming) {
        this.sql = sql;
        this.naming = naming;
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
        List<SeatingSql.TableRow> tables = sql.tables(wedding.value());
        Map<UUID, TableNames.Name> names = naming.names(wedding, tables);
        Map<UUID, String> labels = new HashMap<>();
        tables.forEach(t -> labels.put(t.id(), TableNames.chartLabel(t.number(), names.get(t.id()))));
        Map<GuestId, String> result = new HashMap<>();
        sql.assignments(wedding.value()).forEach(a -> result.put(GuestId.of(a.guestId()), labels.get(a.tableId())));
        return result;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public List<ChartTable> chart(WeddingId wedding) {
        List<SeatingSql.TableRow> tables = sql.tables(wedding.value());   // ORDER BY number
        Map<UUID, TableNames.Name> names = naming.names(wedding, tables);
        Map<UUID, List<ChartSeat>> seats = new HashMap<>();
        sql.assignments(wedding.value()).forEach(a -> seats.computeIfAbsent(a.tableId(), id -> new ArrayList<>())
                .add(new ChartSeat(GuestId.of(a.guestId()), a.takesSeat())));
        return tables.stream()
                .map(t -> new ChartTable(t.number(), names.get(t.id()).display(), t.capacity(),
                        seats.getOrDefault(t.id(), List.of())))
                .toList();
    }
}
