package com.weddingflow.seating.internal.app;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestFacetProvider;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * The guest list's {@code SEATING} facet (LLD §3.5, GST-3; G-8): {@code SEATED} (seated, not
 * flagged), {@code NEEDS_ATTENTION} (seated and declined, D-15) and {@code UNSEATED} (everyone
 * else). A seated guest's badge refers to the table (id, effective name and number; D-97, D-98).
 */
@Component
class SeatingFacetProvider implements GuestFacetProvider {

    static final String SEATED = "SEATED";
    static final String UNSEATED = "UNSEATED";
    static final String NEEDS_ATTENTION = "NEEDS_ATTENTION";

    private final SeatingSql sql;
    private final TableNaming naming;

    SeatingFacetProvider(SeatingSql sql, TableNaming naming) {
        this.sql = sql;
        this.naming = naming;
    }

    @Override
    public Facet facet() {
        return Facet.SEATING;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public FacetMatch match(WeddingId wedding, String value) {
        return switch (value) {
            case SEATED -> new FacetMatch.Include(guestIds(sql.unflaggedSeatedGuestIds(wedding.value())));
            case NEEDS_ATTENTION -> new FacetMatch.Include(guestIds(sql.flaggedGuestIds(wedding.value())));
            case UNSEATED -> new FacetMatch.Exclude(guestIds(sql.seatedGuestIds(wedding.value())));
            default -> new FacetMatch.Include(Set.of());
        };
    }

    /**
     * The seat badge: the table's id, number and effective name (D-97, D-98); no name for a table
     * named by its number only, which the SPA shows as "Table 12" in the user's language (#78 review).
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<GuestId, FacetBadge> badges(WeddingId wedding, Set<GuestId> pageIds) {
        Map<GuestId, FacetBadge> out = new LinkedHashMap<>();
        List<SeatingSql.AssignmentRow> seats = sql.assignmentsOf(wedding.value(),
                pageIds.stream().map(GuestId::value).toList());
        Map<UUID, SeatingSql.TableRow> tables = sql.tables(wedding.value(),
                        seats.stream().map(SeatingSql.AssignmentRow::tableId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(SeatingSql.TableRow::id, t -> t));
        Map<UUID, TableNames.Name> names = naming.names(wedding, tables.values());
        seats.forEach(a -> out.put(GuestId.of(a.guestId()), new FacetBadge(a.needsAttention() ? NEEDS_ATTENTION : SEATED,
                Optional.of(a.tableId()), Optional.ofNullable(names.get(a.tableId()))
                        .filter(n -> n.source() != TableNames.Source.NUMBER).map(TableNames.Name::display),
                Optional.ofNullable(tables.get(a.tableId())).map(SeatingSql.TableRow::number))));
        return out;
    }

    private static Set<GuestId> guestIds(Set<UUID> ids) {
        return ids.stream().map(GuestId::of).collect(Collectors.toSet());
    }
}
