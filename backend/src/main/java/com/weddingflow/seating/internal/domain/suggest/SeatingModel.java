package com.weddingflow.seating.internal.domain.suggest;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.weddingflow.guest.AgeGroup;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemKind;

/**
 * Everything the AI seating suggestion and its checker know about one plan (SEAT-18…22), with real
 * ids and without a single name: the guests that are seated ({@link #fixed}) or may be seated
 * ({@link #movable}), the tables, the venue items, and the couple's hard rules and pins. The AI
 * sees an aliased copy of it (D-102); the checker works on it directly. Immutable.
 *
 * @param guests  every guest the plan involves: the fixed ones and the movable ones
 * @param tables  by number
 * @param fixed   guest → table: seats the suggestion keeps (and counts)
 * @param movable attending guests the suggestion may seat; never fixed
 */
public record SeatingModel(Map<UUID, Guest> guests, List<Table> tables, List<Area> areas, Map<UUID, UUID> fixed,
                           Set<UUID> movable, List<Rule> rules, List<Pin> pins) {

    public SeatingModel {
        guests = Map.copyOf(guests);
        tables = List.copyOf(tables);
        areas = List.copyOf(areas);
        fixed = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(fixed));
        movable = java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(movable));
        rules = List.copyOf(rules);
        pins = List.copyOf(pins);
        Set<UUID> tableIds = tables.stream().map(Table::id).collect(Collectors.toSet());
        for (Map.Entry<UUID, UUID> seat : fixed.entrySet()) {
            if (!guests.containsKey(seat.getKey()) || !tableIds.contains(seat.getValue())) {
                throw new IllegalArgumentException("fixed seat of an unknown guest or table");
            }
        }
        for (UUID guest : movable) {
            if (!guests.containsKey(guest) || fixed.containsKey(guest)) {
                throw new IllegalArgumentException("movable guest unknown or fixed");
            }
        }
    }

    /**
     * @param household the guest's household
     * @param tags      the guest's tags
     * @param takesSeat whether the guest takes a seat (D-19: a seatless infant doesn't)
     */
    public record Guest(UUID id, UUID household, Set<UUID> tags, AgeGroup ageGroup, boolean takesSeat) {

        public Guest {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(household, "household");
            tags = Set.copyOf(tags);
        }
    }

    /** A table; {@code x}/{@code y} are its canvas position (SEAT-15). */
    public record Table(UUID id, int number, int capacity, TableShape shape, int x, int y, boolean coupleTable) {
    }

    /** A venue item (D-99) as an area of the floor map: the rectangle at {@code x, y} of the given size. */
    public record Area(UUID id, VenueItemKind kind, String label, int x, int y, int width, int height) {
    }

    public record Subject(SubjectType type, UUID id) {

        public Subject {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(id, "id");
        }

        public boolean contains(Guest guest) {
            return switch (type) {
                case GUEST -> guest.id().equals(id);
                case HOUSEHOLD -> guest.household().equals(id);
                case TAG -> guest.tags().contains(id);
            };
        }
    }

    public record Rule(RuleKind kind, Subject a, Subject b) {
    }

    /** Exactly one of {@code table} (sit at it) and {@code area} (sit near it, {@link Proximity}). */
    public record Pin(Subject subject, UUID table, UUID area) {

        public Pin {
            if ((table == null) == (area == null)) {
                throw new IllegalArgumentException("a pin has exactly one target");
            }
        }
    }

    public Table table(UUID id) {
        return tables.stream().filter(t -> t.id().equals(id)).findFirst().orElse(null);
    }

    /** The guests of the model the subject covers. */
    public Set<UUID> members(Subject subject) {
        return guests.values().stream().filter(subject::contains).map(Guest::id).collect(Collectors.toSet());
    }

    /** The tables a pin allows: its table, or the tables near its area; empty when the target is gone. */
    public Set<UUID> allowedTables(Pin pin) {
        if (pin.table() != null) {
            return table(pin.table()) == null ? Set.of() : Set.of(pin.table());
        }
        Area area = areas.stream().filter(a -> a.id().equals(pin.area())).findFirst().orElse(null);
        return area == null ? Set.of() : Proximity.near(area, tables);
    }

    /** The seats a group of guests needs. */
    public int seats(Collection<UUID> group) {
        return (int) group.stream().map(guests::get).filter(Guest::takesSeat).count();
    }
}
