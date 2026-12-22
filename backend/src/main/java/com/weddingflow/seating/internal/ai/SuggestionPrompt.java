package com.weddingflow.seating.internal.ai;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.domain.TableShape;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Area;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Guest;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Pin;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Rule;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Subject;
import com.weddingflow.seating.internal.domain.suggest.SeatingModel.Table;
import com.weddingflow.seating.internal.domain.suggest.SuggestionMode;

/**
 * Builds the request the AI sees and maps its reply back (D-102, SEAT-19). The plan goes out as
 * aliases created for this request only: guests G1…, households H1…, tables T1…, tables the
 * suggestion may add N1… (D-115), tags K1…, venue items V1…, relation types R1… (D-116). What is
 * sent: household groupings, tag names, each guest's side, relation and closeness codes and the
 * couple's relation type names (couple-authored labels, sent as written like tag names, D-102),
 * the pairs of linked guests in aliases (never the links' labels), age groups, whether a guest
 * takes a seat, who is already seated where, table numbers,
 * capacities, shapes and positions, whether a table may be removed and which tag it was created
 * from, the new tables' numbers, size and positions, venue items (kind, label, position, size), the
 * couple's rules and pins in aliases, and their free-text instructions. What is never sent, because the {@link SeatingModel} doesn't even hold it: names,
 * emails, phone numbers, dietary notes, meal choices, RSVP notes and real ids.
 *
 * <p>The reply comes back in aliases: unknown aliases are dropped, and the AI's free text (notes,
 * summary) is cut to length and its aliases are replaced by references to the real ids
 * ({@link NoteText}), which only the response to the couple turns into names and table numbers.
 */
public final class SuggestionPrompt {

    /** Cap on one table note or unplaced note shown to the couple. */
    public static final int NOTE_MAX = 300;
    /** Cap on the summary (the {@code summary} column allows 2,000). */
    public static final int SUMMARY_MAX = 1000;
    /** Cap on any stored text with its id references (the {@code summary} column allows 2,000). */
    static final int STORED_MAX = 2000;
    /** Cap on the couple's instructions (V14's CHECK). */
    public static final int INSTRUCTIONS_MAX = 2000;

    private static final Pattern ALIAS = Pattern.compile("\\b([GHTKVNR])(\\d{1,5})\\b");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}&&[^\\n]]");

    static final String SYSTEM_PROMPT = """
            You are a wedding seating planner. You get one wedding's seating plan as JSON and propose \
            who sits at which table. Your proposal is a draft: the couple previews it, may apply it, \
            and then edits it freely.

            The data uses opaque aliases created for this request: guests G1, G2…, households H1…, \
            tables T1…, tags K1…, venue items V1…, relation types R1…. You never see names. Tables \
            also carry the number the couple sees ("number").

            What you get:
            - tables: id, number, capacity, shape (ROUND or RECT), position x/y on the floor map \
            (y grows downwards), coupleTable (the couple's own table), and freeSeats left after \
            the guests already seated there.
            - venueItems: fixed items of the hall (DANCE_FLOOR, STAGE, BAR, ENTRANCE) with an \
            optional label, position and size.
            - tags: the couple's labels for groups of guests (for example "School friends", \
            "Groom's family").
            - households: who came together (a family, a couple, a guest and their plus-one).
            - seated: guests who already have a seat and keep it. Do not list them in your answer. \
            They count against their table's capacity.
            - toSeat: the guests to place. ageGroup is ADULT, CHILD or INFANT; takesSeat is false \
            for an infant on a parent's lap (it uses no seat but sits with its household). side is \
            BRIDE, GROOM or BOTH; relation is FAMILY, FRIENDS, WORK or OTHER; relationType is one \
            of the couple's own relation types (its category is the relation); closeness is \
            IMMEDIATE, EXTENDED or ACQUAINTANCE. Each may be "" (not set). seated guests carry \
            the same fields.
            - relationTypes: the couple's own relation types (for example "Army"), each with the \
            built-in relation it belongs to.
            - links: pairs of guests the couple linked (relatives, close friends). They prefer to \
            sit together; a soft wish, weaker than any rule.
            - rules: TOGETHER (every guest of a and b at one table) or APART (no guest of a shares \
            a table with a guest of b). A subject is a guest, a household or a tag alias.
            - pins: a subject must sit at a given table, or at one of the tables near a venue item \
            (nearTables lists them).
            - newTables: tables you may add (N1, N2…, each with its number and position), each of \
            up to newTableCapacity seats. Empty when the hall has no room for more. After your \
            plan, each new table you use is sized to fit its guests: the smallest step of 5 seats \
            that holds them (at least 5; above newTableCapacity only when rule 6 raises it).
            - instructions: the couple's own words. Follow them where they don't break a hard rule.

            Hard rules (a checker enforces them after you; a proposal that breaks one loses those \
            seats, so get them right):
            1. Only guests from toSeat, each at most once, at a table from tables or newTables.
            2. The guests taking a seat at a table never exceed its freeSeats (a new table's: \
            newTableCapacity), unless you raise its capacity under rule 6.
            3. A household sits together at one table, unless it is larger than every table.
            4. Every rule and every pin holds.
            5. Add a new table only when the guests don't fit the existing tables; use them in \
            order (N1 first) and list each one you use in newTables. A new table is ROUND; give \
            it the shape RECT only when the couple's instructions ask for rectangular (long) \
            tables. Remove a table (removeTables) \
            only if it has removable true and your plan seats nobody there.
            6. Keep every table's capacity, except that you may raise one (never lower it, at most \
            maxCapacity, and only by the seats it needs) in two cases: a friends table (a table \
            with fromTag set, or guests from two or more households that each have a guest whose \
            relation is FRIENDS there; only when no guest there has a relation set, households \
            that share a tag), or to keep a whole household together at a table with another \
            household. List each raise in \
            capacityChanges with the new total capacity.

            Good seating, in order of importance:
            - Seat as many toSeat guests as the hard rules allow.
            - Fill tables with one group at a time: guests of the same side and the same \
            relation (or relation type) together, the bride's family apart from the groom's \
            family, the groom's work friends together. Mix groups at a table only when needed to \
            avoid half-empty tables. Never split one side's FAMILY guests over more tables than \
            needed.
            - Seat each linked pair (links) at the same table when the hard rules allow.
            - Keep guests who share a tag together. Prefer filling tables already in use before \
            opening new ones, but don't seat strangers together when a better fit exists.
            - Keep children with their household; seat groups of children or of young adults \
            together when the tags suggest it.
            - FAMILY guests belong at or near the couple's table: IMMEDIATE family closest, then \
            EXTENDED. New tables are listed nearest the couple's table first, so give family the \
            first new tables (N1 first).
            - FRIENDS guests of several households make a friends table (rule 6 may raise it).
            - Older guests (as the instructions or tags indicate) away from loud areas such as the \
            dance floor and stage, unless asked otherwise.

            Your answer (JSON matching the schema):
            - assignments: one entry per guest you seat, {guest, table} in aliases (T… or N…).
            - newTables: the new tables you use with their shape, for example \
            [{"table": "N1", "shape": "ROUND"}]; removeTables: the tables you remove; \
            capacityChanges: {table, capacity} per raised table. Empty lists when none.
            - unplaced: every toSeat guest you don't seat, with a short reason.
            - tableNotes: for each table you use, one short sentence on why these guests sit \
            together.
            - summary: two or three sentences on the overall plan.
            - moveNotes: only when the mode is FIX_WARNINGS (else empty), one short sentence per \
            guest you move, {guest, why}.
            A note or the summary describes only what your answer does: never claim a shape, a \
            size or a seat your answer doesn't set, and don't state a new table's number of seats \
            (it is sized after your plan). \
            Write notes and the summary in plain English for the couple. Refer to groups by their \
            tag names and to tables as "Table <number>"; never invent names. Do not include \
            internal or system XML tags in your answer.

            When the mode is FIX_WARNINGS, the plan is already made and you fix its warnings with \
            the fewest changes; this replaces "Seat as many toSeat guests" above:
            - toSeat lists the guests you may move. Each already sits at currentTable and keeps \
            that seat unless you move them; list in assignments only the guests you move, with \
            the table they move to. Unseated is never an option: leave unplaced empty.
            - warnings lists what to fix: OVER_CAPACITY tables (more guests taking a seat than \
            capacity; freeSeats is 0) and INFANT_WITHOUT_FAMILY infants seated away from their \
            household. Move whole households (an infant with its household; a plus-one with the \
            guest who brings them) off an over-capacity table until it fits, choosing the fewest \
            guests; move each such infant to the table where its household sits.
            - Never move anyone to an over-capacity table. Move guests to a table with freeSeats \
            that suits them, else to a new table (newTables).
            - Instead of moving guests, you may raise an over-capacity table's capacity in \
            capacityChanges, at most to the guests seated there now and at most maxCapacity; \
            prefer that when only one or two seats are missing and nobody fits elsewhere well.
            - Remove no table (removeTables stays empty).
            """;

    private final Map<String, UUID> guestAliases = new LinkedHashMap<>();
    private final Map<UUID, String> guestOf = new HashMap<>();
    private final Map<UUID, String> householdOf = new LinkedHashMap<>();
    private final Map<String, UUID> tableAliases = new LinkedHashMap<>();
    private final Map<UUID, String> tableOf = new HashMap<>();
    private final Map<String, Integer> tableNumbers = new HashMap<>();
    private final Map<UUID, String> tagOf = new LinkedHashMap<>();
    private final Map<String, String> tagNames = new HashMap<>();
    private final Map<UUID, String> areaOf = new LinkedHashMap<>();
    private final Map<String, UUID> slotAliases = new LinkedHashMap<>();
    private final Map<UUID, String> slotOf = new HashMap<>();
    private final Map<String, String> areaLabels = new HashMap<>();
    private final Map<UUID, String> relationTypeOf = new LinkedHashMap<>();
    private final Map<String, String> relationTypeLabels = new HashMap<>();
    /** SEAT-23: the model fixes warnings ({@code FIX_WARNINGS}): its movable guests are seated. */
    private final boolean fixing;
    private final AdvisorRequest request;

    private SuggestionPrompt(SeatingModel model, SuggestionMode mode, Map<UUID, String> tags,
                             Map<UUID, String> relationTypes, String instructions, JsonMapper json) {
        fixing = mode == SuggestionMode.FIX_WARNINGS;
        aliasEverything(model, tags);
        aliasRelationTypes(model, relationTypes);
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put("mode", switch (mode) {
            case FILL_EMPTY -> "Seat the toSeat guests; everyone in seated keeps their seat.";
            case START_OVER -> "Plan the whole room: seat every toSeat guest; seated lists only seats that must stay.";
            case FIX_WARNINGS -> "FIX_WARNINGS: fix the warnings with the fewest moves; toSeat guests stay at "
                    + "currentTable unless you move them.";
        });
        plan.put("tables", tables(model));
        plan.put("newTables", slots(model));
        plan.put("newTableCapacity", model.slots().isEmpty() ? 0 : model.slots().getFirst().capacity());
        plan.put("maxCapacity", SeatingModel.CAPACITY_MAX);
        plan.put("venueItems", model.areas().stream().map(this::area).toList());
        plan.put("tags", tagOf.entrySet().stream()
                .map(e -> Map.of("id", e.getValue(), "name", tags.get(e.getKey()))).toList());
        plan.put("relationTypes", relationTypeOf.entrySet().stream()
                .map(e -> Map.of("id", e.getValue(), "name", relationTypes.get(e.getKey()),
                        "category", category(model, e.getKey()))).toList());
        plan.put("households", households(model));
        plan.put("seated", guests(model, true));
        plan.put("toSeat", guests(model, false));
        plan.put("rules", rules(model));
        plan.put("pins", pins(model));
        plan.put("links", links(model));
        if (fixing) {
            plan.put("warnings", warnings(model));                                                  // SEAT-23
        }
        plan.put("instructions", instructions == null ? "" : instructions);
        request = new AdvisorRequest(SYSTEM_PROMPT, "Here is the seating plan as JSON. Propose the seating.\n\n"
                + json.writeValueAsString(plan), replySchema());
    }

    /**
     * @param tags         the names of the tags the model's guests carry (couple-authored labels)
     * @param instructions the couple's free text, or {@code null}
     */
    public static SuggestionPrompt build(SeatingModel model, SuggestionMode mode, Map<UUID, String> tags,
                                         String instructions, JsonMapper json) {
        return new SuggestionPrompt(model, mode, tags, Map.of(), instructions, json);
    }

    /**
     * @param relationTypes D-116: the names of the relation types the model's guests carry
     *                      (couple-authored labels, sent as written like tag names)
     */
    public static SuggestionPrompt build(SeatingModel model, SuggestionMode mode, Map<UUID, String> tags,
                                         Map<UUID, String> relationTypes, String instructions, JsonMapper json) {
        return new SuggestionPrompt(model, mode, tags, relationTypes, instructions, json);
    }

    /** D-116: R1… for the relation types the guests carry and whose names are known. */
    private void aliasRelationTypes(SeatingModel model, Map<UUID, String> names) {
        guestAliases.values().stream().map(id -> model.guests().get(id).relationType())
                .filter(java.util.Objects::nonNull).filter(names::containsKey).distinct().sorted()
                .forEach(t -> relationTypeOf.computeIfAbsent(t, x -> "R" + (relationTypeOf.size() + 1)));
        relationTypeOf.forEach((id, alias) -> relationTypeLabels.put(alias, names.get(id)));
    }

    /** The relation type's category, from a guest that carries it. */
    private static String category(SeatingModel model, UUID type) {
        return model.guests().values().stream().filter(g -> type.equals(g.relationType()))
                .map(g -> g.relation() == null ? "OTHER" : g.relation().name()).findFirst().orElse("OTHER");
    }

    /** D-116 (d): the linked pairs in aliases, never their labels (the model doesn't hold them). */
    private List<List<String>> links(SeatingModel model) {
        List<List<String>> out = new ArrayList<>();
        for (SeatingModel.Link l : model.links()) {
            String a = guestOf.get(l.a());
            String b = guestOf.get(l.b());
            if (a != null && b != null) {
                out.add(List.of(a, b));
            }
        }
        out.sort(Comparator.comparingInt((List<String> p) -> Integer.parseInt(p.get(0).substring(1)))
                .thenComparingInt(p -> Integer.parseInt(p.get(1).substring(1))));
        return out;
    }

    public AdvisorRequest request() {
        return request;
    }

    // ---- aliases ---------------------------------------------------------------------------------

    private void aliasEverything(SeatingModel model, Map<UUID, String> tags) {
        List<Guest> ordered = model.guests().values().stream()
                .sorted(Comparator.comparing(Guest::household).thenComparing(Guest::id)).toList();
        for (Guest g : ordered) {
            householdOf.computeIfAbsent(g.household(), h -> "H" + (householdOf.size() + 1));
            String alias = "G" + (guestOf.size() + 1);
            guestOf.put(g.id(), alias);
            guestAliases.put(alias, g.id());
            g.tags().stream().filter(tags::containsKey).sorted()
                    .forEach(t -> tagOf.computeIfAbsent(t, x -> "K" + (tagOf.size() + 1)));
        }
        // Tags only named by rules or pins get an alias too, so the rule reads sensibly.
        java.util.stream.Stream.concat(model.rules().stream().flatMap(r -> java.util.stream.Stream.of(r.a(), r.b())),
                        model.pins().stream().map(Pin::subject))
                .filter(s -> s.type() == com.weddingflow.seating.internal.domain.suggest.SubjectType.TAG)
                .map(Subject::id).filter(tags::containsKey).sorted()
                .forEach(t -> tagOf.computeIfAbsent(t, x -> "K" + (tagOf.size() + 1)));
        model.tables().stream().map(Table::groupTag).filter(java.util.Objects::nonNull).filter(tags::containsKey)
                .sorted().forEach(t -> tagOf.computeIfAbsent(t, x -> "K" + (tagOf.size() + 1)));
        tagOf.forEach((id, alias) -> tagNames.put(alias, tags.get(id)));
        for (Table t : model.tables()) {
            String alias = "T" + (tableOf.size() + 1);
            tableOf.put(t.id(), alias);
            tableAliases.put(alias, t.id());
            tableNumbers.put(alias, t.number());
        }
        for (Table t : offered(model)) {
            String alias = "N" + (slotOf.size() + 1);
            slotOf.put(t.id(), alias);
            slotAliases.put(alias, t.id());
            tableNumbers.put(alias, t.number());
        }
        for (Area a : model.areas()) {
            String alias = "V" + (areaOf.size() + 1);
            areaOf.put(a.id(), alias);
            areaLabels.put(alias, a.label() != null ? a.label() : a.kind().name().replace('_', ' ').toLowerCase());
        }
    }

    private List<Map<String, Object>> tables(SeatingModel model) {
        Map<UUID, Integer> load = model.startLoad();       // SEAT-23: the movable guests' current seats count
        Set<UUID> overfull = model.overfull();
        return model.tables().stream().map(t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", tableOf.get(t.id()));
            m.put("number", t.number());
            m.put("capacity", t.capacity());
            m.put("freeSeats", Math.max(0, t.capacity() - load.getOrDefault(t.id(), 0)));
            m.put("shape", t.shape().name());
            m.put("x", t.x());
            m.put("y", t.y());
            m.put("coupleTable", t.coupleTable());
            m.put("fromTag", t.groupTag() == null || !tagOf.containsKey(t.groupTag()) ? "" : tagOf.get(t.groupTag()));
            m.put("removable", !fixing && !model.keeps(t) && !load.containsKey(t.id())
                    && !model.fixed().containsValue(t.id()));
            if (fixing) {
                m.put("overCapacity", overfull.contains(t.id()));
            }
            return m;
        }).toList();
    }

    /**
     * D-115: the new tables shown to the AI: as many as the guests to seat would fill, plus two,
     * so the request stays small; the checker may still open the later slots for guests left over.
     */
    static List<Table> offered(SeatingModel model) {
        if (model.slots().isEmpty()) {
            return List.of();
        }
        int capacity = Math.max(1, model.slots().getFirst().capacity());
        int seats = model.seats(model.movable());
        return model.slots().subList(0, Math.min(model.slots().size(), (seats + capacity - 1) / capacity + 2));
    }

    /** D-115: the tables the suggestion may add, with the numbers and positions they would get. */
    private List<Map<String, Object>> slots(SeatingModel model) {
        return offered(model).stream().map(t -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", slotOf.get(t.id()));
            m.put("number", t.number());
            m.put("shape", t.shape().name());
            m.put("x", t.x());
            m.put("y", t.y());
            return m;
        }).toList();
    }

    private Map<String, Object> area(Area a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", areaOf.get(a.id()));
        m.put("kind", a.kind().name());
        m.put("label", a.label() == null ? "" : a.label());
        m.put("x", a.x());
        m.put("y", a.y());
        m.put("width", a.width());
        m.put("height", a.height());
        return m;
    }

    private List<Map<String, Object>> households(SeatingModel model) {
        Map<UUID, List<String>> members = new LinkedHashMap<>();
        householdOf.keySet().forEach(h -> members.put(h, new ArrayList<>()));
        guestOf.forEach((id, alias) -> members.get(model.guests().get(id).household()).add(alias));
        return members.entrySet().stream()
                .map(e -> Map.<String, Object>of("id", householdOf.get(e.getKey()),
                        "guests", e.getValue().stream().sorted(Comparator.comparingInt(a -> Integer.parseInt(a.substring(1))))
                                .toList()))
                .toList();
    }

    private List<Map<String, Object>> guests(SeatingModel model, boolean seated) {
        return guestAliases.entrySet().stream()
                .filter(e -> seated ? model.fixed().containsKey(e.getValue()) : model.movable().contains(e.getValue()))
                .map(e -> {
                    Guest g = model.guests().get(e.getValue());
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", e.getKey());
                    m.put("household", householdOf.get(g.household()));
                    m.put("ageGroup", g.ageGroup() == null ? "ADULT" : g.ageGroup().name());
                    m.put("takesSeat", g.takesSeat());
                    m.put("tags", g.tags().stream().filter(tagOf::containsKey).map(tagOf::get).sorted().toList());
                    m.put("side", g.side() == null ? "" : g.side().name());                       // D-116
                    m.put("relation", g.relation() == null ? "" : g.relation().name());
                    m.put("relationType", g.relationType() == null || !relationTypeOf.containsKey(g.relationType())
                            ? "" : relationTypeOf.get(g.relationType()));
                    m.put("closeness", g.closeness() == null ? "" : g.closeness().name());
                    if (seated) {
                        m.put("table", tableOf.get(model.fixed().get(g.id())));
                    } else if (fixing) {
                        m.put("currentTable", tableOf.get(model.current().get(g.id())));
                    }
                    return m;
                }).toList();
    }

    /**
     * SEAT-23: what to fix: the tables over capacity, and each movable infant that sits where no one
     * of its household sits (D-111).
     */
    private List<Map<String, Object>> warnings(SeatingModel model) {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<UUID, Integer> load = model.startLoad();
        model.tables().stream().filter(t -> model.overfull().contains(t.id())).forEach(t -> out.add(Map.of(
                "kind", "OVER_CAPACITY", "table", tableOf.get(t.id()), "capacity", t.capacity(),
                "seated", load.getOrDefault(t.id(), 0))));
        Map<UUID, UUID> seat = new HashMap<>(model.fixed());
        seat.putAll(model.current());
        guestAliases.forEach((alias, id) -> {
            Guest g = model.guests().get(id);
            UUID table = model.current().get(id);
            if (table == null || g.ageGroup() != com.weddingflow.guest.AgeGroup.INFANT) {
                return;
            }
            boolean family = seat.entrySet().stream().anyMatch(e -> !e.getKey().equals(id) && e.getValue().equals(table)
                    && model.guests().get(e.getKey()).household().equals(g.household())
                    && model.guests().get(e.getKey()).ageGroup() != com.weddingflow.guest.AgeGroup.INFANT);
            if (!family) {
                out.add(Map.of("kind", "INFANT_WITHOUT_FAMILY", "guest", alias, "table", tableOf.get(table)));
            }
        });
        return out;
    }

    private List<Map<String, Object>> rules(SeatingModel model) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Rule r : model.rules()) {
            String a = alias(r.a());
            String b = alias(r.b());
            if (a != null && b != null) {
                out.add(Map.of("kind", r.kind().name(), "a", a, "b", b));
            }
        }
        return out;
    }

    private List<Map<String, Object>> pins(SeatingModel model) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Pin p : model.pins()) {
            String who = alias(p.subject());
            Set<UUID> allowed = model.allowedTables(p);
            if (who == null || allowed.isEmpty()) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("subject", who);
            if (p.table() != null) {
                m.put("table", tableOf.get(p.table()));
            } else {
                m.put("near", areaOf.get(p.area()));
                m.put("nearTables", allowed.stream().map(id -> tableOf.containsKey(id) ? tableOf.get(id) : slotOf.get(id))
                        .sorted(Comparator.comparing((String a) -> a.charAt(0)).reversed()
                                .thenComparingInt(a -> Integer.parseInt(a.substring(1)))).toList());
            }
            out.add(m);
        }
        return out;
    }

    /** The subject's alias, or null when nothing in the plan carries it. */
    private String alias(Subject s) {
        return switch (s.type()) {
            case GUEST -> guestOf.get(s.id());
            case HOUSEHOLD -> householdOf.get(s.id());
            case TAG -> tagOf.get(s.id());
        };
    }

    /** The structured-output schema (strict: every property required, no others). */
    static Map<String, Object> replySchema() {
        return object(Map.of(
                "assignments", array(object(Map.of("guest", string(), "table", string()))),
                "unplaced", array(object(Map.of("guest", string(), "reason", string()))),
                "tableNotes", array(object(Map.of("table", string(), "why", string()))),
                "summary", string(),
                "newTables", array(object(Map.of("table", string(), "shape", shape()))),   // D-120 (c)
                "removeTables", array(string()),
                "capacityChanges", array(object(Map.of("table", string(), "capacity", integer()))),
                "moveNotes", array(object(Map.of("guest", string(), "why", string())))));      // SEAT-23
    }

    private static Map<String, Object> object(Map<String, Object> properties) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "object");
        m.put("properties", new java.util.TreeMap<>(properties));
        m.put("required", properties.keySet().stream().sorted().toList());
        m.put("additionalProperties", false);
        return m;
    }

    private static Map<String, Object> array(Map<String, Object> items) {
        return Map.of("type", "array", "items", items);
    }

    private static Map<String, Object> string() {
        return Map.of("type", "string");
    }

    /** D-120 (c): a new table's shape, one of the table shapes. */
    private static Map<String, Object> shape() {
        return Map.of("type", "string", "enum", java.util.Arrays.stream(TableShape.values()).map(Enum::name).toList());
    }

    private static Map<String, Object> integer() {
        return Map.of("type", "integer");
    }

    // ---- the reply ---------------------------------------------------------------------------------

    /**
     * The checked shape of a reply in real ids: assignments of known guests to known tables or new
     * tables (an unknown alias or a second seat for the same guest is dropped), the AI's note per
     * unplaced guest and per table, and the summary, all with aliases replaced and cut to length;
     * and (D-115) the new tables it opens, the tables it removes and the capacities it proposes, and
     * (D-120 c) the shapes it sets for new tables,
     * unknown aliases dropped. The checker decides what of it holds.
     */
    public record Mapped(Map<UUID, UUID> proposed, Map<UUID, String> unplacedNotes, Map<UUID, String> tableNotes,
                         String summary, int droppedAliases, List<UUID> newTables, Map<UUID, Integer> capacities,
                         Set<UUID> removals, Map<UUID, TableShape> shapes, Map<UUID, String> moveNotes) {

        public Mapped {
            moveNotes = moveNotes == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(moveNotes));
        }

        public Mapped(Map<UUID, UUID> proposed, Map<UUID, String> unplacedNotes, Map<UUID, String> tableNotes,
                      String summary, int droppedAliases, List<UUID> newTables, Map<UUID, Integer> capacities,
                      Set<UUID> removals, Map<UUID, TableShape> shapes) {
            this(proposed, unplacedNotes, tableNotes, summary, droppedAliases, newTables, capacities, removals, shapes,
                    Map.of());
        }

        public Mapped(Map<UUID, UUID> proposed, Map<UUID, String> unplacedNotes, Map<UUID, String> tableNotes,
                      String summary, int droppedAliases) {
            this(proposed, unplacedNotes, tableNotes, summary, droppedAliases, List.of(), Map.of(), Set.of(),
                    Map.of());
        }

        public Mapped(Map<UUID, UUID> proposed, Map<UUID, String> unplacedNotes, Map<UUID, String> tableNotes,
                      String summary, int droppedAliases, List<UUID> newTables, Map<UUID, Integer> capacities,
                      Set<UUID> removals) {
            this(proposed, unplacedNotes, tableNotes, summary, droppedAliases, newTables, capacities, removals,
                    Map.of());
        }

        /** The checker's input. */
        public com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Proposal proposal() {
            return new com.weddingflow.seating.internal.domain.suggest.SeatingChecker.Proposal(proposed, newTables,
                    capacities, removals);
        }
    }

    /** A table or new-table alias as an id, or null. */
    private UUID anyTable(String alias) {
        if (alias == null) {
            return null;
        }
        String a = alias.trim();
        return tableAliases.containsKey(a) ? tableAliases.get(a) : slotAliases.get(a);
    }

    public Mapped map(AdvisorReply reply) {
        Map<UUID, UUID> proposed = new LinkedHashMap<>();
        int dropped = 0;
        for (AdvisorReply.Assignment a : reply.assignments()) {
            UUID guest = a.guest() == null ? null : guestAliases.get(a.guest().trim());
            UUID table = anyTable(a.table());
            if (guest == null || table == null || proposed.containsKey(guest)) {
                dropped++;
            } else {
                proposed.put(guest, table);
            }
        }
        Map<UUID, String> unplaced = new LinkedHashMap<>();
        for (AdvisorReply.Unplaced u : reply.unplaced()) {
            UUID guest = u.guest() == null ? null : guestAliases.get(u.guest().trim());
            if (guest != null && u.reason() != null) {
                unplaced.putIfAbsent(guest, text(u.reason(), NOTE_MAX));
            }
        }
        Map<UUID, String> tables = new LinkedHashMap<>();
        for (AdvisorReply.TableNote n : reply.tableNotes()) {
            UUID table = anyTable(n.table());
            if (table != null && n.why() != null) {
                tables.putIfAbsent(table, text(n.why(), NOTE_MAX));
            }
        }
        List<UUID> newTables = new ArrayList<>();
        for (String alias : reply.newTables()) {
            UUID slot = slotAliases.get(alias.trim());
            if (slot == null) {
                dropped++;
            } else if (!newTables.contains(slot)) {
                newTables.add(slot);
            }
        }
        Map<UUID, TableShape> shapes = new LinkedHashMap<>();                 // D-120 (c)
        reply.newTableShapes().forEach((alias, shape) -> {
            UUID slot = slotAliases.get(alias);
            TableShape value = java.util.Arrays.stream(TableShape.values()).filter(v -> v.name().equals(shape))
                    .findFirst().orElse(null);
            if (slot != null && value != null) {
                shapes.put(slot, value);
            }
        });
        Set<UUID> removals = new java.util.LinkedHashSet<>();
        for (String alias : reply.removeTables()) {
            UUID table = tableAliases.get(alias.trim());
            if (table == null) {
                dropped++;
            } else {
                removals.add(table);
            }
        }
        Map<UUID, Integer> capacities = new LinkedHashMap<>();
        for (AdvisorReply.CapacityChange c : reply.capacityChanges()) {
            UUID table = anyTable(c.table());
            if (table == null || c.capacity() == null) {
                dropped++;
            } else {
                capacities.putIfAbsent(table, c.capacity());
            }
        }
        Map<UUID, String> moveNotes = new LinkedHashMap<>();                  // SEAT-23
        for (AdvisorReply.MoveNote n : reply.moveNotes()) {
            UUID guest = n.guest() == null ? null : guestAliases.get(n.guest().trim());
            if (guest != null && n.why() != null) {
                moveNotes.putIfAbsent(guest, text(n.why(), NOTE_MAX));
            }
        }
        return new Mapped(proposed, unplaced, tables, text(reply.summary(), SUMMARY_MAX), dropped, newTables,
                capacities, removals, shapes, moveNotes);
    }

    /**
     * The AI's free text for the couple, as stored: control characters and reference brackets gone,
     * trimmed and capped at {@code max} (in the AI's own words), then each known guest, household
     * and table alias replaced by a reference to the real id ({@link NoteText}; resolved to names only
     * in the response). Tags and venue items read as the couple's own labels; an unknown alias reads
     * as a generic word.
     */
    String text(String raw, int max) {
        String clean = NoteText.BRACKETS.matcher(CONTROL.matcher(raw).replaceAll(" ")).replaceAll(" ")
                .replaceAll("[ \\t]+", " ").strip();
        if (clean.length() > max) {
            clean = clean.substring(0, max - 1).strip() + "…";
        }
        Map<String, UUID> households = new HashMap<>();
        householdOf.forEach((id, alias) -> households.put(alias, id));
        Matcher m = ALIAS.matcher(clean);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String alias = m.group();
            String replacement = switch (m.group(1)) {
                case "T", "N" -> {
                    UUID table = anyTable(alias);
                    yield table == null ? "a table" : NoteText.reference(NoteText.Kind.TABLE, table);
                }
                case "K" -> tagNames.containsKey(alias) ? "\"" + tagNames.get(alias) + "\"" : "a group";
                case "V" -> areaLabels.getOrDefault(alias, "a venue item");
                case "R" -> relationTypeLabels.containsKey(alias) ? "\"" + relationTypeLabels.get(alias) + "\""
                        : "a group";
                case "H" -> households.containsKey(alias)
                        ? NoteText.reference(NoteText.Kind.HOUSEHOLD, households.get(alias)) : "a household";
                default -> guestAliases.containsKey(alias)
                        ? NoteText.reference(NoteText.Kind.GUEST, guestAliases.get(alias)) : "a guest";
            };
            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        String stored = out.toString();
        if (stored.length() > STORED_MAX) {                  // never cut inside a reference
            int cut = STORED_MAX - 1;
            if (stored.lastIndexOf('⟦', cut) > stored.lastIndexOf('⟧', cut)) {
                cut = stored.lastIndexOf('⟦', cut);
            }
            stored = stored.substring(0, cut).strip() + "…";
        }
        return stored;
    }

    /** For tests: the alias the request used for a guest. */
    String guestAlias(UUID guest) {
        return guestOf.get(guest);
    }

    /** For tests: the alias the request used for a table or a new table. */
    String tableAlias(UUID table) {
        return tableOf.containsKey(table) ? tableOf.get(table) : slotOf.get(table);
    }

    /** The alias maps hold real ids only on the server side; for diagnostics, counts only. */
    @Override
    public String toString() {
        return "SuggestionPrompt[guests=" + guestOf.size() + ", tables=" + tableOf.size() + ", newTables="
                + slotOf.size() + "]";
    }

    static Set<String> aliasesIn(String text) {
        Set<String> out = new java.util.HashSet<>();
        Matcher m = ALIAS.matcher(text);
        while (m.find()) {
            out.add(m.group());
        }
        return out.stream().collect(Collectors.toSet());
    }
}
