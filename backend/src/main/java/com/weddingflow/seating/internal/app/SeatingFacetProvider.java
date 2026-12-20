package com.weddingflow.seating.internal.app;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestFacetProvider;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * The guest list's {@code SEATING} facet (LLD §3.5, GST-3; G-8): {@code SEATED} (seated, not
 * flagged), {@code NEEDS_ATTENTION} (seated and declined, D-15) and {@code UNSEATED} (everyone
 * else). A seated guest's badge refers to the table (id and name).
 */
@Component
class SeatingFacetProvider implements GuestFacetProvider {

    static final String SEATED = "SEATED";
    static final String UNSEATED = "UNSEATED";
    static final String NEEDS_ATTENTION = "NEEDS_ATTENTION";

    private final SeatingSql sql;

    SeatingFacetProvider(SeatingSql sql) {
        this.sql = sql;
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

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<GuestId, FacetBadge> badges(WeddingId wedding, Set<GuestId> pageIds) {
        Map<GuestId, FacetBadge> out = new LinkedHashMap<>();
        sql.assignmentsOf(wedding.value(), pageIds.stream().map(GuestId::value).toList()).forEach(a ->
                out.put(GuestId.of(a.guestId()), new FacetBadge(a.needsAttention() ? NEEDS_ATTENTION : SEATED,
                        Optional.of(a.tableId()), Optional.of(a.tableName()))));
        return out;
    }

    private static Set<GuestId> guestIds(Set<UUID> ids) {
        return ids.stream().map(GuestId::of).collect(Collectors.toSet());
    }
}
