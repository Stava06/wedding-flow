package com.weddingflow.seating.internal.domain.suggest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.weddingflow.guest.Closeness;
import com.weddingflow.guest.RelationCategory;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Group;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;

/**
 * The deterministic safety net of the AI seating suggestion (D-101, SEAT-18): whatever the AI
 * proposes, only a placement that keeps every hard rule reaches the couple or the database.
 *
 * <p>Hard rules, checked over the fixed seats plus the proposed ones:
 * <ol>
 *   <li><b>Placeable guests only:</b> a proposal for a guest who isn't movable (unknown, already
 *       seated, not attending) or for a table that doesn't exist is dropped; each guest gets at
 *       most one seat (a map can't hold two).</li>
 *   <li><b>Households together:</b> a household's seated members share one table, unless it needs
 *       more seats than the plan's largest table (then each member is placed on their own).</li>
 *   <li><b>Pins</b> (D-104 b): a subject's guests sit at the pinned table, or near the pinned
 *       venue item ({@link Proximity}).</li>
 *   <li><b>TOGETHER</b> and <b>APART</b> rules (D-104 a).</li>
 *   <li><b>Capacity</b> (SEAT-5, D-19): the seat-taking guests at a table never exceed its
 *       capacity. A table that is already over capacity through fixed seats (D-107's late
 *       attendees) gets no proposed guest at all: the checker never makes a table worse.</li>
 * </ol>
 *
 * <p><b>Table changes (D-115).</b> A suggestion may also change the tables, and the checker holds
 * those changes to the owner's rules:
 * <ul>
 *   <li><b>Add</b> tables only from the model's {@link SeatingModel#slots() slots} (the plan's
 *       default size, the venue's table limit, numbers and positions chosen by the caller). The AI
 *       opens the ones it names; the greedy pass opens the next slot when a unit fits no existing
 *       table. A slot nobody ends up at is not added.</li>
 *   <li><b>Remove</b> only a table the proposal asks to remove, that the outcome leaves empty, and
 *       that the couple doesn't keep ({@link SeatingModel#keeps}: a name they typed, a pin, the
 *       couple's table). Fixed seats are never moved, so a table with fixed seats is never
 *       removed: in {@code FILL_EMPTY} every seated guest is fixed, so a table that had guests
 *       stays.</li>
 *   <li><b>Raise</b> a capacity (never lower it, at most {@link SeatingModel#CAPACITY_MAX}), and
 *       only to the seats the outcome uses there, when the table is a <em>friends table</em>
 *       ({@link #friendsTable}) or the raise keeps a <em>whole household together with another
 *       household</em> ({@link #householdTogether}). Any other raise is undone, and the guests
 *       who then don't fit are removed as for capacity.</li>
 * </ul>
 * Violations are repaired by <em>removing</em> proposed placements, whole households at a time
 * ("units"), in the order above. Removal never breaks a rule an earlier step established, so one
 * pass leaves a valid placement. {@link #repair} then runs a greedy pass that seats the unplaced
 * units wherever every rule allows; {@link #validate} (used at apply) doesn't, and reports what it
 * removed. Fixed seats are never moved; a rule only fixed seats break is left alone (the couple's
 * own doing). Deterministic: the same input gives the same output.
 *
 * <p><b>Fixing warnings (SEAT-23).</b> When the model's movable guests already sit somewhere
 * ({@link SeatingModel#current()}, {@code FIX_WARNINGS}), the run never leaves one of them without a
 * seat: a guest the checker removes and the greedy pass can't seat elsewhere goes back to the
 * current seat, and so do the members of its household the run had moved (a fix never splits a
 * household). A table where a movable guest sits now takes no newcomer, so it only loses guests.
 * The only raise is {@link RaiseReason#OVER_CAPACITY}: a table that was over capacity before the
 * run ({@link SeatingModel#overfull()}, D-107), up to the seats it held then, at most
 * {@link SeatingModel#CAPACITY_MAX}; after the greedy pass, {@link #repair} raises it so when its
 * guests had nowhere else to go. While the greedy pass runs, the current seats of guests not
 * placed yet stay reserved, so putting a guest back never makes a table fuller than it was.
 */
public final class SeatingChecker {

    /** A movable guest without a seat in the outcome, and why. */
    public record Unplaced(UUID guest, UnplacedReason reason) {
    }

    /** D-115: why a table's capacity may be raised. */
    public enum RaiseReason {
        /** {@link #friendsTable}: a table from a tag, or households that share a tag. */
        FRIENDS_TABLE,
        /** {@link #householdTogether}: the raise keeps a whole household with another household. */
        HOUSEHOLD_TOGETHER,
        /**
         * SEAT-23: the table was over capacity before the suggestion (D-107) and is raised, at most
         * to the seats it held then, instead of moving its guests.
         */
        OVER_CAPACITY
    }

    /** A raised capacity: {@code from} the table's size (a slot's: the default) {@code to} the seats used. */
    public record CapacityChange(UUID table, int from, int to, RaiseReason reason) {
    }

    /**
     * What a suggestion proposes (D-115 adds the table changes).
     *
     * @param seats      movable guest → table or slot id
     * @param newTables  slot ids the proposal opens (a slot a seat points at is opened too)
     * @param capacities table or slot id → the capacity proposed for it
     * @param removals   tables the proposal removes
     */
    public record Proposal(Map<UUID, UUID> seats, List<UUID> newTables, Map<UUID, Integer> capacities,
                           Set<UUID> removals) {

        public Proposal {
            seats = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(seats));
            newTables = List.copyOf(newTables);
            capacities = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(capacities));
            removals = java.util.Collections.unmodifiableSet(new java.util.LinkedHashSet<>(removals));
        }

        /** Seats only, no table change. */
        public static Proposal of(Map<UUID, UUID> seats) {
            return new Proposal(seats, List.of(), Map.of(), Set.of());
        }
    }

    /**
     * @param placed   movable guest → table, the proposal's order first, then the greedy additions
     * @param unplaced repair: every movable guest without a seat; validate: every proposed guest that
     *                 was removed or not placeable
     * @param added    the slots the outcome uses (D-115), in slot order, at the default size
     * @param raised   the capacities raised (D-115): plan tables and added ones
     * @param removed  the plan's tables the outcome removes (D-115), in the proposal's order
     */
    public record Outcome(Map<UUID, UUID> placed, List<Unplaced> unplaced, List<Table> added,
                          List<CapacityChange> raised, List<UUID> removed) {

        public Outcome {
            placed = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(placed));
            unplaced = List.copyOf(unplaced);
            added = List.copyOf(added);
            raised = List.copyOf(raised);
            removed = List.copyOf(removed);
        }

        public Outcome(Map<UUID, UUID> placed, List<Unplaced> unplaced) {
            this(placed, unplaced, List.of(), List.of(), List.of());
        }

        /** The capacity the outcome gives a table or added slot, or null when it neither has nor adds it. */
        public Integer capacityOf(SeatingModel model, UUID table) {
            for (CapacityChange c : raised) {
                if (c.table().equals(table)) {
                    return c.to();
                }
            }
            Table t = model.table(table);
            if (t == null) {
                t = added.stream().filter(a -> a.id().equals(table)).findFirst().orElse(null);
            }
            return t == null ? null : t.capacity();
        }

        /**
         * The outcome without the given guests (D-111 at apply: infants left out after the check),
         * settled again: an added table nobody sits at any more is dropped, and a raise shrinks to
         * the seats still used (dropped when the table's own size is enough).
         */
        public Outcome without(SeatingModel model, Map<UUID, UnplacedReason> dropped) {
            if (dropped.isEmpty()) {
                return this;
            }
            Map<UUID, UUID> kept = new LinkedHashMap<>(placed);
            List<Unplaced> out = new ArrayList<>(unplaced);
            dropped.forEach((g, reason) -> {
                if (kept.remove(g) != null) {
                    out.add(new Unplaced(g, reason));
                }
            });
            Map<UUID, Integer> load = loads(model, kept);
            Set<UUID> used = new HashSet<>(kept.values());
            List<Table> stillAdded = added.stream().filter(t -> used.contains(t.id())).toList();
            List<CapacityChange> stillRaised = new ArrayList<>();
            for (CapacityChange c : raised) {
                int to = Math.min(c.to(), load.getOrDefault(c.table(), 0));
                if (to > c.from() && (model.table(c.table()) != null || used.contains(c.table()))) {
                    stillRaised.add(new CapacityChange(c.table(), c.from(), to, c.reason()));
                }
            }
            return new Outcome(kept, out, stillAdded, stillRaised, removed);
        }

        private static Map<UUID, Integer> loads(SeatingModel model, Map<UUID, UUID> placed) {
            Map<UUID, Integer> load = new HashMap<>();
            model.fixed().forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
            placed.forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
            return load;
        }
    }

    private SeatingChecker() {
    }

    /** Validates the proposal, removes what breaks a rule, then seats the rest greedily. */
    public static Outcome repair(SeatingModel model, Map<UUID, UUID> proposed) {
        return repair(model, Proposal.of(proposed));
    }

    /** As {@link #repair(SeatingModel, Map)}, with table changes (D-115); the greedy pass may add tables. */
    public static Outcome repair(SeatingModel model, Proposal proposal) {
        return new Run(model).run(proposal, true);
    }

    /** Validates the proposal and removes what breaks a rule; no greedy pass (apply, D-103). */
    public static Outcome validate(SeatingModel model, Map<UUID, UUID> proposed) {
        return validate(model, Proposal.of(proposed));
    }

    /** As {@link #validate(SeatingModel, Map)}, with table changes (D-115); adds only the proposed slots. */
    public static Outcome validate(SeatingModel model, Proposal proposal) {
        return new Run(model).run(proposal, false);
    }

    /**
     * D-115 (a) as amended by D-116 (c), the one definition of a <b>friends table</b>: a table
     * created from a tag (D-96, {@code group_tag_id}), or one whose guests come from two or more
     * households that are all friends: every household there has a guest at the table whose
     * relation is {@link RelationCategory#FRIENDS} (a built-in FRIENDS or a relation type of that
     * category; a plus-one counts through its bringer's household). Only when no guest at the
     * table has a relation set does the old tag rule decide (every household there has a guest
     * with one shared tag). A table of one household is a family table, never a friends table,
     * unless it was created from a tag.
     *
     * @param seated the guests at the table (fixed and proposed)
     */
    public static boolean friendsTable(SeatingModel model, Table table, Collection<UUID> seated) {
        if (table.groupTag() != null) {
            return true;
        }
        Map<UUID, Set<UUID>> tagsByHousehold = new HashMap<>();
        Map<UUID, Boolean> friendsByHousehold = new HashMap<>();
        boolean relationsSet = false;
        for (UUID g : seated) {
            Guest guest = model.guests().get(g);
            tagsByHousehold.computeIfAbsent(guest.household(), h -> new HashSet<>()).addAll(guest.tags());
            friendsByHousehold.merge(guest.household(), guest.relation() == RelationCategory.FRIENDS,
                    Boolean::logicalOr);
            relationsSet |= guest.relation() != null;
        }
        if (tagsByHousehold.size() < 2) {
            return false;
        }
        if (relationsSet) {
            return !friendsByHousehold.containsValue(Boolean.FALSE);
        }
        Set<UUID> shared = null;
        for (Set<UUID> tags : tagsByHousehold.values()) {
            if (shared == null) {
                shared = new HashSet<>(tags);
            } else {
                shared.retainAll(tags);
            }
        }
        return !shared.isEmpty();
    }

    /**
     * D-115 (b): a raise of {@code over} seats keeps a whole household together with another
     * household. The table seats two or more households, and one of them sits there whole (every
     * member of it with a seat, fixed or proposed, is at this table, and at least one is proposed)
     * and takes at least {@code over} seats there, so the raise is what lets that household join.
     *
     * @param seat every seat of the outcome, fixed and proposed (guest → table)
     */
    public static boolean householdTogether(SeatingModel model, UUID table, Map<UUID, UUID> seat,
                                            Set<UUID> proposed, int over) {
        Map<UUID, List<UUID>> here = new LinkedHashMap<>();
        seat.forEach((g, t) -> {
            if (t.equals(table)) {
                here.computeIfAbsent(model.guests().get(g).household(), h -> new ArrayList<>()).add(g);
            }
        });
        if (here.size() < 2) {
            return false;
        }
        for (Map.Entry<UUID, List<UUID>> household : here.entrySet()) {
            List<UUID> members = household.getValue();
            boolean whole = seat.entrySet().stream()
                    .filter(e -> model.guests().get(e.getKey()).household().equals(household.getKey()))
                    .allMatch(e -> e.getValue().equals(table));
            if (whole && members.stream().anyMatch(proposed::contains) && model.seats(members) >= over) {
                return true;
            }
        }
        return false;
    }

    /**
     * Every hard rule the placement (fixed seats plus {@code placed}) breaks, as text; empty when it
     * is valid. Independent of the repair code, for tests and as an assertion before a write.
     */
    public static List<String> violations(SeatingModel model, Map<UUID, UUID> placed) {
        return violations(model, new Outcome(placed, List.of()));
    }

    /** As {@link #violations(SeatingModel, Map)}, with the outcome's table changes (D-115). */
    public static List<String> violations(SeatingModel model, Outcome outcome) {
        return violations(model, outcome, model.fixing());
    }

    /** {@code fixing}: SEAT-23's rules apply (the model, or the one it was made from, fixes warnings). */
    private static List<String> violations(SeatingModel model, Outcome outcome, boolean fixing) {
        if (model.fixing()) {                         // SEAT-23: a guest who stays is like a fixed seat
            Set<UUID> stay = new HashSet<>();
            outcome.placed().forEach((g, t) -> {
                if (t.equals(model.current().get(g))) {
                    stay.add(g);
                }
            });
            if (!stay.isEmpty()) {
                Map<UUID, UUID> moved = new LinkedHashMap<>(outcome.placed());
                moved.keySet().removeAll(stay);
                return violations(model.staying(stay), new Outcome(moved, outcome.unplaced(), outcome.added(),
                        outcome.raised(), outcome.removed()), true);
            }
        }
        List<String> out = new ArrayList<>();
        Map<UUID, UUID> placed = outcome.placed();
        Set<UUID> overfull = fixing ? model.overfull() : Set.of();
        Map<UUID, Integer> startLoad = model.startLoad();
        Set<UUID> closed = new HashSet<>(model.current().values());   // the tables movable guests left
        placed.forEach((g, t) -> {
            if (overfull.contains(t) || closed.contains(t)) {
                out.add("newcomer at a table whose guests may move: " + g);
            }
        });
        Map<UUID, UUID> all = new HashMap<>(model.fixed());
        Map<UUID, Table> tables = new LinkedHashMap<>();
        model.tables().forEach(t -> tables.put(t.id(), t));
        Set<UUID> slotIds = model.slots().stream().map(Table::id).collect(Collectors.toSet());
        for (Table added : outcome.added()) {
            if (!slotIds.contains(added.id())) {
                out.add("added table is not a slot: " + added.id());
            }
            tables.put(added.id(), added);
        }
        for (UUID removed : outcome.removed()) {
            Table t = model.table(removed);
            if (t == null) {
                out.add("removed table unknown: " + removed);
            } else if (model.keeps(t)) {
                out.add("removed a table the couple keeps: table " + t.number());
            }
            tables.remove(removed);
        }
        placed.forEach((guest, table) -> {
            if (!model.movable().contains(guest)) {
                out.add("not movable: " + guest);
            }
            if (!tables.containsKey(table)) {
                out.add("unknown table: " + table);
            }
            all.put(guest, table);
        });
        for (UUID removed : outcome.removed()) {
            if (all.containsValue(removed)) {
                out.add("removed table not empty: " + removed);
            }
        }
        Map<UUID, Integer> load = new HashMap<>();
        all.forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        Map<UUID, Integer> capacity = new HashMap<>();
        tables.values().forEach(t -> capacity.put(t.id(), t.capacity()));
        for (CapacityChange c : outcome.raised()) {
            Table t = tables.get(c.table());
            if (t == null) {
                out.add("raised an unknown table: " + c.table());
                continue;
            }
            if (c.from() != t.capacity() || c.to() <= c.from() || c.to() > SeatingModel.CAPACITY_MAX) {
                out.add("raise out of range: table " + t.number());
            }
            if (c.to() > load.getOrDefault(t.id(), 0)) {
                out.add("raised more than needed: table " + t.number());
            }
            List<UUID> here = all.entrySet().stream().filter(e -> e.getValue().equals(t.id()))
                    .map(Map.Entry::getKey).toList();
            boolean justified = switch (c.reason()) {
                case FRIENDS_TABLE -> friendsTable(model, t, here);
                case HOUSEHOLD_TOGETHER -> householdTogether(model, t.id(), all, placed.keySet(), c.to() - c.from());
                case OVER_CAPACITY -> overfull.contains(t.id()) && c.to() <= startLoad.getOrDefault(t.id(), 0);
            };
            if (!justified) {
                out.add("raise not allowed: table " + t.number());
            }
            capacity.put(t.id(), c.to());
        }
        for (Table table : tables.values()) {
            int l = load.getOrDefault(table.id(), 0);
            boolean movableHere = placed.values().stream().anyMatch(table.id()::equals);
            if (l > capacity.get(table.id()) && movableHere) {
                out.add("over capacity with proposed guests: table " + table.number());
            }
        }
        int maxCapacity = Run.maxCapacity(model);
        Map<UUID, List<UUID>> households = model.guests().values().stream()
                .collect(Collectors.groupingBy(Guest::household, Collectors.mapping(Guest::id, Collectors.toList())));
        households.forEach((household, members) -> {
            if (model.seats(members) > maxCapacity) {
                return;
            }
            checkSameTable("household " + household, members, model, placed, out);
        });
        for (Pin pin : model.pins()) {
            Set<UUID> allowed = model.allowedTables(pin);
            for (UUID g : model.members(pin.subject())) {
                if (placed.containsKey(g) && !allowed.contains(placed.get(g))) {
                    out.add("pin broken: " + g);
                }
            }
        }
        for (Rule rule : model.rules()) {
            Set<UUID> a = model.members(rule.a());
            Set<UUID> b = model.members(rule.b());
            if (rule.kind() == RuleKind.TOGETHER) {
                Set<UUID> union = new HashSet<>(a);
                union.addAll(b);
                checkSameTable("together rule", union, model, placed, out);
            } else {
                for (UUID x : a) {
                    for (UUID y : b) {
                        if (x.equals(y) || b.contains(x) || a.contains(y)) {   // a guest on both sides is apart from no one
                            continue;
                        }
                        UUID tx = all.get(x);
                        if (tx != null && tx.equals(all.get(y)) && (placed.containsKey(x) || placed.containsKey(y))) {
                            out.add("apart rule broken: " + x + " " + y);
                        }
                    }
                }
            }
        }
        return out;
    }

    /** The proposed members share one table, which is one of the fixed members' tables if any. */
    private static void checkSameTable(String what, Iterable<UUID> members, SeatingModel model,
                                       Map<UUID, UUID> placed, List<String> out) {
        Set<UUID> movableTables = new HashSet<>();
        Set<UUID> fixedTables = new HashSet<>();
        for (UUID g : members) {
            if (placed.containsKey(g)) {
                movableTables.add(placed.get(g));
            } else if (model.fixed().containsKey(g)) {
                fixedTables.add(model.fixed().get(g));
            }
        }
        if (movableTables.size() > 1 || (movableTables.size() == 1 && !fixedTables.isEmpty()
                && !fixedTables.containsAll(movableTables))) {
            out.add(what + " split");
        }
    }

    /** D-116: the weights of the greedy pass's soft preferences ({@code Run#affinity}). */
    /** A link outweighs any group affinity at one table (at most 30 seats × {@code FAMILY_WEIGHT}). */
    static final int LINK_WEIGHT = 100;
    static final int FAMILY_WEIGHT = 3;
    static final int GROUP_WEIGHT = 2;

    /** One checker run over a mutable placement. */
    private static final class Run {

        private final SeatingModel model;
        /** The usable tables: the plan's, then the slots opened so far. */
        private final Map<UUID, Table> tables = new LinkedHashMap<>();
        /** The slots not opened yet, in order. */
        private final java.util.ArrayDeque<Table> closed = new java.util.ArrayDeque<>();
        /** Each usable table's capacity now: its own, or a proposed raise. */
        private final Map<UUID, Integer> capacity = new HashMap<>();
        private final Map<UUID, RaiseReason> raises = new LinkedHashMap<>();
        private final int maxCapacity;
        private final Map<UUID, List<UUID>> householdMembers = new LinkedHashMap<>();
        /** Every seat: fixed ones and the movable placements. */
        private final Map<UUID, UUID> seat = new HashMap<>();
        /** The movable placements, in order. */
        private final Map<UUID, UUID> placed = new LinkedHashMap<>();
        private final Map<UUID, Integer> load = new HashMap<>();
        private final Map<UUID, UnplacedReason> removed = new LinkedHashMap<>();
        private final Map<UUID, Set<UUID>> pinAllowed = new HashMap<>();
        private final List<Set<UUID>> ruleA = new ArrayList<>();
        private final List<Set<UUID>> ruleB = new ArrayList<>();
        /** D-116 (d): each guest's linked guests. */
        private final Map<UUID, Set<UUID>> linked;
        /** SEAT-23: the tables over capacity before the run, and every table's seats then. */
        private final Set<UUID> overfull;
        /** SEAT-23: the tables where a movable guest sits now; they take no newcomer. */
        private final Set<UUID> leaving;
        private final Map<UUID, Integer> startLoad;

        Run(SeatingModel model) {
            this.model = model;
            this.linked = model.linkedGuests();
            this.overfull = model.fixing() ? model.overfull() : Set.of();
            this.leaving = new HashSet<>(model.current().values());
            this.startLoad = model.startLoad();
            model.tables().forEach(this::open);
            closed.addAll(model.slots());
            maxCapacity = maxCapacity(model);
            model.guests().values().stream().sorted(Comparator.comparing(Guest::id))
                    .forEach(g -> householdMembers.computeIfAbsent(g.household(), h -> new ArrayList<>()).add(g.id()));
            model.fixed().forEach(this::put);
            for (Pin pin : model.pins()) {
                pinAllowed.put(pinKey(pin), model.allowedTables(pin));
            }
            for (Rule rule : model.rules()) {
                ruleA.add(model.members(rule.a()));
                ruleB.add(model.members(rule.b()));
            }
        }

        /**
         * The size above which a household may split: the largest table the plan has, or the
         * default size of the tables it may add. A raise doesn't count (it is only kept when a
         * household is whole, {@link #householdTogether}).
         */
        static int maxCapacity(SeatingModel model) {
            return java.util.stream.Stream.concat(model.tables().stream(), model.slots().stream())
                    .mapToInt(Table::capacity).max().orElse(0);
        }

        private static UUID pinKey(Pin pin) {
            return UUID.nameUUIDFromBytes((pin.subject().type() + ":" + pin.subject().id()).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
        }

        private void open(Table table) {
            tables.put(table.id(), table);
            capacity.put(table.id(), table.capacity());
        }

        private int capacity(UUID table) {
            return capacity.get(table);
        }

        Outcome run(Proposal proposal, boolean greedy) {
            openProposedSlots(proposal);
            proposal.capacities().forEach((table, requested) -> {
                Table t = tables.get(table);
                if (t != null && requested != null && requested > t.capacity()) {
                    capacity.put(table, Math.min(requested, SeatingModel.CAPACITY_MAX));
                }
            });
            List<Unplaced> notPlaceable = new ArrayList<>();
            proposal.seats().forEach((guest, table) -> {
                if (!model.movable().contains(guest) || placed.containsKey(guest)) {
                    if (!greedy && !model.movable().contains(guest)) {
                        notPlaceable.add(new Unplaced(guest, UnplacedReason.NOT_PLACEABLE));
                    }
                } else if (!tables.containsKey(table)) {
                    removed.put(guest, UnplacedReason.TABLE_GONE);
                } else {
                    put(guest, table);
                    placed.put(guest, table);
                }
            });
            householdsTogether();
            pins();
            together();
            apart();
            capacity();
            settleRaises();
            List<Unplaced> unplaced = new ArrayList<>(notPlaceable);
            if (greedy) {
                unplaced.addAll(seatTheRest());
            } else {
                removed.forEach((g, reason) -> unplaced.add(new Unplaced(g, reason)));
            }
            List<Unplaced> left = unplaced;
            if (greedy && model.fixing()) {
                left = putBack(unplaced);
                raiseOverfull();
            }
            return new Outcome(placed, left, addedSlots(), raised(), removals(proposal));
        }

        /** D-115: the slots the proposal names or seats someone at, in slot order. */
        private void openProposedSlots(Proposal proposal) {
            Set<UUID> wanted = new HashSet<>(proposal.newTables());
            wanted.addAll(proposal.seats().values());
            List<Table> stay = new ArrayList<>();
            while (!closed.isEmpty()) {
                Table slot = closed.poll();
                if (wanted.contains(slot.id())) {
                    open(slot);
                } else {
                    stay.add(slot);
                }
            }
            closed.addAll(stay);
        }

        // ---- removal steps --------------------------------------------------------------------

        private void householdsTogether() {
            for (List<UUID> members : householdMembers.values()) {
                if (exempt(members)) {
                    continue;
                }
                UUID target = target(members);
                if (target != null) {
                    members.stream().filter(placed::containsKey).filter(g -> !placed.get(g).equals(target)).toList()
                            .forEach(g -> remove(g, UnplacedReason.RULE_CONFLICT));
                }
            }
        }

        private void pins() {
            for (Pin pin : model.pins()) {
                Set<UUID> allowed = pinAllowed.get(pinKey(pin));
                for (UUID g : sorted(model.members(pin.subject()))) {
                    if (placed.containsKey(g) && !allowed.contains(placed.get(g))) {
                        removeUnit(g, UnplacedReason.RULE_CONFLICT);
                    }
                }
            }
        }

        private void together() {
            for (int i = 0; i < model.rules().size(); i++) {
                if (model.rules().get(i).kind() != RuleKind.TOGETHER) {
                    continue;
                }
                Set<UUID> union = new HashSet<>(ruleA.get(i));
                union.addAll(ruleB.get(i));
                List<UUID> members = sorted(union);
                UUID target = target(members);
                if (target != null) {
                    members.stream().filter(placed::containsKey).filter(g -> !placed.get(g).equals(target)).toList()
                            .forEach(g -> removeUnit(g, UnplacedReason.RULE_CONFLICT));
                }
            }
        }

        private void apart() {
            for (int i = 0; i < model.rules().size(); i++) {
                if (model.rules().get(i).kind() != RuleKind.APART) {
                    continue;
                }
                Set<UUID> a = ruleA.get(i);
                Set<UUID> b = ruleB.get(i);
                for (UUID table : tables.keySet()) {
                    while (true) {
                        List<UUID> aHere = onlyOneSide(a, b, table);
                        List<UUID> bHere = onlyOneSide(b, a, table);
                        if (aHere.isEmpty() || bHere.isEmpty()) {
                            break;
                        }
                        List<UUID> aMovable = aHere.stream().filter(placed::containsKey).toList();
                        List<UUID> bMovable = bHere.stream().filter(placed::containsKey).toList();
                        if (aMovable.isEmpty() && bMovable.isEmpty()) {
                            break;                                    // only fixed seats: the couple's doing
                        }
                        boolean aFixed = aMovable.size() < aHere.size();
                        boolean bFixed = bMovable.size() < bHere.size();
                        List<UUID> drop;
                        if (aFixed && !bFixed) {
                            drop = bMovable;
                        } else if (bFixed && !aFixed) {
                            drop = aMovable;
                        } else if (aFixed) {
                            drop = new ArrayList<>(aMovable);
                            drop.addAll(bMovable);
                        } else {
                            drop = model.seats(aMovable) < model.seats(bMovable) ? aMovable : bMovable;
                        }
                        if (drop.isEmpty()) {
                            break;
                        }
                        drop.forEach(g -> removeUnit(g, UnplacedReason.RULE_CONFLICT));
                    }
                }
            }
        }

        /** The guests of {@code side} seated at the table who aren't in {@code other} too. */
        private List<UUID> onlyOneSide(Set<UUID> side, Set<UUID> other, UUID table) {
            return sorted(side).stream().filter(g -> !other.contains(g) && table.equals(seat.get(g))).toList();
        }

        private void capacity() {
            for (Table table : tables.values()) {
                overflow(table.id());
            }
        }

        /** Removes the last proposed units at the table until it fits its current capacity. */
        private void overflow(UUID table) {
            List<UUID> here = new ArrayList<>(placed.entrySet().stream()
                    .filter(e -> e.getValue().equals(table)).map(Map.Entry::getKey).toList());
            while (load.getOrDefault(table, 0) > capacity(table) && !here.isEmpty()) {
                UUID last = here.getLast();
                List<UUID> unit = unitPlacedWith(last);
                unit.forEach(g -> remove(g, UnplacedReason.NO_ROOM));
                here.removeAll(unit);
            }
        }

        /**
         * D-115: a proposed raise stays only where it is needed and allowed, and only as large as
         * the seats used there; otherwise the table goes back to its size and the units that then
         * don't fit are removed ({@code NO_ROOM}). Runs after the capacity step, so every table
         * fits its (possibly raised) capacity before and after.
         */
        private void settleRaises() {
            for (Table table : List.copyOf(tables.values())) {
                if (capacity(table.id()) == table.capacity()) {
                    continue;
                }
                int used = load.getOrDefault(table.id(), 0);
                RaiseReason reason = used <= table.capacity() ? null : reason(table, used - table.capacity());
                if (reason == null) {
                    capacity.put(table.id(), table.capacity());
                    overflow(table.id());
                } else {
                    capacity.put(table.id(), used);
                    raises.put(table.id(), reason);
                }
            }
        }

        private RaiseReason reason(Table table, int over) {
            if (model.fixing()) {                                                     // SEAT-23
                return overfull.contains(table.id()) && table.capacity() + over <= startLoad.getOrDefault(table.id(), 0)
                        ? RaiseReason.OVER_CAPACITY : null;
            }
            List<UUID> here = seat.entrySet().stream().filter(e -> e.getValue().equals(table.id()))
                    .map(Map.Entry::getKey).toList();
            if (friendsTable(model, table, here)) {
                return RaiseReason.FRIENDS_TABLE;
            }
            return householdTogether(model, table.id(), seat, placed.keySet(), over)
                    ? RaiseReason.HOUSEHOLD_TOGETHER : null;
        }

        /** Fixed seats win, then the table with the most members, then the lower number; null when none is seated. */
        private UUID target(List<UUID> members) {
            Map<UUID, Integer> fixedCount = new HashMap<>();
            Map<UUID, Integer> anyCount = new HashMap<>();
            for (UUID g : members) {
                UUID t = seat.get(g);
                if (t == null) {
                    continue;
                }
                anyCount.merge(t, 1, Integer::sum);
                if (model.fixed().containsKey(g)) {
                    fixedCount.merge(t, 1, Integer::sum);
                }
            }
            Map<UUID, Integer> counts = fixedCount.isEmpty() ? anyCount : fixedCount;
            return counts.entrySet().stream()
                    .min(Comparator.comparing((Map.Entry<UUID, Integer> e) -> -e.getValue())
                            .thenComparing(e -> tables.get(e.getKey()).number()))
                    .map(Map.Entry::getKey).orElse(null);
        }

        // ---- the result's table changes ---------------------------------------------------------

        private List<Table> addedSlots() {
            Set<UUID> used = new HashSet<>(placed.values());
            return model.slots().stream().filter(s -> tables.containsKey(s.id()) && used.contains(s.id())).toList();
        }

        private List<CapacityChange> raised() {
            Set<UUID> used = new HashSet<>(placed.values());
            List<CapacityChange> out = new ArrayList<>();
            raises.forEach((id, reason) -> {
                Table t = tables.get(id);
                int to = capacity(id);
                if (to > t.capacity() && (model.table(id) != null || used.contains(id))) {
                    out.add(new CapacityChange(id, t.capacity(), to, reason));
                }
            });
            return out;
        }

        /** D-115: the proposed removals of plan tables the outcome leaves empty and the couple doesn't keep. */
        private List<UUID> removals(Proposal proposal) {
            Set<UUID> occupied = new HashSet<>(seat.values());
            List<UUID> out = new ArrayList<>();
            for (UUID id : proposal.removals()) {
                Table t = model.table(id);
                if (t != null && !occupied.contains(id) && !model.keeps(t) && !out.contains(id)) {
                    out.add(id);
                }
            }
            return out;
        }

        // ---- greedy ---------------------------------------------------------------------------

        private List<Unplaced> seatTheRest() {
            List<List<UUID>> units = new ArrayList<>();
            Set<UUID> done = new HashSet<>();
            for (UUID guest : sorted(model.movable())) {
                if (placed.containsKey(guest) || done.contains(guest)) {
                    continue;
                }
                List<UUID> unit = unitOf(guest).stream().filter(g -> !placed.containsKey(g)).toList();
                done.addAll(unit);
                units.add(unit);
            }
            // D-116: constrained units first, then family by closeness (so they get the first new
            // tables, nearest the couple's), then group by group (a), then the largest first.
            units.sort(Comparator.comparing((List<UUID> u) -> constrained(u) ? 0 : 1)
                    .thenComparing(this::familyRank)
                    .thenComparing(u -> groupKey(u))
                    .thenComparing(u -> -model.seats(u))
                    .thenComparing(u -> model.guests().get(u.getFirst()).household())
                    .thenComparing(List::getFirst));
            List<Unplaced> unplaced = new ArrayList<>();
            for (List<UUID> unit : units) {
                UnplacedReason failure = place(unit);
                if (failure != null) {
                    unit.forEach(g -> unplaced.add(new Unplaced(g, failure)));
                }
            }
            return unplaced;
        }

        private boolean constrained(List<UUID> unit) {
            Set<UUID> members = new HashSet<>(unit);
            return model.pins().stream().anyMatch(p -> model.members(p.subject()).stream().anyMatch(members::contains))
                    || ruleA.stream().anyMatch(s -> s.stream().anyMatch(members::contains))
                    || ruleB.stream().anyMatch(s -> s.stream().anyMatch(members::contains));
        }

        /**
         * Seats the unit at the best usable table every rule allows; when none has room, at the next
         * slot (D-115: a new table of the default size) if the rules allow it there; else returns why
         * it can't. Raises are never made here: the greedy pass keeps every size.
         */
        private UnplacedReason place(List<UUID> unit) {
            int seats = model.seats(unit);
            Table best = null;
            int bestAffinity = Integer.MIN_VALUE;
            boolean anyRoom = false;
            List<Table> ordered = tables.values().stream().sorted(Comparator.comparingInt(Table::number)).toList();
            for (Table table : ordered) {
                if (load.getOrDefault(table.id(), 0) + reserved(table.id(), unit) + seats > capacity(table.id())
                        || newcomer(unit, table.id())) {
                    continue;
                }
                anyRoom = true;
                if (!allowed(unit, table.id())) {
                    continue;
                }
                int affinity = affinity(unit, table.id()) * 2 + (load.getOrDefault(table.id(), 0) > 0 ? 1 : 0);
                if (affinity > bestAffinity) {                // tables iterate by number: ties keep the lower
                    best = table;
                    bestAffinity = affinity;
                }
            }
            if (best == null && !closed.isEmpty()) {
                Table slot = closed.peek();
                if (seats <= slot.capacity()) {
                    anyRoom = true;
                    if (allowed(unit, slot.id())) {
                        open(closed.poll());
                        best = slot;
                    }
                }
            }
            if (best == null) {
                return anyRoom ? UnplacedReason.RULE_CONFLICT : UnplacedReason.NO_ROOM;
            }
            for (UUID g : unit) {
                put(g, best.id());
                placed.put(g, best.id());
            }
            return null;
        }

        private boolean allowed(List<UUID> unit, UUID table) {
            Set<UUID> members = new HashSet<>(unit);
            for (UUID g : unit) {
                List<UUID> household = householdMembers.get(model.guests().get(g).household());
                if (!exempt(household) && !sameTableAllowed(household, members, table)) {
                    return false;
                }
            }
            for (Pin pin : model.pins()) {
                if (model.members(pin.subject()).stream().anyMatch(members::contains)
                        && !pinAllowed.get(pinKey(pin)).contains(table)) {
                    return false;
                }
            }
            for (int i = 0; i < model.rules().size(); i++) {
                Set<UUID> a = ruleA.get(i);
                Set<UUID> b = ruleB.get(i);
                if (model.rules().get(i).kind() == RuleKind.TOGETHER) {
                    Set<UUID> union = new HashSet<>(a);
                    union.addAll(b);
                    if (union.stream().anyMatch(members::contains)
                            && !sameTableAllowed(new ArrayList<>(union), members, table)) {
                        return false;
                    }
                } else if (apartBroken(a, b, members, table) || apartBroken(b, a, members, table)) {
                    return false;
                }
            }
            return true;
        }

        /**
         * Whether the unit may sit at the table given where the group's others sit: at the proposed
         * others' table if any, else at one of the fixed others' tables if any, else anywhere.
         */
        private boolean sameTableAllowed(List<UUID> group, Set<UUID> unit, UUID table) {
            Set<UUID> movableTables = new HashSet<>();
            Set<UUID> fixedTables = new HashSet<>();
            for (UUID g : group) {
                if (unit.contains(g)) {
                    continue;
                }
                if (placed.containsKey(g)) {
                    movableTables.add(placed.get(g));
                } else if (model.fixed().containsKey(g)) {
                    fixedTables.add(model.fixed().get(g));
                }
            }
            if (!movableTables.isEmpty()) {
                return movableTables.contains(table);
            }
            return fixedTables.isEmpty() || fixedTables.contains(table);
        }

        /** A unit guest of {@code side} would share the table with a guest of {@code other} only. */
        private boolean apartBroken(Set<UUID> side, Set<UUID> other, Set<UUID> unit, UUID table) {
            for (UUID x : unit) {
                if (!side.contains(x) || other.contains(x)) {
                    continue;
                }
                for (UUID y : other) {
                    if (y.equals(x) || side.contains(y)) {
                        continue;
                    }
                    if (unit.contains(y) || table.equals(seat.get(y))) {
                        return true;
                    }
                }
            }
            return false;
        }

        /**
         * How well the unit fits the guests already at the table (soft preferences, never a rule):
         * per guest there, {@value #LINK_WEIGHT} when linked to a unit guest (D-116 d), else
         * {@value #FAMILY_WEIGHT} when of the same side and FAMILY relation (c: family stays
         * together) or {@value #GROUP_WEIGHT} for the same side and relation (a), else 1 when they
         * share a tag. {@code -1} when the unit has a group and the table's guests all have other
         * groups and nothing in common with it: an empty table is then preferred, and the unit
         * mixes in only when no empty table is left (a: mix only when needed).
         */
        private int affinity(List<UUID> unit, UUID table) {
            Set<UUID> tags = unit.stream().flatMap(g -> model.guests().get(g).tags().stream()).collect(Collectors.toSet());
            Set<Group> groups = unit.stream().map(g -> model.guests().get(g).group()).filter(java.util.Objects::nonNull)
                    .collect(Collectors.toSet());
            Set<UUID> links = unit.stream().flatMap(g -> linked.getOrDefault(g, Set.of()).stream())
                    .collect(Collectors.toSet());
            int score = 0;
            boolean here = false;
            boolean foreign = true;
            for (Map.Entry<UUID, UUID> e : seat.entrySet()) {
                if (!e.getValue().equals(table)) {
                    continue;
                }
                here = true;
                Guest other = model.guests().get(e.getKey());
                Group group = other.group();
                int s;
                if (links.contains(other.id())) {
                    s = LINK_WEIGHT;
                } else if (group != null && groups.contains(group)) {
                    s = other.relation() == RelationCategory.FAMILY ? FAMILY_WEIGHT : GROUP_WEIGHT;
                } else if (other.tags().stream().anyMatch(tags::contains)) {
                    s = 1;
                } else {
                    s = 0;
                }
                score += s;
                foreign &= s == 0 && group != null;
            }
            return here && score == 0 && foreign && !groups.isEmpty() ? -1 : score;
        }

        /**
         * D-116 (b): family units by closeness (immediate first) before everyone else, so the
         * greedy pass opens their tables first, and those are the new tables nearest the couple's
         * table ({@code SuggestionModels.slots}).
         */
        private int familyRank(List<UUID> unit) {
            int rank = Integer.MAX_VALUE;
            for (UUID g : unit) {
                Guest guest = model.guests().get(g);
                if (guest.relation() == RelationCategory.FAMILY) {
                    rank = Math.min(rank, Closeness.rank(guest.closeness()));
                }
            }
            return rank;
        }

        /** The unit's most common group, as text for a stable order; "" without one. */
        private String groupKey(List<UUID> unit) {
            Map<String, Integer> counts = new java.util.TreeMap<>();
            for (UUID g : unit) {
                Group group = model.guests().get(g).group();
                if (group != null) {
                    counts.merge(group.side() + "/" + group.relation(), 1, Integer::sum);
                }
            }
            return counts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse("");
        }

        // ---- fixing warnings (SEAT-23) ----------------------------------------------------------

        /**
         * The seats held for movable guests who sit at the table now and aren't placed yet (other
         * than the unit's own), so that putting them back never overfills it.
         */
        private int reserved(UUID table, List<UUID> unit) {
            int seats = 0;
            for (Map.Entry<UUID, UUID> c : model.current().entrySet()) {
                if (c.getValue().equals(table) && !placed.containsKey(c.getKey()) && !unit.contains(c.getKey())
                        && model.guests().get(c.getKey()).takesSeat()) {
                    seats++;
                }
            }
            return seats;
        }

        /** A table where a movable guest sits now takes nobody who didn't sit there. */
        private boolean newcomer(List<UUID> unit, UUID table) {
            return leaving.contains(table) && unit.stream().anyMatch(g -> !table.equals(model.current().get(g)));
        }

        /**
         * Every guest the run left without a seat who has one now goes back to it, and so does every
         * member of the same household the run had moved, until no household is split by the run.
         */
        private List<Unplaced> putBack(List<Unplaced> unplaced) {
            List<Unplaced> out = new ArrayList<>();
            java.util.ArrayDeque<UUID> home = new java.util.ArrayDeque<>();
            for (Unplaced u : unplaced) {
                if (model.current().get(u.guest()) == null || placed.containsKey(u.guest())) {
                    out.add(u);
                } else {
                    home.add(u.guest());
                }
            }
            while (!home.isEmpty()) {
                UUID guest = home.poll();
                UUID table = model.current().get(guest);
                if (table.equals(placed.get(guest))) {
                    continue;
                }
                if (placed.containsKey(guest)) {
                    removeSeat(guest);
                }
                put(guest, table);
                placed.put(guest, table);
                List<UUID> household = householdMembers.get(model.guests().get(guest).household());
                if (!exempt(household)) {
                    household.stream().filter(g -> placed.containsKey(g) && model.current().containsKey(g)
                            && !placed.get(g).equals(model.current().get(g))).forEach(home::add);
                }
            }
            return out;
        }

        /** Takes a placed guest off its table without recording a reason (put back home). */
        private void removeSeat(UUID guest) {
            UUID table = placed.remove(guest);
            seat.remove(guest);
            if (model.guests().get(guest).takesSeat()) {
                load.merge(table, -1, Integer::sum);
            }
        }

        /**
         * A table over capacity before the run that still is: its capacity is raised to the seats it
         * holds, when that is at most {@link SeatingModel#CAPACITY_MAX} (else it stays as it is).
         */
        private void raiseOverfull() {
            for (Table table : model.tables()) {
                int used = load.getOrDefault(table.id(), 0);
                if (overfull.contains(table.id()) && used > capacity(table.id()) && used <= SeatingModel.CAPACITY_MAX) {
                    capacity.put(table.id(), used);
                    raises.put(table.id(), RaiseReason.OVER_CAPACITY);
                }
            }
        }

        // ---- helpers --------------------------------------------------------------------------

        private boolean exempt(List<UUID> household) {
            return model.seats(household) > maxCapacity;
        }

        /** The movable guests placed or placeable with this guest: its household's, unless exempt. */
        private List<UUID> unitOf(UUID guest) {
            List<UUID> household = householdMembers.get(model.guests().get(guest).household());
            if (exempt(household)) {
                return List.of(guest);
            }
            return household.stream().filter(model.movable()::contains).toList();
        }

        private List<UUID> unitPlacedWith(UUID guest) {
            UUID table = placed.get(guest);
            return unitOf(guest).stream().filter(g -> table.equals(placed.get(g))).toList();
        }

        private void removeUnit(UUID guest, UnplacedReason reason) {
            if (!placed.containsKey(guest)) {
                return;
            }
            unitOf(guest).stream().filter(placed::containsKey).toList().forEach(g -> remove(g, reason));
        }

        private void put(UUID guest, UUID table) {
            seat.put(guest, table);
            if (model.guests().get(guest).takesSeat()) {
                load.merge(table, 1, Integer::sum);
            }
        }

        private void remove(UUID guest, UnplacedReason reason) {
            UUID table = placed.remove(guest);
            if (table == null) {
                return;
            }
            seat.remove(guest);
            if (model.guests().get(guest).takesSeat()) {
                load.merge(table, -1, Integer::sum);
            }
            removed.putIfAbsent(guest, reason);
        }

        private static List<UUID> sorted(Set<UUID> ids) {
            return ids.stream().sorted().toList();
        }
    }
}
