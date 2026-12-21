package com.weddingflow.seating.internal.domain.suggest;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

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
 * Violations are repaired by <em>removing</em> proposed placements, whole households at a time
 * ("units"), in the order above. Removal never breaks a rule an earlier step established, so one
 * pass leaves a valid placement. {@link #repair} then runs a greedy pass that seats the unplaced
 * units wherever every rule allows; {@link #validate} (used at apply) doesn't, and reports what it
 * removed. Fixed seats are never moved; a rule only fixed seats break is left alone (the couple's
 * own doing). Deterministic: the same input gives the same output.
 */
public final class SeatingChecker {

    /** A movable guest without a seat in the outcome, and why. */
    public record Unplaced(UUID guest, UnplacedReason reason) {
    }

    /**
     * @param placed   movable guest → table, the proposal's order first, then the greedy additions
     * @param unplaced repair: every movable guest without a seat; validate: every proposed guest that
     *                 was removed or not placeable
     */
    public record Outcome(Map<UUID, UUID> placed, List<Unplaced> unplaced) {

        public Outcome {
            placed = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(placed));
            unplaced = List.copyOf(unplaced);
        }
    }

    private SeatingChecker() {
    }

    /** Validates the proposal, removes what breaks a rule, then seats the rest greedily. */
    public static Outcome repair(SeatingModel model, Map<UUID, UUID> proposed) {
        return new Run(model).run(proposed, true);
    }

    /** Validates the proposal and removes what breaks a rule; no greedy pass (apply, D-103). */
    public static Outcome validate(SeatingModel model, Map<UUID, UUID> proposed) {
        return new Run(model).run(proposed, false);
    }

    /**
     * Every hard rule the placement (fixed seats plus {@code placed}) breaks, as text; empty when it
     * is valid. Independent of the repair code, for tests and as an assertion before a write.
     */
    public static List<String> violations(SeatingModel model, Map<UUID, UUID> placed) {
        List<String> out = new ArrayList<>();
        Map<UUID, UUID> all = new HashMap<>(model.fixed());
        Set<UUID> tableIds = model.tables().stream().map(Table::id).collect(Collectors.toSet());
        placed.forEach((guest, table) -> {
            if (!model.movable().contains(guest)) {
                out.add("not movable: " + guest);
            }
            if (!tableIds.contains(table)) {
                out.add("unknown table: " + table);
            }
            all.put(guest, table);
        });
        Map<UUID, Integer> load = new HashMap<>();
        all.forEach((g, t) -> load.merge(t, model.guests().get(g).takesSeat() ? 1 : 0, Integer::sum));
        for (Table table : model.tables()) {
            int l = load.getOrDefault(table.id(), 0);
            boolean movableHere = placed.values().stream().anyMatch(table.id()::equals);
            if (l > table.capacity() && movableHere) {
                out.add("over capacity with proposed guests: table " + table.number());
            }
        }
        int maxCapacity = model.tables().stream().mapToInt(Table::capacity).max().orElse(0);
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

    /** One checker run over a mutable placement. */
    private static final class Run {

        private final SeatingModel model;
        private final Map<UUID, Table> tables = new LinkedHashMap<>();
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

        Run(SeatingModel model) {
            this.model = model;
            model.tables().forEach(t -> tables.put(t.id(), t));
            maxCapacity = model.tables().stream().mapToInt(Table::capacity).max().orElse(0);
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

        private static UUID pinKey(Pin pin) {
            return UUID.nameUUIDFromBytes((pin.subject().type() + ":" + pin.subject().id()).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
        }

        Outcome run(Map<UUID, UUID> proposed, boolean greedy) {
            List<Unplaced> notPlaceable = new ArrayList<>();
            proposed.forEach((guest, table) -> {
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
            List<Unplaced> unplaced = new ArrayList<>(notPlaceable);
            if (greedy) {
                unplaced.addAll(seatTheRest());
            } else {
                removed.forEach((g, reason) -> unplaced.add(new Unplaced(g, reason)));
            }
            return new Outcome(placed, unplaced);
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
                List<UUID> here = new ArrayList<>(placed.entrySet().stream()
                        .filter(e -> e.getValue().equals(table.id())).map(Map.Entry::getKey).toList());
                while (load.getOrDefault(table.id(), 0) > table.capacity() && !here.isEmpty()) {
                    UUID last = here.getLast();
                    List<UUID> unit = unitPlacedWith(last);
                    unit.forEach(g -> remove(g, UnplacedReason.NO_ROOM));
                    here.removeAll(unit);
                }
            }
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
            units.sort(Comparator.comparing((List<UUID> u) -> constrained(u) ? 0 : 1)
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

        /** Seats the unit at the best table every rule allows; else returns why it can't. */
        private UnplacedReason place(List<UUID> unit) {
            int seats = model.seats(unit);
            Table best = null;
            int bestAffinity = -1;
            boolean anyRoom = false;
            for (Table table : tables.values()) {
                if (load.getOrDefault(table.id(), 0) + seats > table.capacity()) {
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

        /** Seated guests at the table who share a tag with the unit. */
        private int affinity(List<UUID> unit, UUID table) {
            Set<UUID> tags = unit.stream().flatMap(g -> model.guests().get(g).tags().stream()).collect(Collectors.toSet());
            if (tags.isEmpty()) {
                return 0;
            }
            return (int) seat.entrySet().stream().filter(e -> e.getValue().equals(table))
                    .filter(e -> model.guests().get(e.getKey()).tags().stream().anyMatch(tags::contains)).count();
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
