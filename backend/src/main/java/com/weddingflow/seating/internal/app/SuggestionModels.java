package com.weddingflow.seating.internal.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.weddingflow.guest.GuestSeating.GuestLink;
import com.weddingflow.guest.GuestSeating.Relations;
import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.guest.GuestSeating.TagRef;
import com.weddingflow.seating.internal.domain.FloorSpots;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.PlanRevision;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Area;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.VenueItemRow;
import com.weddingflow.seating.internal.persistence.SuggestionSql.PinRow;
import com.weddingflow.seating.internal.persistence.SuggestionSql.RuleRow;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.Ids;

/**
 * Turns the plan's rows into the checker's {@link SeatingModel} (SEAT-18…22), the same way for
 * generating a suggestion and for applying it. Names and household names are dropped here: the
 * model, and so the AI's request, never holds them (D-102).
 */
final class SuggestionModels {

    private SuggestionModels() {
    }

    /**
     * @param details   the involved guests as the guest module knows them (household, tags, age)
     * @param movable   guest → takes a seat, for the guests the suggestion may place
     * @param fixed     the seats the suggestion keeps
     */
    static SeatingModel build(List<TableRow> tables, List<VenueItemRow> items, Map<GuestId, SeatingGuest> details,
                              Map<UUID, Boolean> movable, Collection<AssignmentRow> fixed, List<RuleRow> rules,
                              List<PinRow> pins) {
        return build(tables, items, details, movable, fixed, rules, pins, List.of());
    }

    /** As above, with the tables the suggestion may add (D-115, {@link #slots}). */
    static SeatingModel build(List<TableRow> tables, List<VenueItemRow> items, Map<GuestId, SeatingGuest> details,
                              Map<UUID, Boolean> movable, Collection<AssignmentRow> fixed, List<RuleRow> rules,
                              List<PinRow> pins, List<Table> slots) {
        return build(tables, items, details, movable, fixed, rules, pins, slots, List.of());
    }

    /** As above, with the guest links among the involved guests (D-116 d). */
    static SeatingModel build(List<TableRow> tables, List<VenueItemRow> items, Map<GuestId, SeatingGuest> details,
                              Map<UUID, Boolean> movable, Collection<AssignmentRow> fixed, List<RuleRow> rules,
                              List<PinRow> pins, List<Table> slots, List<GuestLink> links) {
        return build(tables, items, details, movable, fixed, rules, pins, slots, links, Map.of());
    }

    /** As above, with the movable guests' current seats (SEAT-23, {@code FIX_WARNINGS}). */
    static SeatingModel build(List<TableRow> tables, List<VenueItemRow> items, Map<GuestId, SeatingGuest> details,
                              Map<UUID, Boolean> movable, Collection<AssignmentRow> fixed, List<RuleRow> rules,
                              List<PinRow> pins, List<Table> slots, List<GuestLink> links, Map<UUID, UUID> current) {
        Map<UUID, Guest> guests = new LinkedHashMap<>();
        Map<UUID, UUID> fixedSeats = new LinkedHashMap<>();
        Set<UUID> tableIds = tables.stream().map(TableRow::id).collect(Collectors.toSet());
        for (AssignmentRow seat : fixed) {
            if (!tableIds.contains(seat.tableId())) {
                continue;
            }
            guests.put(seat.guestId(), guest(seat.guestId(), details.get(GuestId.of(seat.guestId())), seat.takesSeat()));
            fixedSeats.put(seat.guestId(), seat.tableId());
        }
        movable.forEach((id, takesSeat) -> guests.put(id, guest(id, details.get(GuestId.of(id)), takesSeat)));
        return new SeatingModel(guests,
                tables.stream().map(t -> new Table(t.id(), t.number(), t.capacity(), t.shape(), t.posX(), t.posY(),
                        t.coupleTable(), t.groupTagId(), t.customName() != null)).toList(),
                items.stream().map(i -> new Area(i.id(), i.kind(), i.label(), i.posX(), i.posY(), i.width(),
                        i.height())).toList(),
                fixedSeats, movable.keySet(),
                rules.stream().map(r -> new Rule(r.kind(), new Subject(r.aType(), r.aId()),
                        new Subject(r.bType(), r.bId()))).toList(),
                pins.stream().map(p -> new Pin(new Subject(p.subjectType(), p.subjectId()), p.tableId(),
                        p.venueItemId())).toList(),
                slots,
                links.stream().map(l -> new SeatingModel.Link(l.a().value(), l.b().value())).toList(), current);
    }

    /**
     * D-115: up to {@code count} tables a suggestion may add, under the venue's table limit
     * {@code limit} ({@link TableService#tableLimit}: the hall's, D-118, else the plan cap): fresh ids (the real table keeps it at apply), the smallest
     * free numbers (D-98), the plan's default size, round, and free cells of the floor map that
     * miss every table and venue item ({@link FloorSpots}). D-116 (b): with a couple's table, the
     * free cells nearest it come first ({@link FloorSpots#nearest}), so the tables opened first
     * (family, by closeness) sit closest to the couple.
     */
    static List<Table> slots(List<TableRow> tables, List<VenueItemRow> items, int count, int capacity, int limit) {
        int room = Math.max(0, Math.min(count, limit - tables.size()));
        if (room == 0) {
            return List.of();
        }
        List<Integer> numbers = TableNumbers.free(tables.stream().map(TableRow::number).toList(), room);
        List<FloorSpots.Box> occupied = new ArrayList<>();
        tables.forEach(t -> occupied.add(FloorSpots.Box.table(t.posX(), t.posY())));
        items.forEach(i -> occupied.add(new FloorSpots.Box(i.posX(), i.posY(), i.width(), i.height(), i.rotation())));
        TableRow couple = tables.stream().filter(TableRow::coupleTable).findFirst().orElse(null);
        List<FloorSpots.Spot> spots = couple == null ? FloorSpots.free(occupied, room)
                : FloorSpots.nearest(occupied, couple.posX(), couple.posY(), room);
        List<Table> out = new ArrayList<>();
        for (int i = 0; i < spots.size(); i++) {
            out.add(new Table(Ids.newId(), numbers.get(i), capacity, TableShape.ROUND, spots.get(i).x(),
                    spots.get(i).y(), false));
        }
        return out;
    }

    /** A guest the guest module no longer knows (gone meanwhile) is a household of its own with no tags. */
    private static Guest guest(UUID id, SeatingGuest details, boolean takesSeat) {
        if (details == null) {
            return new Guest(id, id, Set.of(), null, takesSeat);
        }
        Relations r = details.relations();
        return new Guest(id, details.householdId().value(),
                details.tags().stream().map(TagRef::id).collect(Collectors.toSet()), details.ageGroup(), takesSeat,
                r.side(), r.relation(), r.relationTypeId(), r.closeness());
    }

    /** CONCURRENCY §4d: the seating state's revision, from the same rows apply reads under its locks. */
    /**
     * D-111: a seat flagged because an infant sits where none of its household's adults or children
     * do. "Start over" may move such an infant to its family's table (the family rule decides), unlike
     * every other needs-attention seat, which stays where it is.
     */
    static boolean loneInfant(AssignmentRow seat) {
        return seat.needsAttention() && SeatingSql.INFANT_WITHOUT_FAMILY.equals(seat.attentionReason());
    }

    static String revision(List<TableRow> tables, List<AssignmentRow> seats) {
        return PlanRevision.of(
                tables.stream().map(t -> new PlanRevision.TableState(t.id(), t.capacity())).toList(),
                seats.stream().map(s -> new PlanRevision.SeatState(s.guestId(), s.tableId(), s.takesSeat(),
                        s.needsAttention())).toList());
    }

    /** D-116: every relation type id the model's guests carry (for their names in the prompt). */
    static Set<UUID> relationTypeIds(SeatingModel model) {
        return model.guests().values().stream().map(Guest::relationType).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
    }

    /** Every tag id the model's guests, rules, pins and tables (D-96 "from tag") mention (for their names). */
    static Set<UUID> tagIds(SeatingModel model) {
        Set<UUID> tags = model.guests().values().stream().flatMap(g -> g.tags().stream())
                .collect(Collectors.toCollection(java.util.HashSet::new));
        model.tables().stream().map(Table::groupTag).filter(java.util.Objects::nonNull).forEach(tags::add);
        List<Subject> subjects = new ArrayList<>();
        model.rules().forEach(r -> {
            subjects.add(r.a());
            subjects.add(r.b());
        });
        model.pins().forEach(p -> subjects.add(p.subject()));
        subjects.stream().filter(s -> s.type() == com.weddingflow.seating.internal.domain.suggest.SubjectType.TAG)
                .forEach(s -> tags.add(s.id()));
        return tags;
    }
}
