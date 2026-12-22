package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.ai.AdvisorReply;
import com.weddingflow.seating.internal.ai.AdvisorRequest;
import com.weddingflow.seating.internal.ai.FakeSeatingAdvisor;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-115 end to end with the fake AI: a suggestion that adds tables, removes empty ones and raises
 * capacities, previewed and applied (API.md §B9a; CONCURRENCY §4d). Covers both modes, the
 * outdated draft, another wedding, and apply racing a manual table create or delete.
 */
class SeatingSuggestionTablesIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    @Autowired
    FakeSeatingAdvisor advisor;

    WeddingApi api;
    User alice;
    UUID wedding;
    String path;
    long planVersion;

    @BeforeEach
    void setUp() throws Exception {
        advisor.reset();
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        wedding = api.createWedding(alice).id();
        path = "/api/v1/weddings/" + wedding + "/seating";
        Response size = api.patchJson(alice, path, Map.of("defaultTableCapacity", 4, "version", 0));
        assertThat(size.status()).as(size.body().toString()).isEqualTo(200);
        planVersion = size.body().get("version").asLong();
    }

    @AfterEach
    void tearDown() {
        advisor.reset();
    }

    // ---- START_OVER: add, remove, raise -----------------------------------------------------------

    @Test
    void startOverAddsRemovesAndRaisesTablesAndApplyWritesThemAtOnce() throws Exception {
        UUID school = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "School")).id();
        UUID t1 = table(Map.of("capacity", 4));                                   // number 1
        UUID t2 = table(Map.of("capacity", 4));                                   // 2, empty: removed
        UUID head = table(Map.of("capacity", 4, "name", "Head table"));          // 3, named: kept
        List<UUID> a = household("Avrahami", 3, school);
        List<UUID> b = household("Barzilai", 2, school);
        List<UUID> c = household("Carmeli", 4, null);
        List<UUID> d = household("Dahan", 4, null);
        attendance.attending(a);
        attendance.attending(b);
        attendance.attending(c);
        attendance.attending(d);
        // A and B share the tag: T1 becomes a friends table of 5. C and D get two new tables.
        advisor.respond(request -> {
            JsonNode plan = plan(request);
            Map<String, Integer> sizes = new HashMap<>();
            plan.get("toSeat").forEach(g -> sizes.merge(g.get("household").asString(), 1, Integer::sum));
            Map<String, String> newTable = new HashMap<>();          // the two households of 4: N1, then N2
            List<AdvisorReply.Assignment> seats = new ArrayList<>();
            plan.get("toSeat").forEach(g -> {
                String household = g.get("household").asString();
                String table = sizes.get(household) < 4 ? "T1"
                        : newTable.computeIfAbsent(household, h -> "N" + (newTable.size() + 1));
                seats.add(new AdvisorReply.Assignment(g.get("id").asString(), table));
            });
            return new AdvisorReply(seats, List.of(), List.of(new AdvisorReply.TableNote("N1", "Family at N1")),
                    "Two new tables.", List.of("N1", "N2"), List.of("T2", "T3"),
                    List.of(new AdvisorReply.CapacityChange("T1", 5)), AdvisorReply.Usage.NONE);
        });

        UUID id = suggest("START_OVER");
        JsonNode draft = await(id);

        assertThat(draft.get("status").asString()).as(draft.toString()).isEqualTo("READY");
        JsonNode added = draft.get("addedTables");
        assertThat(added).hasSize(2);
        assertThat(added.get(0).get("number").asInt()).isEqualTo(4);
        assertThat(added.get(1).get("number").asInt()).isEqualTo(5);
        assertThat(added.get(0).get("capacity").asInt()).isEqualTo(4);
        assertThat(added.get(0).get("nameSource").asString()).isEqualTo("GROUPS");
        assertThat(added.get(0).get("name").asString()).isIn("Carmeli", "Dahan");
        // D-102 with D-115's new fields: aliases, numbers, sizes and positions only; no name, typed
        // table name or real id reaches the AI.
        AdvisorRequest sent = advisor.requests().getFirst();
        String everything = sent.systemPrompt() + sent.userContent();
        assertThat(everything).doesNotContain("Avrahami", "Barzilai", "Carmeli", "Dahan", "Head table");
        assertThat(java.util.regex.Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                .matcher(everything).find()).isFalse();
        JsonNode sentPlan = plan(sent);
        assertThat(sentPlan.get("newTables").get(0).propertyNames())
                .containsExactly("id", "number", "shape", "x", "y");
        assertThat(sentPlan.get("tables").get(2).get("removable").asBoolean()).isFalse();   // the named table
        assertThat(draft.get("removedTableIds")).extracting(JsonNode::asString).containsExactly(t2.toString());
        JsonNode raise = draft.get("capacityChanges").get(0);
        assertThat(draft.get("capacityChanges")).hasSize(1);
        assertThat(raise.get("tableId").asString()).isEqualTo(t1.toString());
        assertThat(raise.get("tableNumber").asInt()).isEqualTo(1);
        assertThat(raise.get("from").asInt()).isEqualTo(4);
        assertThat(raise.get("to").asInt()).isEqualTo(5);
        assertThat(raise.get("reason").asString()).isEqualTo("FRIENDS_TABLE");
        Set<UUID> newIds = new HashSet<>();
        added.forEach(t -> newIds.add(UUID.fromString(t.get("tableId").asString())));
        Map<UUID, UUID> seats = seats(draft.get("assignments"));
        assertThat(seats).hasSize(13);
        assertThat(a).allMatch(g -> t1.equals(seats.get(g)));
        assertThat(b).allMatch(g -> t1.equals(seats.get(g)));
        assertThat(c).allMatch(g -> newIds.contains(seats.get(g)));
        draft.get("assignments").forEach(s -> assertThat(s.get("tableNumber").isNull()).isFalse());
        assertThat(draft.get("tableNotes").get(0).get("note").asString()).startsWith("Family at Table ");
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isEqualTo(3);

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());

        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("seated").asInt()).isEqualTo(13);
        assertThat(applied.body().get("addedTables")).hasSize(2);
        assertThat(applied.body().get("removedTables").get(0).get("id").asString()).isEqualTo(t2.toString());
        assertThat(applied.body().get("removedTables").get(0).get("number").asInt()).isEqualTo(2);
        assertThat(applied.body().get("capacityChanges").get(0).get("to").asInt()).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ? AND id = ?", wedding, t2))
                .isZero();
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ? AND id = ?", wedding, head))
                .isOne();
        assertThat(rows("SELECT capacity, version FROM seating.seating_table WHERE id = ?", t1).getFirst())
                .containsEntry("capacity", "5").containsEntry("version", "1");
        for (UUID n : newIds) {
            Map<String, String> row = rows("""
                    SELECT number, capacity, name, wedding_id FROM seating.seating_table WHERE id = ?
                    """, n).getFirst();
            assertThat(row.get("capacity")).isEqualTo("4");
            assertThat(row.get("name")).isNull();                             // automatic (D-97)
            assertThat(row.get("wedding_id")).isEqualTo(wedding.toString());
            assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", n)).isEqualTo(4);
        }
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", t1)).isEqualTo(5);
        assertThat(auditActions(wedding)).contains("SEATING_SUGGESTION_APPLIED");
        assertThat(rows("""
                SELECT details::text AS d FROM audit.audit_entry WHERE wedding_id = ? AND action = 'SEATING_SUGGESTION_APPLIED'
                """, wedding).getFirst().get("d"))
                .contains("\"tablesAdded\": 2", "\"tablesRemoved\": 1", "\"capacitiesRaised\": 1");
        JsonNode plan = api.get(alice, path).body();
        assertThat(plan.get("tables")).extracting(t -> t.get("number").asInt()).containsExactly(1, 3, 4, 5);

        // What an undo needs (D-110, UX.md §6.10a): every seat changed, the raised table's version,
        // and where the added tables went.
        JsonNode result = applied.body();
        assertThat(result.get("seatChanges")).hasSize(13);
        result.get("seatChanges").forEach(change -> assertThat(change.get("fromTableId").isNull()).isTrue());
        assertThat(result.get("capacityChanges").get(0).get("version").asLong()).isEqualTo(1);
        assertThat(result.get("addedTables").get(0).get("shape").asString()).isEqualTo("ROUND");
        assertThat(result.get("addedTables").get(0).has("posX")).isTrue();

        // The SPA's undo, step by step: unseat what apply seated, delete the added tables, re-create
        // the removed one, lower the raise with its version. The plan is as it was before.
        for (JsonNode change : result.get("seatChanges")) {
            assertThat(api.delete(alice, path + "/assignments/" + change.get("guestId").asString() + "?fromTableId="
                    + change.get("toTableId").asString()).status()).isEqualTo(204);
        }
        List<String> addedIds = new ArrayList<>();
        result.get("addedTables").forEach(t -> addedIds.add(t.get("tableId").asString()));
        assertThat(api.postJson(alice, path + "/tables/bulk-delete", Map.of("tableIds", addedIds)).status())
                .isEqualTo(204);
        JsonNode removed = result.get("removedTables").get(0);
        Map<String, Object> definition = new HashMap<>();
        definition.put("id", removed.get("id").asString());
        definition.put("number", removed.get("number").asInt());
        definition.put("name", null);
        definition.put("capacity", removed.get("capacity").asInt());
        definition.put("shape", removed.get("shape").asString());
        definition.put("posX", removed.get("posX").asInt());
        definition.put("posY", removed.get("posY").asInt());
        definition.put("rotation", removed.get("rotation").asInt());
        definition.put("coupleTable", false);
        definition.put("groupTagId", null);
        definition.put("groupIndex", null);
        Response restored = api.postJson(alice, path + "/restore", Map.of("tables", List.of(definition),
                "assignments", List.of()));
        assertThat(restored.status()).as(restored.body().toString()).isEqualTo(200);
        assertThat(api.patchJson(alice, path + "/tables/" + t1, Map.of("capacity", 4, "version",
                result.get("capacityChanges").get(0).get("version").asLong())).status()).isEqualTo(200);
        JsonNode undone = api.get(alice, path).body();
        assertThat(undone.get("tables")).extracting(t -> t.get("number").asInt()).containsExactly(1, 2, 3);
        assertThat(undone.get("tables").get(0).get("capacity").asInt()).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isZero();
    }

    /**
     * D-120: the tables the draft adds are sized to fit (5 guests at a table of 5, not of the default
     * 10) and shaped as the AI set them (a rectangle the couple asked for), apply creates them so, a
     * note that calls a round table rectangular is left out, and every table's name in the draft is
     * the name it will have after the apply (D-97), not its current one.
     */
    @Test
    void addedTablesAreSizedToFitAndShapedAsSetAndNamesFollowTheDraft() throws Exception {
        Response size = api.patchJson(alice, path, Map.of("defaultTableCapacity", 10, "version", planVersion));
        assertThat(size.status()).as(size.body().toString()).isEqualTo(200);
        UUID t1 = table(Map.of("capacity", 3));
        List<UUID> moved = household("Lindqvist", 2, null);
        List<UUID> pair = household("Natarajan", 3, null);
        List<UUID> five = household("Avraham", 5, null);
        attendance.attending(moved);
        attendance.attending(pair);
        attendance.attending(five);
        moved.forEach(g -> assign(g, t1));
        assertThat(api.get(alice, path).body().get("tables").get(0).get("name").asString()).isEqualTo("Lindqvist");
        advisor.respond(request -> {
            AdvisorReply base = reply(request, Map.of(5, "N1", 2, "N2", 3, "T1"), List.of("N1", "N2"), List.of(),
                    List.of());
            return new AdvisorReply(base.assignments(), List.of(),
                    List.of(new AdvisorReply.TableNote("N1", "Friends at a rectangular table, as requested."),
                            new AdvisorReply.TableNote("N2", "The couple at the long table they asked for."),
                            new AdvisorReply.TableNote("T1", "Household together.")),
                    "A plan.", List.of("N1", "N2"), List.of(), List.of(), Map.of("N1", "RECT", "N2", "OVAL"),
                    AdvisorReply.Usage.NONE);
        });

        UUID id = suggest("START_OVER");
        JsonNode draft = await(id);

        assertThat(draft.get("status").asString()).as(draft.toString()).isEqualTo("READY");
        JsonNode added = draft.get("addedTables");
        assertThat(added).hasSize(2);
        assertThat(added).extracting(t -> t.get("capacity").asInt()).containsExactly(5, 5);
        assertThat(added).extracting(t -> t.get("shape").asString()).containsExactly("RECT", "ROUND");
        assertThat(added).extracting(t -> t.get("name").asString()).containsExactly("Avraham", "Lindqvist");
        assertThat(draft.get("capacityChanges")).isEmpty();
        assertThat(draft.get("tableNotes")).extracting(n -> n.get("note").asString())
                .containsExactlyInAnyOrder("Friends at a rectangular table, as requested.", "Household together.");
        Map<String, String> names = new HashMap<>();
        draft.get("tableNames").forEach(n -> names.put(n.get("tableId").asString(), n.get("name").asString()));
        assertThat(names).containsEntry(t1.toString(), "Natarajan")                   // not "Lindqvist" any more
                .containsEntry(added.get(0).get("tableId").asString(), "Avraham")
                .containsEntry(added.get(1).get("tableId").asString(), "Lindqvist").hasSize(3);

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());

        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("seated").asInt()).isEqualTo(10);
        assertThat(applied.body().get("skipped")).isEmpty();
        JsonNode created = applied.body().get("addedTables");
        assertThat(created).extracting(t -> t.get("capacity").asInt()).containsExactly(5, 5);
        assertThat(rows("SELECT capacity, shape FROM seating.seating_table WHERE id = ?",
                UUID.fromString(created.get(0).get("tableId").asString())).getFirst())
                .containsEntry("capacity", "5").containsEntry("shape", "RECT");
        assertThat(rows("SELECT capacity, shape FROM seating.seating_table WHERE id = ?",
                UUID.fromString(created.get(1).get("tableId").asString())).getFirst())
                .containsEntry("capacity", "5").containsEntry("shape", "ROUND");
        assertThat(rows("SELECT capacity FROM seating.seating_table WHERE id = ?", t1).getFirst())
                .containsEntry("capacity", "3");                                   // the plan's table keeps its size
        assertThat(api.get(alice, path).body().get("tables")).extracting(t -> t.get("name").asString())
                .containsExactly("Natarajan", "Avraham", "Lindqvist");             // what the review showed
    }

    /**
     * #100 review: when a table now covers the draft's cell for a new table, apply places the new
     * table in the next free cell (D-99), like a taken number gets the next free one.
     */
    @Test
    void applyMovesANewTableWhoseCellWasTakenMeanwhile() throws Exception {
        UUID t1 = table(Map.of("capacity", 2));
        attendance.attending(household("Big", 4, null));
        UUID id = suggest("FILL_EMPTY");
        JsonNode draft = await(id);
        JsonNode drafted = draft.get("addedTables").get(0);
        int x = drafted.get("posX").asInt();
        int y = drafted.get("posY").asInt();
        long version = api.get(alice, path).body().get("tables").get(0).get("version").asLong();
        assertThat(api.patchJson(alice, path + "/tables/" + t1, Map.of("posX", x, "posY", y, "version", version))
                .status()).isEqualTo(200);                                    // a partner moves T1 there

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());

        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        JsonNode added = applied.body().get("addedTables").get(0);
        assertThat(List.of(added.get("posX").asInt(), added.get("posY").asInt())).isNotEqualTo(List.of(x, y));
        assertThat(rows("SELECT pos_x, pos_y FROM seating.seating_table WHERE id = ?",
                UUID.fromString(added.get("tableId").asString())).getFirst())
                .containsEntry("pos_x", String.valueOf(added.get("posX").asInt()))
                .containsEntry("pos_y", String.valueOf(added.get("posY").asInt()));
    }

    @Test
    void withNoTablesAtAllTheGreedyPassCreatesThem() throws Exception {
        List<UUID> a = household("A", 3, null);
        List<UUID> b = household("B", 3, null);
        attendance.attending(a);
        attendance.attending(b);

        UUID id = suggest("START_OVER");                    // the fake AI proposes nothing
        JsonNode draft = await(id);

        assertThat(draft.get("status").asString()).as(draft.toString()).isEqualTo("READY");
        assertThat(draft.get("addedTables")).hasSize(2);
        assertThat(draft.get("unplaced")).isEmpty();
        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isEqualTo(6);
    }

    // ---- FILL_EMPTY -----------------------------------------------------------------------------------

    @Test
    void fillEmptyAddsAndRaisesButNeverRemovesATableThatHadGuests() throws Exception {
        UUID t1 = table(Map.of("capacity", 2));
        UUID t2 = table(Map.of("capacity", 4));
        List<UUID> seated = household("Seated", 2, null);
        List<UUID> fixedAtT2 = household("Fixed", 3, null);
        attendance.attending(seated);
        attendance.attending(fixedAtT2);
        seated.forEach(g -> assign(g, t1));
        fixedAtT2.forEach(g -> assign(g, t2));
        List<UUID> pair = household("Pair", 2, null);
        List<UUID> four = household("Four", 4, null);
        attendance.attending(pair);
        attendance.attending(four);
        // The pair joins the family at T2 (4 → 5: keeps a whole household with another one);
        // nobody proposes a seat for the four, so the checker adds a table; T1 had guests: kept.
        advisor.respond(request -> reply(request, Map.of(2, "T2"), List.of(), List.of("T1"),
                List.of(new AdvisorReply.CapacityChange("T2", 5))));

        UUID id = suggest("FILL_EMPTY");
        JsonNode draft = await(id);

        assertThat(draft.get("removedTableIds")).isEmpty();
        assertThat(draft.get("capacityChanges").get(0).get("reason").asString()).isEqualTo("HOUSEHOLD_TOGETHER");
        assertThat(draft.get("capacityChanges").get(0).get("to").asInt()).isEqualTo(5);
        assertThat(draft.get("addedTables")).hasSize(1);
        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("seated").asInt()).isEqualTo(6);
        assertThat(rows("SELECT capacity FROM seating.seating_table WHERE id = ?", t2).getFirst())
                .containsEntry("capacity", "5");
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE id = ?", t1)).isOne();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isEqualTo(11);
    }

    // ---- a changed plan ----------------------------------------------------------------------------

    @Test
    void startOverWithTableChangesIsRefusedOnceThePlanChanged() throws Exception {
        table(Map.of("capacity", 2));
        attendance.attending(household("Big", 4, null));
        UUID id = suggest("START_OVER");
        JsonNode draft = await(id);
        assertThat(draft.get("addedTables")).hasSize(1);
        UUID drafted = UUID.fromString(draft.get("addedTables").get(0).get("tableId").asString());
        table(Map.of("capacity", 6));                                            // the plan changed

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());

        assertThat(applied.problem()).isEqualTo("suggestion-outdated");
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE id = ?", drafted)).isZero();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isZero();
    }

    @Test
    void fillEmptyAfterAChangeTakesTheNextFreeNumberAndSkipsARaiseThatIsNoLongerNeeded() throws Exception {
        UUID school = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "School")).id();
        UUID t1 = table(Map.of("capacity", 4));
        List<UUID> a = household("A", 3, school);
        List<UUID> b = household("B", 2, school);
        List<UUID> c = household("C", 4, null);
        attendance.attending(a);
        attendance.attending(b);
        attendance.attending(c);
        advisor.respond(request -> reply(request, Map.of(3, "T1", 2, "T1", 4, "N1"), List.of("N1"), List.of(),
                List.of(new AdvisorReply.CapacityChange("T1", 5))));
        UUID id = suggest("FILL_EMPTY");
        JsonNode draft = await(id);
        assertThat(draft.get("addedTables").get(0).get("number").asInt()).isEqualTo(2);
        // Meanwhile a partner adds table 2 and makes T1 larger by hand.
        UUID manual = table(Map.of("capacity", 4));
        long version = api.get(alice, path).body().get("tables").get(0).get("version").asLong();
        assertThat(api.patchJson(alice, path + "/tables/" + t1, Map.of("capacity", 6, "version", version)).status())
                .isEqualTo(200);

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());

        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("planChanged").asBoolean()).isTrue();
        assertThat(applied.body().get("seated").asInt()).isEqualTo(9);
        assertThat(applied.body().get("capacityChanges")).isEmpty();             // 6 ≥ 5: no raise
        assertThat(applied.body().get("addedTables").get(0).get("number").asInt()).isEqualTo(3);
        assertThat(rows("SELECT capacity FROM seating.seating_table WHERE id = ?", t1).getFirst())
                .containsEntry("capacity", "6");
        assertThat(rows("SELECT number FROM seating.seating_table WHERE id = ?", manual).getFirst())
                .containsEntry("number", "2");
    }

    @Test
    void anotherWeddingCanNeitherSeeNorApplyTheDraft() throws Exception {
        attendance.attending(household("A", 3, null));
        UUID id = suggest("START_OVER");
        assertThat(await(id).get("addedTables")).hasSize(1);
        User mallory = api.signIn("mallory");
        UUID other = api.createWedding(mallory).id();
        String otherPath = "/api/v1/weddings/" + other + "/seating/suggestions/" + id;

        assertThat(api.get(mallory, otherPath).status()).isEqualTo(404);
        assertThat(api.postJson(mallory, otherPath + "/apply", Map.of()).status()).isEqualTo(404);
        assertThat(api.postJson(mallory, path + "/suggestions/" + id + "/apply", Map.of()).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isZero();
    }

    // ---- races (CONCURRENCY §4d) ----------------------------------------------------------------------

    /** Apply (which adds a table) racing a manual createTable: both succeed, the numbers stay distinct. */
    @Test
    void applyRacingAManualTableCreateKeepsNumbersDistinct() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 6; round++) {
                setUp();
                table(Map.of("capacity", 2));
                attendance.attending(household("R" + round, 4, null));
                UUID id = suggest("FILL_EMPTY");
                assertThat(await(id).get("addedTables")).hasSize(1);
                List<Response> results = race(pool,
                        () -> api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of()),
                        () -> api.postJson(alice, path + "/tables", Map.of("capacity", 3)));

                assertThat(results.get(0).status()).as(results.get(0).body().toString()).isEqualTo(200);
                assertThat(results.get(1).status()).as(results.get(1).body().toString()).isEqualTo(201);
                assertThat(results.get(0).body().get("seated").asInt()).isEqualTo(4);
                List<String> numbers = rows("SELECT number FROM seating.seating_table WHERE wedding_id = ?", wedding)
                        .stream().map(r -> r.get("number")).toList();
                assertThat(numbers).hasSize(3).doesNotHaveDuplicates();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** Apply racing the delete of a table the draft raises: either order keeps every invariant. */
    @Test
    void applyRacingAManualTableDeleteKeepsEverySeatingInvariant() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 6; round++) {
                setUp();
                UUID t1 = table(Map.of("capacity", 4));
                UUID t2 = table(Map.of("capacity", 4));
                List<UUID> seated = household("S" + round, 3, null);
                attendance.attending(seated);
                seated.forEach(g -> assign(g, t1));
                attendance.attending(household("P" + round, 2, null));
                advisor.respond(request -> reply(request, Map.of(2, "T1"), List.of(), List.of(),
                        List.of(new AdvisorReply.CapacityChange("T1", 5))));
                UUID id = suggest("FILL_EMPTY");
                assertThat(await(id).get("capacityChanges")).hasSize(1);
                List<Response> results = race(pool,
                        () -> api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of()),
                        () -> api.delete(alice, path + "/tables/" + t1));

                Response apply = results.get(0);
                assertThat(apply.status()).as(apply.body().toString()).isEqualTo(200);
                assertThat(results.get(1).status()).isEqualTo(204);
                assertThat(count("SELECT count(*) FROM seating.seating_table WHERE id = ?", t1)).isZero();
                if (apply.body().get("seated").asInt() == 0) {                  // the delete went first
                    assertThat(apply.body().get("skipped").get(0).get("reason").asString()).isEqualTo("TABLE_GONE");
                }
                assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding))
                        .isZero();                                                  // T1's seats went with it
                assertThat(count("SELECT count(*) FROM seating.seating_table WHERE id = ?", t2)).isOne();
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private List<Response> race(ExecutorService pool, Callable<Response> first, Callable<Response> second)
            throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        List<Callable<Response>> calls = List.of(() -> {
            barrier.await();
            return first.call();
        }, () -> {
            barrier.await();
            return second.call();
        });
        List<Response> results = new ArrayList<>();
        for (Future<Response> f : pool.invokeAll(calls, 30, TimeUnit.SECONDS)) {
            results.add(f.get());
        }
        return results;
    }

    /**
     * The fake AI's answer: each household of a given size to a table alias (sizes not listed are left
     * for the checker), plus table changes.
     */
    private AdvisorReply reply(AdvisorRequest request, Map<Integer, String> tableBySize, List<String> newTables,
                               List<String> removeTables, List<AdvisorReply.CapacityChange> capacities) {
        JsonNode plan = plan(request);
        Map<String, Integer> sizes = new HashMap<>();
        plan.get("toSeat").forEach(g -> sizes.merge(g.get("household").asString(), 1, Integer::sum));
        List<AdvisorReply.Assignment> seats = new ArrayList<>();
        plan.get("toSeat").forEach(g -> {
            String table = tableBySize.get(sizes.get(g.get("household").asString()));
            if (table != null) {
                seats.add(new AdvisorReply.Assignment(g.get("id").asString(), table));
            }
        });
        return new AdvisorReply(seats, List.of(), List.of(), "A plan.", newTables, removeTables, capacities,
                AdvisorReply.Usage.NONE);
    }

    private JsonNode plan(AdvisorRequest request) {
        String content = request.userContent();
        return json.readTree(content.substring(content.indexOf('{')));
    }

    private UUID suggest(String mode) throws Exception {
        Response created = api.postJson(alice, path + "/suggestions", Map.of("mode", mode));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(202);
        return created.id();
    }

    private JsonNode await(UUID id) throws Exception {
        for (int i = 0; i < 200; i++) {
            JsonNode s = api.get(alice, path + "/suggestions/" + id).body();
            String status = s.get("status").asString();
            if (!status.equals("PENDING") && !status.equals("RUNNING")) {
                return s;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("still running: " + id);
    }

    private static Map<UUID, UUID> seats(JsonNode assignments) {
        Map<UUID, UUID> out = new HashMap<>();
        assignments.forEach(a -> out.put(UUID.fromString(a.get("guestId").asString()),
                UUID.fromString(a.get("tableId").asString())));
        return out;
    }

    private UUID table(Map<String, Object> body) throws Exception {
        Response r = api.postJson(alice, path + "/tables", body);
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.id();
    }

    private void assign(UUID guest, UUID table) {
        try {
            Response r = api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
            assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private List<UUID> household(String name, int n, UUID tag) throws Exception {
        List<Map<String, Object>> members = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Map<String, Object> m = new HashMap<>(Map.of("firstName", name + "-" + i, "lastName", name));
            if (tag != null) {
                m.put("tagIds", List.of(tag));
            }
            members.add(m);
        }
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", name, "guests", members));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        List<UUID> ids = new ArrayList<>();
        created.body().get("members").forEach(m -> ids.add(UUID.fromString(m.get("id").asString())));
        return ids;
    }
}
