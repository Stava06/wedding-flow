package com.weddingflow.seating.internal.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.guest.GuestSeating.SeatingGuest;
import com.weddingflow.seating.internal.domain.suggest.SeatingChecker;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.persistence.SeatingSql;
import com.weddingflow.seating.internal.persistence.SeatingSql.AssignmentRow;
import com.weddingflow.seating.internal.persistence.SeatingSql.TableRow;
import com.weddingflow.shared.GuestId;

/**
 * SEAT-23 ("Fix warnings", D-103): the plan's warnings and what a fix may change, from the rows the
 * run reads. The warnings, as the seating page shows them:
 * <ul>
 *   <li>a seat flagged {@code DECLINED} (D-15): the fix unseats the guest; it counts against its
 *       table until then;</li>
 *   <li>a table over capacity (D-107: late attendees), counted with every seat on it, the declined
 *       ones too: the attending guests seated there may move, or the table may be raised;</li>
 *   <li>a seat flagged {@code INFANT_WITHOUT_FAMILY} (D-111) of an attending infant: it may move to
 *       its family's table.</li>
 * </ul>
 * Everyone else keeps their seat (fixed).
 *
 * @param declined the seats the fix removes (flagged {@code DECLINED})
 * @param movable  guest → takes a seat, for the guests the fix may move
 * @param current  each movable guest's table now
 * @param fixed    the seats the fix keeps
 * @param warnings the warnings, none fixed yet
 */
record WarningSeats(List<AssignmentRow> declined, Map<UUID, Boolean> movable, Map<UUID, UUID> current,
                    List<AssignmentRow> fixed, List<SuggestionDraft.Warning> warnings) {

    static WarningSeats of(List<TableRow> tables, List<AssignmentRow> seats, Set<GuestId> attending,
                           Map<GuestId, SeatingGuest> details) {
        Map<UUID, Integer> load = new HashMap<>();
        seats.forEach(s -> load.merge(s.tableId(), s.takesSeat() ? 1 : 0, Integer::sum));
        Map<UUID, TableRow> byId = new LinkedHashMap<>();
        tables.forEach(t -> byId.put(t.id(), t));
        List<SuggestionDraft.Warning> warnings = new ArrayList<>();
        tables.stream().sorted(java.util.Comparator.comparingInt(TableRow::number)).forEach(t -> {
            int seated = load.getOrDefault(t.id(), 0);
            if (seated > t.capacity()) {
                warnings.add(new SuggestionDraft.Warning(SuggestionDraft.WarningKind.OVER_CAPACITY, t.id(), null,
                        seated, t.capacity(), false));
            }
        });
        List<AssignmentRow> declined = new ArrayList<>();
        Map<UUID, Integer> loadAfter = new HashMap<>(load);
        for (AssignmentRow s : seats) {
            TableRow t = byId.get(s.tableId());
            if (t == null) {
                continue;
            }
            if (s.needsAttention() && SeatingSql.DECLINED.equals(s.attentionReason())) {
                declined.add(s);
                loadAfter.merge(s.tableId(), s.takesSeat() ? -1 : 0, Integer::sum);
                warnings.add(new SuggestionDraft.Warning(SuggestionDraft.WarningKind.DECLINED, t.id(), s.guestId(),
                        load.getOrDefault(t.id(), 0), t.capacity(), false));
            } else if (SuggestionModels.loneInfant(s)) {
                warnings.add(new SuggestionDraft.Warning(SuggestionDraft.WarningKind.INFANT_WITHOUT_FAMILY, t.id(),
                        s.guestId(), load.getOrDefault(t.id(), 0), t.capacity(), false));
            }
        }
        Map<UUID, Boolean> movable = new LinkedHashMap<>();
        Map<UUID, UUID> current = new LinkedHashMap<>();
        List<AssignmentRow> fixed = new ArrayList<>();
        for (AssignmentRow s : seats) {
            if (declined.contains(s)) {
                continue;
            }
            TableRow t = byId.get(s.tableId());
            SeatingGuest guest = details.get(GuestId.of(s.guestId()));
            boolean over = t != null && loadAfter.getOrDefault(t.id(), 0) > t.capacity();
            boolean mayMove = t != null && guest != null && attending.contains(GuestId.of(s.guestId()))
                    && (over || SuggestionModels.loneInfant(s));
            if (mayMove) {
                movable.put(s.guestId(), s.takesSeat());
                current.put(s.guestId(), s.tableId());
            } else {
                fixed.add(s);
            }
        }
        return new WarningSeats(declined, movable, current, fixed, warnings);
    }

    /** The warnings, each marked fixed or not by the draft's outcome. */
    List<SuggestionDraft.Warning> settled(SeatingModel model, SeatingChecker.Outcome outcome) {
        Map<UUID, Integer> load = new HashMap<>();
        model.fixed().forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        outcome.placed().forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        List<SuggestionDraft.Warning> out = new ArrayList<>();
        for (SuggestionDraft.Warning w : warnings) {
            boolean fixedNow = switch (w.kind()) {
                case DECLINED -> true;
                case OVER_CAPACITY -> {
                    Integer capacity = outcome.capacityOf(model, w.tableId());
                    yield capacity != null && load.getOrDefault(w.tableId(), 0) <= capacity;
                }
                case INFANT_WITHOUT_FAMILY -> {
                    UUID to = outcome.placed().get(w.guestId());
                    yield to != null && !to.equals(w.tableId());
                }
            };
            out.add(new SuggestionDraft.Warning(w.kind(), w.tableId(), w.guestId(), w.seats(), w.capacity(), fixedNow));
        }
        return out;
    }
}
