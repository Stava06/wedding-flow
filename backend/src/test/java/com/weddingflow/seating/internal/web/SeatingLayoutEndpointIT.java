package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Seating v2 (D-95…D-99, SEAT-11…SEAT-17; API.md §B9): the plan's default table size, the table
 * suggestion, the inventory, tables from a household or a tag, automatic names, numbers and
 * renumbering, the couple's table and venue items.
 */
class SeatingLayoutEndpointIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    WeddingApi api;
    User alice;
    User viewer;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        viewer = api.signIn("vera");
        wedding = api.createWedding(alice).id();
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding + "/seating";
    }

    // ---- D-95: settings, suggestion, inventory -------------------------------------------------

    @Test
    void theDefaultTableSizeIsVersionedAndCreatesThePlan() throws Exception {
        JsonNode empty = api.get(viewer, path).body();
        assertThat(empty.get("defaultTableCapacity").asInt()).isEqualTo(10);
        assertThat(empty.get("planVersion").asLong()).isZero();
        assertThat(empty.get("venueItems")).isEmpty();

        Response set = api.patchJson(alice, path, Map.of("defaultTableCapacity", 12, "version", 0));
        assertThat(set.status()).isEqualTo(200);
        assertThat(set.body().get("defaultTableCapacity").asInt()).isEqualTo(12);
        assertThat(set.body().get("version").asLong()).isEqualTo(1);
        assertThat(api.get(viewer, path).body().get("planVersion").asLong()).isEqualTo(1);

        assertThat(api.patchJson(alice, path, Map.of("defaultTableCapacity", 8, "version", 0)).problem())
                .isEqualTo("stale-version");
        assertThat(api.patchJson(alice, path, Map.of("defaultTableCapacity", 31, "version", 1)).fieldErrors())
                .containsEntry("/defaultTableCapacity", "OUT_OF_RANGE");
        assertThat(api.patchJson(viewer, path, Map.of("defaultTableCapacity", 8, "version", 1)).problem())
                .isEqualTo("forbidden");
    }

    @Test
    void theSuggestionCountsSeatTakersAttendingOrNotYetAnswered() throws Exception {
        List<UUID> attending = guests("Cohen", 9);
        attendance.attending(attending);
        List<UUID> awaiting = guests("Levi", 4);
        List<UUID> declined = guests("Peretz", 2);
        declined.forEach(g -> attendance.answer(g, RsvpStatus.DECLINED));
        infant("Baby", false);                                            // takes no seat (D-19)
        createTables(List.of(Map.of("count", 1, "capacity", 10)));

        JsonNode s = api.get(viewer, path + "/suggestion?tableCapacity=5").body();
        assertThat(s.get("tableCapacity").asInt()).isEqualTo(5);
        assertThat(s.get("attendingGuests").asInt()).isEqualTo(9);
        assertThat(s.get("awaitingGuests").asInt()).isEqualTo(4);
        assertThat(s.get("expectedGuests").asInt()).isEqualTo(13);
        assertThat(s.get("suggestedTables").asInt()).isEqualTo(3);
        assertThat(s.get("suggestedTablesForAttending").asInt()).isEqualTo(2);
        assertThat(s.get("existingTables").asInt()).isEqualTo(1);
        assertThat(s.get("existingSeats").asInt()).isEqualTo(10);
        assertThat(s.get("additionalTablesNeeded").asInt()).isEqualTo(1);
        assertThat(api.get(viewer, path + "/suggestion").body().get("tableCapacity").asInt()).isEqualTo(10);
        assertThat(api.get(viewer, path + "/suggestion?tableCapacity=0").fieldErrors())
                .containsEntry("#/query/tableCapacity", "OUT_OF_RANGE");
    }

    @Test
    void theInventoryAppendsNumberedAutomaticTablesAndOnlyEmptyOnesCanBeRemovedInBulk() throws Exception {
        Response first = createTables(List.of(Map.of("count", 3, "capacity", 12),
                Map.of("count", 1, "capacity", 24, "shape", "RECT")));
        assertThat(first.status()).isEqualTo(200);
        JsonNode tables = first.body().get("tables");
        assertThat(tables).extracting(t -> t.get("number").asInt()).containsExactly(1, 2, 3, 4);
        assertThat(tables).extracting(t -> t.get("name").asString())
                .containsExactly("Table 1", "Table 2", "Table 3", "Table 4");
        assertThat(tables).extracting(t -> t.get("nameSource").asString()).containsOnly("NUMBER");
        assertThat(tables.get(3).get("shape").asString()).isEqualTo("RECT");
        assertThat(tables.get(3).get("capacity").asInt()).isEqualTo(24);

        UUID t2 = id(tables.get(1));
        UUID t3 = id(tables.get(2));
        UUID guest = guests("Cohen", 1).getFirst();
        attendance.attending(List.of(guest));
        assign(guest, t3);

        Response occupied = api.postJson(alice, path + "/tables/bulk-delete", Map.of("tableIds", List.of(t2, t3)));
        assertThat(occupied.problem()).isEqualTo("table-not-empty");
        assertThat(occupied.body().get("tableIds")).extracting(JsonNode::asString).containsExactly(t3.toString());
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isEqualTo(4);

        assertThat(api.postJson(alice, path + "/tables/bulk-delete", Map.of("tableIds", List.of(t2))).status())
                .isEqualTo(204);
        // D-98: the next table takes the smallest free number.
        assertThat(createTables(List.of(Map.of("count", 2, "capacity", 8))).body().get("tables"))
                .extracting(t -> t.get("number").asInt()).containsExactly(2, 5);

        assertThat(createTables(List.of(Map.of("count", 0, "capacity", 8))).fieldErrors())
                .containsEntry("/rows/0/count", "OUT_OF_RANGE");
        assertThat(createTables(List.of(Map.of("count", 150, "capacity", 8))).fieldErrors())
                .containsEntry("", "LIMIT_REACHED");
        assertThat(api.postJson(alice, path + "/tables/bulk-delete", Map.of("tableIds", List.of(t3, t3)))
                .fieldErrors()).containsEntry("/tableIds", "DUPLICATE_VALUE");
    }

    // ---- D-96, D-97: tables from a group, automatic names --------------------------------------

    @Test
    void aHouseholdGetsATableNamedAfterItWithOnlyItsAttendingGuests() throws Exception {
        List<UUID> cohens = guests("Cohen", 4);
        attendance.attending(cohens.subList(0, 3));
        UUID household = householdOf(cohens.getFirst());

        Response created = api.postJson(alice, path + "/tables/from-households",
                Map.of("householdIds", List.of(household), "capacity", 6));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        JsonNode table = created.body().get("tables").get(0);
        assertThat(created.body().get("tables")).hasSize(1);
        assertThat(table.get("name").asString()).isEqualTo("Cohen");
        assertThat(table.get("nameSource").asString()).isEqualTo("GROUPS");
        assertThat(table.get("capacity").asInt()).isEqualTo(6);
        assertThat(table.get("seatsTaken").asInt()).isEqualTo(3);
        assertThat(created.body().get("skippedNotAttending").asInt()).isEqualTo(1);
        assertThat(created.body().get("seatedGuestIds")).hasSize(3);

        // A second household joins: the automatic name follows (D-97) ...
        List<UUID> levis = guests("Levi", 1);
        attendance.attending(levis);
        assign(levis.getFirst(), id(table));
        JsonNode plan = api.get(viewer, path).body().get("tables").get(0);
        assertThat(plan.get("name").asString()).isEqualTo("Cohen & Levi");
        assertThat(plan.get("nameGroups")).extracting(JsonNode::asString).containsExactly("Cohen", "Levi");
        // ... until the couple names it, and again after a reset to automatic.
        Response renamed = api.patchJson(alice, path + "/tables/" + id(table), Map.of("name", "Family", "version", 0));
        assertThat(renamed.body().get("name").asString()).isEqualTo("Family");
        assertThat(renamed.body().get("nameSource").asString()).isEqualTo("CUSTOM");
        Map<String, Object> reset = new HashMap<>();
        reset.put("name", null);
        reset.put("version", 1);
        Response automatic = api.patchJson(alice, path + "/tables/" + id(table), reset);
        assertThat(automatic.body().get("name").asString()).isEqualTo("Cohen & Levi");

        // Everyone is seated now: nothing left to seat.
        Response again = api.postJson(alice, path + "/tables/from-households", Map.of("householdIds",
                List.of(household)));
        assertThat(again.problem()).isEqualTo("no-guests-to-seat");
        assertThat(again.body().get("alreadySeated").asInt()).isEqualTo(3);
        assertThat(again.body().get("notAttending").asInt()).isEqualTo(1);
    }

    @Test
    void aTagBiggerThanOneTableIsSplitAndNumberedWithoutSplittingAHousehold() throws Exception {
        api.patchJson(alice, path, Map.of("defaultTableCapacity", 5, "version", 0));
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "School friends")).id();
        List<UUID> all = new ArrayList<>();
        all.addAll(guests("Mizrahi", 4));
        all.addAll(guests("Peretz", 3));
        all.addAll(guests("Biton", 2));
        all.addAll(guests("Azulay", 3));
        attendance.attending(all);
        tag(tag, all);

        Response created = api.postJson(alice, path + "/tables/from-tag", Map.of("tagId", tag));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(200);
        JsonNode tables = created.body().get("tables");
        assertThat(tables).extracting(t -> t.get("name").asString())
                .containsExactly("School friends 1", "School friends 2", "School friends 3");
        assertThat(tables).allSatisfy(t -> assertThat(t.get("seatsTaken").asInt())
                .isLessThanOrEqualTo(t.get("capacity").asInt()));
        assertThat(created.body().get("seatedGuestIds")).hasSize(12);
        // No household is split: each household's guests share one table.
        for (String household : List.of("Mizrahi", "Peretz", "Biton", "Azulay")) {
            assertThat(count("""
                    SELECT count(DISTINCT a.table_id) FROM seating.seat_assignment a
                      JOIN guest.guest g ON g.id = a.guest_id JOIN guest.household h ON h.id = g.household_id
                     WHERE h.display_name = ? AND h.wedding_id = ?""", household, wedding)).isEqualTo(1);
        }
        // A household moving in adds its name after the tag's (D-97).
        List<UUID> cohens = guests("Cohen", 1);
        attendance.attending(cohens);
        UUID roomy = tables.get(2).get("seatsTaken").asInt() < 5 ? id(tables.get(2)) : id(tables.get(1));
        assign(cohens.getFirst(), roomy);
        JsonNode named = find(api.get(viewer, path).body().get("tables"), roomy);
        assertThat(named.get("name").asString()).endsWith(" & Cohen").startsWith("School friends ");
    }

    @Test
    void aHouseholdBiggerThanTheLargestTableIsRefusedAndNothingIsCreated() throws Exception {
        List<UUID> huge = new ArrayList<>(guests("Huge", 20));          // createHousehold takes ≤ 20
        UUID hugeHousehold = householdOf(huge.getFirst());
        for (int i = 0; i < 11; i++) {
            Response added = api.postJson(alice, "/api/v1/weddings/" + wedding + "/guests",
                    Map.of("householdId", hugeHousehold, "firstName", "More" + i));
            assertThat(added.status()).as(String.valueOf(added.body())).isEqualTo(201);
            huge.add(added.id());
        }
        attendance.attending(huge);
        Response refused = api.postJson(alice, path + "/tables/from-households",
                Map.of("householdIds", List.of(householdOf(huge.getFirst()))));
        assertThat(refused.problem()).isEqualTo("household-too-large");
        assertThat(refused.body().get("seatsNeeded").asInt()).isEqualTo(31);
        assertThat(refused.body().get("maxCapacity").asInt()).isEqualTo(30);
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isZero();

        assertThat(api.postJson(alice, path + "/tables/from-households",
                Map.of("householdIds", List.of(UUID.randomUUID()))).problem()).isEqualTo("not-found");
        assertThat(api.postJson(alice, path + "/tables/from-tag", Map.of("tagId", UUID.randomUUID())).problem())
                .isEqualTo("not-found");
    }

    // ---- D-98: numbers ------------------------------------------------------------------------

    @Test
    void numbersAreUniqueEditableAndRenumberedByPosition() throws Exception {
        UUID a = table(Map.of("capacity", 8, "posX", 400, "posY", 0)).id();
        UUID b = table(Map.of("capacity", 8, "posX", 0, "posY", 10)).id();
        UUID c = table(Map.of("capacity", 8, "posX", 200, "posY", 300)).id();

        assertThat(table(Map.of("capacity", 8, "number", 2)).problem()).isEqualTo("table-number-taken");
        Response taken = api.patchJson(alice, path + "/tables/" + a, Map.of("number", 3, "version", 0));
        assertThat(taken.problem()).isEqualTo("table-number-taken");
        assertThat(taken.body().get("number").asInt()).isEqualTo(3);
        Response moved = api.patchJson(alice, path + "/tables/" + a, Map.of("number", 40, "version", 0));
        assertThat(moved.body().get("number").asInt()).isEqualTo(40);

        Response ltr = api.postJson(alice, path + "/tables/renumber", Map.of());
        assertThat(ltr.status()).isEqualTo(200);
        assertThat(numbers()).containsEntry(b, 1).containsEntry(a, 2).containsEntry(c, 3);
        Response rtl = api.postJson(alice, path + "/tables/renumber", Map.of("readingDirection", "RTL"));
        assertThat(rtl.status()).isEqualTo(200);
        assertThat(numbers()).containsEntry(a, 1).containsEntry(b, 2).containsEntry(c, 3);
        // A renumbered table's version moved on, so a stale edit is refused.
        assertThat(api.patchJson(alice, path + "/tables/" + b, Map.of("posX", 1, "version", 0)).problem())
                .isEqualTo("stale-version");
    }

    // ---- D-116: relations group the tables, family nearest the couple ---------------------------

    @Test
    void householdsGroupBySideAndRelationAndFamilySitsNearestTheCouple() throws Exception {
        UUID couple = table(Map.of("capacity", 2, "coupleTable", true, "posX", 2000, "posY", 2000)).id();
        List<UUID> levi = related(guests("Levi", 3), "BRIDE", "FAMILY", "IMMEDIATE");
        List<UUID> cohen = related(guests("Cohen", 3), "GROOM", "FRIENDS", null);
        List<UUID> peretz = related(guests("Peretz", 3), "BRIDE", "FAMILY", "EXTENDED");
        List<UUID> mizrahi = related(guests("Mizrahi", 3), "GROOM", "FRIENDS", null);
        List<UUID> all = new ArrayList<>();
        List.of(levi, cohen, peretz, mizrahi).forEach(all::addAll);
        attendance.attending(all);
        List<UUID> households = new ArrayList<>();
        for (List<UUID> h : List.of(cohen, levi, mizrahi, peretz)) {
            households.add(householdOf(h.getFirst()));
        }

        Response created = api.postJson(alice, path + "/tables/from-households",
                Map.of("householdIds", households, "capacity", 6));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(200);
        assertThat(created.body().get("tables")).hasSize(2);

        Map<UUID, UUID> seat = new HashMap<>();
        WeddingApi.rows("SELECT guest_id::text AS g, table_id::text AS t FROM seating.seat_assignment "
                + "WHERE wedding_id = ?", wedding).forEach(r -> seat.put(UUID.fromString(r.get("g")),
                UUID.fromString(r.get("t"))));
        UUID familyTable = seat.get(levi.getFirst());
        UUID friendsTable = seat.get(cohen.getFirst());
        assertThat(familyTable).isNotEqualTo(friendsTable);
        assertThat(peretz).allMatch(g -> seat.get(g).equals(familyTable));
        assertThat(mizrahi).allMatch(g -> seat.get(g).equals(friendsTable));

        JsonNode tables = api.get(viewer, path).body().get("tables");
        assertThat(distance(find(tables, familyTable), find(tables, couple)))
                .isLessThan(distance(find(tables, friendsTable), find(tables, couple)));
        assertThat(find(tables, couple).get("posX").asInt()).as("the couple's table never moves").isEqualTo(2000);
    }

    // ---- D-99: the couple's table and venue items ------------------------------------------

    @Test
    void thereIsAtMostOneCouplesTable() throws Exception {
        Response couple = table(Map.of("capacity", 4, "coupleTable", true));
        assertThat(couple.body().get("coupleTable").asBoolean()).isTrue();
        UUID other = table(Map.of("capacity", 8)).id();
        assertThat(api.patchJson(alice, path + "/tables/" + other, Map.of("coupleTable", true, "version", 0))
                .problem()).isEqualTo("couple-table-exists");
        assertThat(api.patchJson(alice, path + "/tables/" + couple.id(), Map.of("coupleTable", false, "version", 0))
                .status()).isEqualTo(200);
        assertThat(api.patchJson(alice, path + "/tables/" + other, Map.of("coupleTable", true, "version", 0))
                .status()).isEqualTo(200);
    }

    @Test
    void venueItemsArePlacedMovedAndRemoved() throws Exception {
        Response floor = api.postJson(alice, path + "/venue-items", Map.of("kind", "DANCE_FLOOR", "posX", 200));
        assertThat(floor.status()).isEqualTo(201);
        assertThat(floor.raw().getHeader("Location")).endsWith("/seating/venue-items/" + floor.id());
        assertThat(floor.body().get("width").asInt()).isEqualTo(400);
        assertThat(floor.body().get("label").isNull()).isTrue();

        Response moved = api.patchJson(alice, path + "/venue-items/" + floor.id(),
                Map.of("posY", 600, "label", "Dance floor", "version", 0));
        assertThat(moved.body().get("posY").asInt()).isEqualTo(600);
        assertThat(moved.body().get("version").asLong()).isEqualTo(1);
        assertThat(api.patchJson(alice, path + "/venue-items/" + floor.id(), Map.of("posY", 0, "version", 0))
                .problem()).isEqualTo("stale-version");
        assertThat(api.get(viewer, path).body().get("venueItems")).hasSize(1);

        Response invalid = api.postJson(alice, path + "/venue-items", Map.of("kind", "BAR", "width", 5));
        assertThat(invalid.fieldErrors()).containsEntry("/width", "OUT_OF_RANGE");
        assertThat(api.postJson(alice, path + "/venue-items", Map.of("label", "x")).fieldErrors())
                .containsEntry("/kind", "REQUIRED");
        assertThat(api.postJson(viewer, path + "/venue-items", Map.of("kind", "BAR")).problem())
                .isEqualTo("forbidden");

        assertThat(api.delete(alice, path + "/venue-items/" + floor.id()).status()).isEqualTo(204);
        assertThat(api.delete(alice, path + "/venue-items/" + floor.id()).problem()).isEqualTo("not-found");
    }

    // ---- D-108: rotation ----------------------------------------------------------------------

    @Test
    void tablesAndVenueItemsRotateWithinZeroTo359AndKeepTheirPosition() throws Exception {
        Response rect = table(Map.of("capacity", 12, "shape", "RECT", "posX", 400, "posY", 200));
        assertThat(rect.body().get("rotation").asInt()).isZero();
        Response turned = api.patchJson(alice, path + "/tables/" + rect.id(), Map.of("rotation", 90, "version", 0));
        assertThat(turned.status()).isEqualTo(200);
        assertThat(turned.body().get("rotation").asInt()).isEqualTo(90);
        assertThat(turned.body().get("posX").asInt()).isEqualTo(400);
        assertThat(turned.body().get("version").asLong()).isEqualTo(1);
        // the same angle again changes nothing, so the version stays
        assertThat(api.patchJson(alice, path + "/tables/" + rect.id(), Map.of("rotation", 90, "version", 1))
                .body().get("version").asLong()).isEqualTo(1);
        // an old version is refused, the angle is not lost
        assertThat(api.patchJson(alice, path + "/tables/" + rect.id(), Map.of("rotation", 0, "version", 0))
                .problem()).isEqualTo("stale-version");
        // a shape change keeps the angle (the SPA draws ROUND unrotated)
        Response round = api.patchJson(alice, path + "/tables/" + rect.id(), Map.of("shape", "ROUND", "version", 1));
        assertThat(round.body().get("rotation").asInt()).isEqualTo(90);

        Map<String, Object> outOfRange = new HashMap<>(Map.of("rotation", 360, "version", 2));
        assertThat(api.patchJson(alice, path + "/tables/" + rect.id(), outOfRange).fieldErrors())
                .containsEntry("/rotation", "OUT_OF_RANGE");
        outOfRange.put("rotation", -15);
        assertThat(api.patchJson(alice, path + "/tables/" + rect.id(), outOfRange).fieldErrors())
                .containsEntry("/rotation", "OUT_OF_RANGE");
        Map<String, Object> cleared = new HashMap<>();
        cleared.put("rotation", null);
        cleared.put("version", 2);
        assertThat(api.patchJson(alice, path + "/tables/" + rect.id(), cleared).fieldErrors())
                .containsEntry("/rotation", "REQUIRED");
        assertThat(table(Map.of("capacity", 8, "shape", "RECT", "rotation", 359)).body().get("rotation").asInt())
                .isEqualTo(359);
        assertThat(table(Map.of("capacity", 8, "rotation", 400)).fieldErrors())
                .containsEntry("/rotation", "OUT_OF_RANGE");

        Response stage = api.postJson(alice, path + "/venue-items", Map.of("kind", "STAGE", "rotation", 270));
        assertThat(stage.body().get("rotation").asInt()).isEqualTo(270);
        Response resized = api.patchJson(alice, path + "/venue-items/" + stage.id(),
                Map.of("rotation", 15, "width", 600, "height", 200, "version", 0));
        assertThat(resized.body().get("rotation").asInt()).isEqualTo(15);
        assertThat(resized.body().get("width").asInt()).isEqualTo(600);
        assertThat(api.patchJson(alice, path + "/venue-items/" + stage.id(), Map.of("rotation", 360, "version", 1))
                .fieldErrors()).containsEntry("/rotation", "OUT_OF_RANGE");
        assertThat(api.patchJson(alice, path + "/venue-items/" + stage.id(), Map.of("rotation", 30, "version", 0))
                .problem()).isEqualTo("stale-version");

        JsonNode plan = api.get(viewer, path).body();
        assertThat(plan.get("tables").get(0).get("rotation").asInt()).isEqualTo(90);
        assertThat(plan.get("venueItems").get(0).get("rotation").asInt()).isEqualTo(15);
        assertThat(count("SELECT count(*) FROM seating.venue_item WHERE id = ? AND rotation = 15", stage.id()))
                .isEqualTo(1);
    }

    @Test
    void anotherWeddingsVenueItemIsNotFound() throws Exception {
        User bob = api.signIn("bob");
        UUID theirs = api.createWedding(bob).id();
        UUID item = api.postJson(bob, "/api/v1/weddings/" + theirs + "/seating/venue-items", Map.of("kind", "STAGE"))
                .id();
        assertThat(api.patchJson(alice, path + "/venue-items/" + item, Map.of("posX", 1, "version", 0)).problem())
                .isEqualTo("not-found");
        assertThat(api.delete(alice, path + "/venue-items/" + item).problem()).isEqualTo("not-found");
        assertThat(count("SELECT count(*) FROM seating.venue_item WHERE id = ?", item)).isEqualTo(1);
    }

    // ---- helpers --------------------------------------------------------------------------------

    private Response table(Map<String, Object> body) throws Exception {
        return api.postJson(alice, path + "/tables", body);
    }

    private Response createTables(List<Map<String, Object>> rows) throws Exception {
        return api.postJson(alice, path + "/tables/bulk-create", Map.of("rows", rows));
    }

    private void assign(UUID guest, UUID table) throws Exception {
        Response r = api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
    }

    private Map<UUID, Integer> numbers() throws Exception {
        Map<UUID, Integer> out = new HashMap<>();
        api.get(viewer, path).body().get("tables").forEach(t -> out.put(id(t), t.get("number").asInt()));
        return out;
    }

    private List<UUID> guests(String household, int n) throws Exception {
        List<Map<String, Object>> members = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            members.add(Map.of("firstName", "Guest" + i));
        }
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", household, "guests", members));
        assertThat(created.status()).isEqualTo(201);
        List<UUID> ids = new ArrayList<>();
        created.body().get("members").forEach(m -> ids.add(UUID.fromString(m.get("id").asString())));
        return ids;
    }

    private void infant(String household, boolean needsSeat) throws Exception {
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", household, "guests", List.of(Map.of("firstName", "Baby", "ageGroup", "INFANT",
                        "needsSeat", needsSeat))));
        attendance.answer(UUID.fromString(created.body().get("members").get(0).get("id").asString()),
                RsvpStatus.ATTENDING);
    }

    private void tag(UUID tag, List<UUID> guests) throws Exception {
        Response tagged = api.postJson(alice, "/api/v1/weddings/" + wedding + "/guests/bulk-tag",
                Map.of("guestIds", guests, "addTagIds", List.of(tag)));
        assertThat(tagged.status()).as(String.valueOf(tagged.body())).isLessThan(300);
    }

    private List<UUID> related(List<UUID> guests, String side, String relation, String closeness)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("guestIds", guests);
        body.put("side", side);
        body.put("relation", relation);
        body.put("closeness", closeness);
        Response set = api.postJson(alice, "/api/v1/weddings/" + wedding + "/guests/bulk-relations", body);
        assertThat(set.status()).as(String.valueOf(set.body())).isEqualTo(200);
        return guests;
    }

    private static long distance(JsonNode a, JsonNode b) {
        long dx = a.get("posX").asLong() - b.get("posX").asLong();
        long dy = a.get("posY").asLong() - b.get("posY").asLong();
        return dx * dx + dy * dy;
    }

    private UUID householdOf(UUID guest) throws Exception {
        return UUID.fromString(WeddingApi.rows("SELECT household_id::text AS h FROM guest.guest WHERE id = ?", guest)
                .getFirst().get("h"));
    }

    private static UUID id(JsonNode node) {
        return UUID.fromString(node.get("id").asString());
    }

    private static JsonNode find(JsonNode tables, UUID id) {
        for (JsonNode t : tables) {
            if (id(t).equals(id)) {
                return t;
            }
        }
        throw new AssertionError("not found: " + id);
    }
}
