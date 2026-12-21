package com.weddingflow.seating.internal.app;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.guest.GuestSeating.TagRef;
import com.weddingflow.seating.internal.domain.TableNames;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.WeddingId;

/**
 * Computes the tables' effective names when they are read (D-97, {@link TableNames}): the seated
 * guests' households and tags come from {@code guest} ({@link GuestSeating}), the seed tags' current
 * names too. Joins the caller's (read) transaction; reads only the given wedding.
 */
@Component
class TableNaming {

    private final SeatingSql sql;
    private final GuestSeating guests;

    TableNaming(SeatingSql sql, GuestSeating guests) {
        this.sql = sql;
        this.guests = guests;
    }

    /** Names for tables whose assignments and seated guests the caller already loaded. */
    Map<UUID, TableNames.Name> names(WeddingId wedding, Collection<TableRow> tables, Collection<AssignmentRow> seats,
                                     Map<GuestId, SeatingGuest> seated) {
        Set<UUID> seedTags = tables.stream().filter(t -> t.customName() == null).map(TableRow::groupTagId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, String> tagNames = new HashMap<>();
        if (!seedTags.isEmpty()) {
            // Most seed tags are carried by a guest at the table; ask guest only for the others.
            seated.values().forEach(g -> g.tags().stream().filter(t -> seedTags.contains(t.id()))
                    .forEach(t -> tagNames.put(t.id(), t.name())));
            Set<UUID> missing = new HashSet<>(seedTags);
            missing.removeAll(tagNames.keySet());
            if (!missing.isEmpty()) {
                tagNames.putAll(guests.tagNames(wedding, missing));
            }
        }
        Map<UUID, List<AssignmentRow>> byTable = seats.stream().collect(Collectors.groupingBy(AssignmentRow::tableId));
        Map<UUID, TableNames.Name> names = new HashMap<>();
        for (TableRow table : tables) {
            List<TableNames.Seated> at = byTable.getOrDefault(table.id(), List.of()).stream()
                    .map(a -> seated.get(GuestId.of(a.guestId())))
                    .filter(Objects::nonNull)
                    .map(g -> new TableNames.Seated(g.id().value(), g.householdId().value(), g.householdName(),
                            g.tags().stream().map(TagRef::id).collect(Collectors.toSet())))
                    .toList();
            TableNames.Seed seed = table.groupTagId() == null ? null
                    : new TableNames.Seed(table.groupTagId(), tagNames.get(table.groupTagId()), table.groupIndex());
            names.put(table.id(), TableNames.of(table.customName(), table.number(), seed, at));
        }
        return names;
    }

    /** Names for the listed tables, loading their assignments and seated guests. */
    Map<UUID, TableNames.Name> names(WeddingId wedding, Collection<TableRow> tables) {
        if (tables.isEmpty()) {
            return Map.of();
        }
        List<AssignmentRow> seats = sql.assignmentsAt(wedding.value(), tables.stream().map(TableRow::id).toList());
        Map<GuestId, SeatingGuest> seated = guests.seatingGuests(wedding,
                seats.stream().map(a -> GuestId.of(a.guestId())).toList());
        return names(wedding, tables, seats, seated);
    }
}
