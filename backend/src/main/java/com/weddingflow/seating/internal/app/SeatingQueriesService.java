package com.weddingflow.seating.internal.app;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.Membership;
import com.weddingflow.seating.SeatingQueries;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/** {@link SeatingQueries} (LLD §3.5): joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class SeatingQueriesService implements SeatingQueries {

    private final SeatingSql sql;
    private final TableNaming naming;
    private final GuestSeating guests;

    SeatingQueriesService(SeatingSql sql, TableNaming naming, GuestSeating guests) {
        this.sql = sql;
        this.naming = naming;
        this.guests = guests;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public SeatingProgress progress(WeddingId wedding, Set<GuestId> attendingGuests) {
        SeatingProgress progress = sql.progress(wedding.value(), attendingGuests.stream().map(GuestId::value).toList());
        return progress.withWaitingForSeat(waitingForSeat(wedding, attendingGuests));
    }

    /**
     * D-124, "Waiting for a seat": the attending unseated guests whose household has a seated
     * non-infant member (the family they would join). The seating page derives the same list from
     * {@code getSeatingPlan}.
     */
    private int waitingForSeat(WeddingId wedding, Set<GuestId> attending) {
        Set<GuestId> seated = seatedGuestIds(wedding);
        List<GuestId> unseated = attending.stream().filter(g -> !seated.contains(g)).toList();
        if (unseated.isEmpty() || seated.isEmpty()) {
            return 0;
        }
        Set<HouseholdId> familySeated = guests.memberships(wedding, seated).values().stream()
                .filter(m -> !m.infant()).map(Membership::household).collect(Collectors.toSet());
        return (int) guests.memberships(wedding, unseated).values().stream()
                .filter(m -> familySeated.contains(m.household())).count();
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
}
