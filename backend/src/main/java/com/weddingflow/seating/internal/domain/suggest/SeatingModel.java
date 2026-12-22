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
import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.GuestSide;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.VenueItemKind;

/**
 * Everything the AI seating suggestion and its checker know about one plan (SEAT-18…22), with real
 * ids and without a single name: the guests that are seated ({@link #fixed}) or may be seated
 * ({@link #movable}), the tables, the venue items, and the couple's hard rules and pins. The AI
 * sees an aliased copy of it (D-102); the checker works on it directly. Immutable.
 *
 * @param guests  every guest the plan involves: the fixed ones and the movable ones
 * @param tables  the plan's tables, by number
 * @param fixed   guest → table: seats the suggestion keeps (and counts)
 * @param movable attending guests the suggestion may seat; never fixed
 * @param slots   D-115: the tables the suggestion may add, in the order they are opened, each of the
 *                plan's default size, with its number and floor-map position already chosen; as
 *                many as the venue's table limit leaves (empty: the suggestion adds none)
 * @param links   D-116 (d): guest links among the model's guests (others are dropped)
 * @param current SEAT-23 ({@code FIX_WARNINGS}): movable guest → the table the guest sits at now.
 *                Such a guest keeps that seat unless the suggestion moves them; empty in the other
 *                modes, whose movable guests have no seat
 */
public record SeatingModel(Map<UUID, Guest> guests, List<Table> tables, List<Area> areas, Map<UUID, UUID> fixed,
                           Set<UUID> movable, List<Rule> rules, List<Pin> pins, List<Table> slots, List<Link> links,
                           Map<UUID, UUID> current) {

    /** The largest capacity the checker may raise a table to (SEAT-2's limit, DB CHECK). */
    public static final int CAPACITY_MAX = 30;   // = SeatingTable.CAPACITY_MAX (a test keeps them equal)

    /** A model whose suggestion may not add tables. */
    public SeatingModel(Map<UUID, Guest> guests, List<Table> tables, List<Area> areas, Map<UUID, UUID> fixed,
                        Set<UUID> movable, List<Rule> rules, List<Pin> pins) {
        this(guests, tables, areas, fixed, movable, rules, pins, List.of(), List.of());
    }

    /** A model without guest links (D-116). */
    public SeatingModel(Map<UUID, Guest> guests, List<Table> tables, List<Area> areas, Map<UUID, UUID> fixed,
                        Set<UUID> movable, List<Rule> rules, List<Pin> pins, List<Table> slots) {
        this(guests, tables, areas, fixed, movable, rules, pins, slots, List.of());
    }

    /** A model whose movable guests have no seat yet (every mode but {@code FIX_WARNINGS}). */
    public SeatingModel(Map<UUID, Guest> guests, List<Table> tables, List<Area> areas, Map<UUID, UUID> fixed,
                        Set<UUID> movable, List<Rule> rules, List<Pin> pins, List<Table> slots, List<Link> links) {
        this(guests, tables, areas, fixed, movable, rules, pins, slots, links, Map.of());
    }

    public SeatingModel {
        guests = Map.copyOf(guests);
        Map<UUID, Guest> known = guests;
        links = links.stream().filter(l -> known.containsKey(l.a()) && known.containsKey(l.b())).toList();
        tables = List.copyOf(tables);
        slots = List.copyOf(slots);
        areas = List.copyOf(areas);
        fixed = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(fixed));
        movable = java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(movable));
        rules = List.copyOf(rules);
        pins = List.copyOf(pins);
        current = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(current));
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
        for (Table slot : slots) {
            if (tableIds.contains(slot.id())) {
                throw new IllegalArgumentException("a slot reuses a table id");
            }
        }
        for (Map.Entry<UUID, UUID> seat : current.entrySet()) {
            if (!movable.contains(seat.getKey()) || !tableIds.contains(seat.getValue())) {
                throw new IllegalArgumentException("current seat of a guest that isn't movable, or an unknown table");
            }
        }
    }

    /** SEAT-23: whether this model fixes warnings (its movable guests are seated now). */
    public boolean fixing() {
        return !current.isEmpty();
    }

    /**
     * SEAT-23: the seats each table holds before the suggestion (the fixed seats and the movable
     * guests' current ones; seat-taking guests only).
     */
    public Map<UUID, Integer> startLoad() {
        Map<UUID, Integer> load = new java.util.HashMap<>();
        fixed.forEach((g, t) -> load.merge(t, guests.get(g).takesSeat() ? 1 : 0, Integer::sum));
        current.forEach((g, t) -> load.merge(t, guests.get(g).takesSeat() ? 1 : 0, Integer::sum));
        return load;
    }

    /**
     * SEAT-23, D-107: the plan's tables that hold more seat-taking guests than their capacity before
     * the suggestion (late attendees). Such a table takes no newcomer, and may have its capacity
     * raised up to the seats it holds now ({@code OVER_CAPACITY}).
     */
    public Set<UUID> overfull() {
        Map<UUID, Integer> load = startLoad();
        return tables.stream().filter(t -> load.getOrDefault(t.id(), 0) > t.capacity()).map(Table::id)
                .collect(Collectors.toSet());
    }

    /**
     * SEAT-23: the same model with the given movable guests turned into fixed seats at their
     * current tables (a guest who stays is like a fixed seat), for {@code violations}.
     */
    public SeatingModel staying(Set<UUID> stay) {
        Map<UUID, UUID> fixedNow = new LinkedHashMap<>(fixed);
        Map<UUID, UUID> currentNow = new LinkedHashMap<>(current);
        Set<UUID> movableNow = new java.util.LinkedHashSet<>(movable);
        for (UUID g : stay) {
            UUID table = currentNow.remove(g);
            if (table != null) {
                fixedNow.put(g, table);
                movableNow.remove(g);
            }
        }
        return new SeatingModel(guests, tables, areas, fixedNow, movableNow, rules, pins, slots, links, currentNow);
    }

    /**
     * @param household    the guest's household
     * @param tags         the guest's tags
     * @param takesSeat    whether the guest takes a seat (D-19: a seatless infant doesn't)
     * @param side         D-116: whose guest, or null (not set)
     * @param relation     D-116: the effective relation (built-in, or the type's category), or null
     * @param relationType D-116: the owner-defined relation type, or null
     * @param closeness    D-116: or null
     */
    public record Guest(UUID id, UUID household, Set<UUID> tags, AgeGroup ageGroup, boolean takesSeat,
                        GuestSide side, RelationCategory relation, UUID relationType, Closeness closeness) {

        public Guest {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(household, "household");
            tags = Set.copyOf(tags);
        }

        public Guest(UUID id, UUID household, Set<UUID> tags, AgeGroup ageGroup, boolean takesSeat) {
            this(id, household, tags, ageGroup, takesSeat, null, null, null, null);
        }

        /**
         * D-116 (a): the guest's seating group, side plus relation (an owner-defined type is its own
         * relation); null when no relation is set, so unknown guests group with nobody.
         */
        public Group group() {
            if (relation == null) {
                return null;
            }
            return new Group(side, relationType != null ? relationType.toString() : relation.name());
        }
    }

    /** D-116 (a): a side (null = not set) and a relation key (a built-in code or a relation type id). */
    public record Group(GuestSide side, String relation) {
    }

    /** D-116 (d): two linked guests (a soft preference to sit together). */
    public record Link(UUID a, UUID b) {

        public Link {
            Objects.requireNonNull(a, "a");
            Objects.requireNonNull(b, "b");
        }
    }

    /**
     * A table; {@code x}/{@code y} are its canvas position (SEAT-15).
     *
     * @param groupTag the tag the table was created from (D-96 "from tag"), else null
     * @param named    the couple typed its name (D-97: not automatic), so the suggestion never removes it
     */
    public record Table(UUID id, int number, int capacity, TableShape shape, int x, int y, boolean coupleTable,
                        UUID groupTag, boolean named) {

        public Table(UUID id, int number, int capacity, TableShape shape, int x, int y, boolean coupleTable) {
            this(id, number, capacity, shape, x, y, coupleTable, null, false);
        }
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

    /** A table or a slot by id, or null. */
    public Table tableOrSlot(UUID id) {
        Table table = table(id);
        return table != null ? table : slots.stream().filter(t -> t.id().equals(id)).findFirst().orElse(null);
    }

    /** D-115: the couple's own tables the suggestion may never remove: named, pinned, or the couple's table. */
    public boolean keeps(Table table) {
        return table.named() || table.coupleTable()
                || pins.stream().anyMatch(p -> table.id().equals(p.table()));
    }

    /** The guests of the model the subject covers. */
    public Set<UUID> members(Subject subject) {
        return guests.values().stream().filter(subject::contains).map(Guest::id).collect(Collectors.toSet());
    }

    /**
     * The tables a pin allows: its table, or the tables near its area; empty when the target is gone.
     * A slot (a table the suggestion may add, D-115) is near an area only when it is within
     * {@link Proximity#NEAR_DISTANCE}; the "closest table" fallback looks at the plan's own tables,
     * and at the slots only when the plan has none, so adding a table never moves a pin.
     */
    public Set<UUID> allowedTables(Pin pin) {
        if (pin.table() != null) {
            return table(pin.table()) == null ? Set.of() : Set.of(pin.table());
        }
        Area area = areas.stream().filter(a -> a.id().equals(pin.area())).findFirst().orElse(null);
        if (area == null) {
            return Set.of();
        }
        if (tables.isEmpty()) {
            return Proximity.near(area, slots);
        }
        Set<UUID> near = new java.util.HashSet<>(Proximity.near(area, tables));
        slots.stream().filter(s -> Proximity.within(area, s)).forEach(s -> near.add(s.id()));
        return Set.copyOf(near);
    }

    /** D-116 (d): each guest's linked guests in the model. */
    public Map<UUID, Set<UUID>> linkedGuests() {
        Map<UUID, Set<UUID>> out = new java.util.HashMap<>();
        for (Link l : links) {
            out.computeIfAbsent(l.a(), k -> new java.util.HashSet<>()).add(l.b());
            out.computeIfAbsent(l.b(), k -> new java.util.HashSet<>()).add(l.a());
        }
        return out;
    }

    /** The couple's table, or null. */
    public Table coupleTable() {
        return tables.stream().filter(Table::coupleTable).findFirst().orElse(null);
    }

    /** The seats a group of guests needs. */
    public int seats(Collection<UUID> group) {
        return (int) group.stream().map(guests::get).filter(Guest::takesSeat).count();
    }
}
