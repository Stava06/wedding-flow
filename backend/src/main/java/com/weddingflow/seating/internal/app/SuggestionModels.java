package com.weddingflow.seating.internal.app;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.guest.GuestSeating.TagRef;
import com.weddingflow.seating.internal.domain.suggest.PlanRevision;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Area;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.VenueItemRow;
import com.weddingflow.seating.internal.persistence.SuggestionSql.PinRow;
import com.weddingflow.seating.internal.persistence.SuggestionSql.RuleRow;
import com.weddingflow.shared.GuestId;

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
                        t.coupleTable())).toList(),
                items.stream().map(i -> new Area(i.id(), i.kind(), i.label(), i.posX(), i.posY(), i.width(),
                        i.height())).toList(),
                fixedSeats, movable.keySet(),
                rules.stream().map(r -> new Rule(r.kind(), new Subject(r.aType(), r.aId()),
                        new Subject(r.bType(), r.bId()))).toList(),
                pins.stream().map(p -> new Pin(new Subject(p.subjectType(), p.subjectId()), p.tableId(),
                        p.venueItemId())).toList());
    }

    /** A guest the guest module no longer knows (gone meanwhile) is a household of its own with no tags. */
    private static Guest guest(UUID id, SeatingGuest details, boolean takesSeat) {
        if (details == null) {
            return new Guest(id, id, Set.of(), null, takesSeat);
        }
        return new Guest(id, details.householdId().value(),
                details.tags().stream().map(TagRef::id).collect(Collectors.toSet()), details.ageGroup(), takesSeat);
    }

    /** CONCURRENCY §4d: the seating state's revision, from the same rows apply reads under its locks. */
    static String revision(List<TableRow> tables, List<AssignmentRow> seats) {
        return PlanRevision.of(
                tables.stream().map(t -> new PlanRevision.TableState(t.id(), t.capacity())).toList(),
                seats.stream().map(s -> new PlanRevision.SeatState(s.guestId(), s.tableId(), s.takesSeat(),
                        s.needsAttention())).toList());
    }

    /** Every tag id the model's guests, rules and pins mention (for their names). */
    static Set<UUID> tagIds(SeatingModel model) {
        Set<UUID> tags = model.guests().values().stream().flatMap(g -> g.tags().stream())
                .collect(Collectors.toCollection(java.util.HashSet::new));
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
