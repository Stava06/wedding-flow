package com.weddingflow.guest.internal.app;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.internal.persistence.GuestSeatingSql;
import com.weddingflow.guest.internal.persistence.GuestSql;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.WeddingId;

/** {@link GuestSeating} (LLD §3.3): joins the caller's transaction ({@code MANDATORY}, LLD §7.1). */
@Service
class GuestSeatingService implements GuestSeating {

    private final GuestSeatingSql sql;
    private final GuestSql guests;

    GuestSeatingService(GuestSeatingSql sql, GuestSql guests) {
        this.sql = sql;
        this.guests = guests;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<HouseholdId> householdOf(WeddingId wedding, GuestId guest) {
        return sql.householdOf(wedding.value(), guest.value()).map(HouseholdId::of);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<SeatRequirement> lockSeatRequirement(WeddingId wedding, GuestId guest) {
        return sql.lockSeatRequirement(wedding.value(), guest.value())                          // L4 FOR SHARE
                .map(r -> new SeatRequirement(guest, HouseholdId.of(r.household()), r.needsSeat()));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Map<GuestId, SeatingGuest> seatingGuests(WeddingId wedding, Collection<GuestId> ids) {
        List<UUID> raw = ids.stream().map(GuestId::value).distinct().toList();
        List<GuestSeatingSql.SeatingGuestRow> rows = sql.seatingGuests(wedding.value(), raw);
        Map<UUID, List<GuestSql.TagRef>> tags = guests.tagsOf(wedding.value(),
                rows.stream().map(GuestSeatingSql.SeatingGuestRow::id).toList());
        Map<GuestId, SeatingGuest> out = new LinkedHashMap<>();
        for (GuestSeatingSql.SeatingGuestRow r : rows) {
            out.put(GuestId.of(r.id()), new SeatingGuest(GuestId.of(r.id()), r.firstName(),
                    Optional.ofNullable(r.lastName()), HouseholdId.of(r.householdId()), r.householdName(),
                    r.ageGroup(), r.needsSeat(), tags.getOrDefault(r.id(), List.of()).stream()
                    .map(t -> new TagRef(t.id(), t.name())).toList()));
        }
        return out;
    }
}
