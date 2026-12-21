package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Seating resets and their undo (D-110, SEAT-25…SEAT-27; API.md §B9; CONCURRENCY §4e): reset all
 * (unseat, or unseat and delete the tables), reset by tag, the restore that undoes them, the
 * conditional unassign, roles, tenancy and the locks.
 */
@ExtendWith(OutputCaptureExtension.class)
class SeatingResetEndpointIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    WeddingApi api;
    User alice;
    User viewer;
    User stranger;
    UUID wedding;
    String path;
    ExecutorService pool;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        viewer = api.signIn("vera");
        stranger = api.signIn("sam");
        wedding = api.createWedding(alice).id();
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding + "/seating";
        pool = Executors.newFixedThreadPool(8);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    // ---- reset all ------------------------------------------------------------------------------

    @Test
    void resetUnseatsEveryoneAndKeepsTablesNamesNumbersPositionsAndVenueItems() throws Exception {
        UUID t1 = table(Map.of("capacity", 8, "name", "Family", "posX", 400, "posY", 200)).id();
        UUID t2 = table(Map.of("capacity", 8)).id();
        api.postJson(alice, path + "/venue-items", Map.of("kind", "STAGE"));
        List<UUID> guests = guests("Cohen", 3);
        assign(guests.get(0), t1);
        assign(guests.get(1), t1);
        assign(guests.get(2), t2);
        JsonNode before = api.get(viewer, path).body().get("tables");

        Response reset = api.postJson(alice, path + "/reset", Map.of("deleteTables", false));

        assertThat(reset.status()).as(String.valueOf(reset.body())).isEqualTo(200);
        assertThat(reset.body().get("guestsUnseated").asInt()).isEqualTo(3);
        assertThat(reset.body().get("tablesDeleted").asInt()).isZero();
        assertThat(reset.body().get("deletedTables")).isEmpty();
        assertThat(seats(reset.body())).containsEntry(guests.get(0), t1).containsEntry(guests.get(1), t1)
                .containsEntry(guests.get(2), t2).hasSize(3);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isZero();
        JsonNode after = api.get(viewer, path).body();
        assertThat(after.get("tables")).hasSize(2);
        JsonNode family = find(after.get("tables"), t1);
        assertThat(family.get("name").asString()).isEqualTo("Family");
        assertThat(family.get("number").asInt()).isEqualTo(find(before, t1).get("number").asInt());
        assertThat(family.get("posX").asInt()).isEqualTo(400);
        assertThat(family.get("version").asLong()).isEqualTo(find(before, t1).get("version").asLong());
        assertThat(after.get("venueItems")).hasSize(1);
        // Nothing seated any more: a second reset reports zero.
        assertThat(api.postJson(alice, path + "/reset", Map.of()).body().get("guestsUnseated").asInt()).isZero();
    }

    @Test
    void resetWithDeleteRemovesEveryTableButNoVenueItemAndReturnsTheirDefinitions() throws Exception {
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "School")).id();
        api.patchJson(alice, path, Map.of("defaultTableCapacity", 2, "version", 0));
        List<UUID> school = new ArrayList<>(guests("Mizrahi", 2));
        school.addAll(guests("Peretz", 2));
        tag(tag, school);
        JsonNode groupTables = api.postJson(alice, path + "/tables/from-tag", Map.of("tagId", tag)).body()
                .get("tables");
        assertThat(groupTables).hasSize(2);
        UUID couple = table(Map.of("capacity", 4, "name", "Us", "coupleTable", true, "posX", 600, "shape", "RECT",
                "rotation", 90))
                .id();
        api.postJson(alice, path + "/venue-items", Map.of("kind", "BAR"));

        Response reset = api.postJson(alice, path + "/reset", Map.of("deleteTables", true));

        assertThat(reset.status()).isEqualTo(200);
        assertThat(reset.body().get("guestsUnseated").asInt()).isEqualTo(4);
        assertThat(reset.body().get("tablesDeleted").asInt()).isEqualTo(3);
        JsonNode defs = reset.body().get("deletedTables");
        assertThat(defs).extracting(d -> d.get("number").asInt()).containsExactly(1, 2, 3);
        JsonNode us = find(defs, couple);
        assertThat(us.get("name").asString()).isEqualTo("Us");
        assertThat(us.get("coupleTable").asBoolean()).isTrue();
        assertThat(us.get("shape").asString()).isEqualTo("RECT");
        assertThat(us.get("posX").asInt()).isEqualTo(600);
        assertThat(us.get("rotation").asInt()).isEqualTo(90);                   // D-108
        JsonNode first = defs.get(0);
        assertThat(first.get("name").isNull()).isTrue();                 // automatic (D-97)
        assertThat(first.get("groupTagId").asString()).isEqualTo(tag.toString());
        assertThat(first.get("groupIndex").asInt()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM seating.venue_item WHERE wedding_id = ?", wedding)).isEqualTo(1);

        // The undo: the reset's own result, sent back, re-creates the same tables with the same guests.
        Response restored = restore(defs, reset.body().get("unseated"));
        assertThat(restored.status()).as(String.valueOf(restored.body())).isEqualTo(200);
        assertThat(restored.body().get("skipped")).isEmpty();
        assertThat(restored.body().get("renumbered")).isEmpty();
        assertThat(restored.body().get("coupleTableDropped").asBoolean()).isFalse();
        assertThat(restored.body().get("seatedGuestIds")).hasSize(4);
        JsonNode plan = api.get(viewer, path).body().get("tables");
        assertThat(plan).extracting(t -> t.get("name").asString())
                .containsExactly("School 1", "School 2", "Us");
        assertThat(plan.get(2).get("coupleTable").asBoolean()).isTrue();
        assertThat(plan.get(2).get("rotation").asInt()).isEqualTo(90);
        assertThat(plan).extracting(t -> t.get("seatsTaken").asInt()).containsExactly(2, 2, 0);
        Map<UUID, UUID> newIds = new HashMap<>();
        restored.body().get("tableIds").forEach(r -> newIds.put(uuid(r.get("ref")), uuid(r.get("id"))));
        assertThat(newIds).hasSize(3).doesNotContainValue(couple);
        // Each guest is back at the re-created twin of their old table.
        Map<UUID, UUID> oldSeats = seats(reset.body());
        for (UUID guest : school) {
            assertThat(seatOf(guest)).isEqualTo(newIds.get(oldSeats.get(guest)));
        }
    }

    @Test
    void aRestoreSkipsWhatChangedMeanwhileAndReportsIt() throws Exception {
        UUID t1 = table(Map.of("capacity", 2, "coupleTable", true)).id();
        UUID t2 = table(Map.of("capacity", 2)).id();
        List<UUID> guests = guests("Cohen", 4);
        assign(guests.get(0), t1);
        assign(guests.get(1), t1);
        assign(guests.get(2), t2);
        assign(guests.get(3), t2);
        JsonNode reset = api.postJson(alice, path + "/reset", Map.of("deleteTables", true)).body();

        // Meanwhile a partner creates table 1 (the couple's) and seats guest 3 there, deletes guest 1
        // and guest 2 declines.
        UUID partners = table(Map.of("capacity", 4, "coupleTable", true)).id();
        assign(guests.get(3), partners);
        assertThat(api.delete(alice, "/api/v1/weddings/" + wedding + "/guests/" + guests.get(1)).status())
                .isEqualTo(204);
        attendance.answer(guests.get(2), RsvpStatus.DECLINED);

        Response restored = restore(reset.get("deletedTables"), reset.get("unseated"));

        assertThat(restored.status()).as(String.valueOf(restored.body())).isEqualTo(200);
        assertThat(skipped(restored.body())).containsEntry(guests.get(1), "GUEST_GONE")
                .containsEntry(guests.get(2), "NOT_ATTENDING").containsEntry(guests.get(3), "SEATED_ELSEWHERE")
                .hasSize(3);
        assertThat(restored.body().get("seatedGuestIds")).extracting(JsonNode::asString)
                .containsExactly(guests.get(0).toString());
        // Table 1 was taken: the old table 1 came back as the smallest free number, without the couple flag.
        assertThat(restored.body().get("renumbered")).hasSize(1);
        JsonNode renumbered = restored.body().get("renumbered").get(0);
        assertThat(uuid(renumbered.get("ref"))).isEqualTo(t1);
        assertThat(renumbered.get("requested").asInt()).isEqualTo(1);
        assertThat(renumbered.get("number").asInt()).isEqualTo(3);
        assertThat(restored.body().get("coupleTableDropped").asBoolean()).isTrue();
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ? AND couple_table", wedding))
                .isEqualTo(1);
        assertThat(seatOf(guests.get(3))).isEqualTo(partners);
    }

    @Test
    void aRestoreToExistingTablesSkipsFullAndGoneTablesAndNeverTouchesAnotherWedding() throws Exception {
        UUID small = table(Map.of("capacity", 1)).id();
        UUID gone = table(Map.of("capacity", 4)).id();
        List<UUID> guests = guests("Levi", 3);
        assign(guests.get(0), small);
        assign(guests.get(1), gone);
        JsonNode reset = api.postJson(alice, path + "/reset", Map.of()).body();
        assign(guests.get(2), small);                                       // the only seat is taken again
        assertThat(api.delete(alice, path + "/tables/" + gone).status()).isEqualTo(204);

        Response restored = restore(json.createArrayNode(), reset.get("unseated"));

        assertThat(skipped(restored.body())).containsEntry(guests.get(0), "TABLE_FULL")
                .containsEntry(guests.get(1), "TABLE_GONE");

        // Another wedding's table is never a target (it is "gone" from this wedding's view), and
        // another wedding's guest is "gone" too.
        User bob = api.signIn("bob");
        UUID theirs = api.createWedding(bob).id();
        String theirPath = "/api/v1/weddings/" + theirs + "/seating";
        UUID theirTable = api.postJson(bob, theirPath + "/tables", Map.of("capacity", 4)).id();
        UUID theirGuest = UUID.fromString(api.postJson(bob, "/api/v1/weddings/" + theirs + "/households",
                Map.of("displayName", "Theirs", "guests", List.of(Map.of("firstName", "T")))).body()
                .get("members").get(0).get("id").asString());
        attendance.attending(List.of(theirGuest));
        Response cross = api.postJson(alice, path + "/restore", Map.of("assignments", List.of(
                Map.of("guestId", guests.get(1), "tableId", theirTable),
                Map.of("guestId", theirGuest, "tableId", small))));
        assertThat(skipped(cross.body())).containsEntry(guests.get(1), "TABLE_GONE")
                .containsEntry(theirGuest, "GUEST_GONE");
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", theirTable)).isZero();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", theirGuest)).isZero();

        // A group tag of another wedding is dropped from a re-created table.
        UUID theirTag = api.postJson(bob, "/api/v1/weddings/" + theirs + "/tags", Map.of("name", "Secret")).id();
        Response tagged = restore(json.valueToTree(List.of(definition(UUID.randomUUID(), 9, theirTag, 1))),
                json.createArrayNode());
        assertThat(tagged.status()).as(String.valueOf(tagged.body())).isEqualTo(200);
        assertThat(tagged.body().get("tables").get(0).get("name").asString()).isEqualTo("Table 9");
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ? AND group_tag_id IS NOT NULL",
                wedding)).isZero();
    }

    @Test
    void aRestoreIsValidated() throws Exception {
        UUID ref = UUID.randomUUID();
        assertThat(api.postJson(alice, path + "/restore", Map.of()).fieldErrors())
                .containsEntry("/assignments", "TOO_FEW_ITEMS");
        Map<String, Object> bad = new HashMap<>(definition(ref, 0, null, null));
        bad.put("capacity", 31);
        bad.put("groupIndex", 2);
        Map<String, String> errors = api.postJson(alice, path + "/restore", Map.of(
                "tables", List.of(bad, definition(ref, 3, null, null), definition(UUID.randomUUID(), 3, null, null)),
                "assignments", List.of(Map.of("guestId", ref, "tableId", ref), Map.of("guestId", ref, "tableId", ref))))
                .fieldErrors();
        assertThat(errors).containsEntry("/tables/0/number", "OUT_OF_RANGE")
                .containsEntry("/tables/0/capacity", "OUT_OF_RANGE")
                .containsEntry("/tables/0/groupIndex", "OUT_OF_RANGE")
                .containsEntry("/tables/1/id", "DUPLICATE_VALUE")
                .containsEntry("/tables/2/number", "DUPLICATE_VALUE")
                .containsEntry("/assignments/1/guestId", "DUPLICATE_VALUE");
    }

    // ---- reset by tag ---------------------------------------------------------------------------

    @Test
    void resetByTagUnseatsOnlyTheTaggedGuestsAndKeepsTheirTables() throws Exception {
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "Work")).id();
        UUID t1 = table(Map.of("capacity", 8)).id();
        UUID t2 = table(Map.of("capacity", 8)).id();
        List<UUID> work = guests("Work", 2);
        List<UUID> family = guests("Family", 1);
        tag(tag, work);
        assign(work.get(0), t1);
        assign(work.get(1), t1);
        assign(family.get(0), t2);

        Response reset = api.postJson(alice, path + "/reset-by-tag", Map.of("tagId", tag));

        assertThat(reset.status()).isEqualTo(200);
        assertThat(reset.body().get("guestsUnseated").asInt()).isEqualTo(2);
        assertThat(reset.body().get("tablesDeleted").asInt()).isZero();
        assertThat(seats(reset.body())).containsOnlyKeys(work.get(0), work.get(1)).containsValue(t1);
        assertThat(seatOf(family.get(0))).isEqualTo(t2);
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isEqualTo(2);

        // Undo: the same seats come back.
        Response restored = restore(json.createArrayNode(), reset.body().get("unseated"));
        assertThat(restored.body().get("seatedGuestIds")).hasSize(2);
        assertThat(seatOf(work.get(0))).isEqualTo(t1);

        assertThat(api.postJson(alice, path + "/reset-by-tag", Map.of()).fieldErrors())
                .containsEntry("/tagId", "REQUIRED");
    }

    @Test
    void resetByTagTakesTheInfantsItLeavesAloneAndARestoreKeepsInfantsWithTheirFamily() throws Exception {
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "Work")).id();
        UUID t1 = table(Map.of("capacity", 8)).id();
        UUID t2 = table(Map.of("capacity", 8)).id();
        Map<String, UUID> cohens = household("The Cohens", Map.of("firstName", "Dana"), Map.of("firstName", "Avi"),
                Map.of("firstName", "Baby", "ageGroup", "INFANT", "needsSeat", false),
                Map.of("firstName", "Tiny", "ageGroup", "INFANT", "needsSeat", true));
        UUID dana = cohens.get("Dana");
        UUID avi = cohens.get("Avi");
        UUID baby = cohens.get("Baby");
        UUID tiny = cohens.get("Tiny");
        tag(tag, List.of(dana));
        assign(dana, t1);
        assign(baby, t1);
        assign(avi, t2);
        assign(tiny, t2);

        // D-111: Dana was the family at t1, so Baby leaves with her; Tiny stays with Avi at t2.
        Response reset = api.postJson(alice, path + "/reset-by-tag", Map.of("tagId", tag));
        assertThat(reset.status()).isEqualTo(200);
        assertThat(seats(reset.body())).containsOnly(Map.entry(dana, t1), Map.entry(baby, t1));
        assertThat(seatOf(tiny)).isEqualTo(t2);

        // The undo, infant listed first: the family is seated first, so both come back.
        ArrayNode babyFirst = json.createArrayNode();
        babyFirst.addPOJO(Map.of("guestId", baby, "tableId", t1));
        babyFirst.addPOJO(Map.of("guestId", dana, "tableId", t1));
        Response restored = restore(json.createArrayNode(), babyFirst);
        assertThat(restored.status()).isEqualTo(200);
        assertThat(restored.body().get("skipped")).isEmpty();
        assertThat(seatOf(baby)).isEqualTo(t1);
        assertThat(seatOf(dana)).isEqualTo(t1);

        // Without the family at the table, an infant isn't restored there; seated family elsewhere counts.
        assertThat(api.delete(alice, path + "/assignments/" + baby).status()).isEqualTo(204);
        assertThat(api.delete(alice, path + "/assignments/" + tiny).status()).isEqualTo(204);
        ArrayNode alone = json.createArrayNode();
        alone.addPOJO(Map.of("guestId", baby, "tableId", t2));
        alone.addPOJO(Map.of("guestId", tiny, "tableId", t1));
        assertThat(api.delete(alice, path + "/assignments/" + dana).status()).isEqualTo(204);
        Response lone = restore(json.createArrayNode(), alone);
        assertThat(skipped(lone.body())).containsOnly(Map.entry(tiny, "INFANT_WITHOUT_FAMILY"));
        assertThat(seatOf(baby)).as("Avi sits at t2").isEqualTo(t2);
        assertThat(seatOf(tiny)).isNull();
    }

    @Test
    void resetByTagAndItsUndoKeepTheInfantAttentionFlagCurrent() throws Exception {
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "Work")).id();
        UUID t1 = table(Map.of("capacity", 8)).id();
        Map<String, UUID> cohens = household("The Cohens", Map.of("firstName", "Dana"), Map.of("firstName", "Avi"),
                Map.of("firstName", "Baby", "ageGroup", "INFANT", "needsSeat", false));
        UUID avi = cohens.get("Avi");
        UUID baby = cohens.get("Baby");
        tag(tag, List.of(avi));
        assign(cohens.get("Dana"), t1);
        assign(avi, t1);
        assign(baby, t1);
        attendance.answer(cohens.get("Dana"), RsvpStatus.DECLINED);

        // Dana (declined) still sits there, so the baby stays (D-111) and is flagged (the amendment).
        Response reset = api.postJson(alice, path + "/reset-by-tag", Map.of("tagId", tag));
        assertThat(seats(reset.body())).containsOnlyKeys(avi);
        assertThat(seatOf(baby)).isEqualTo(t1);
        assertThat(attention()).containsEntry(baby.toString(), "INFANT_WITHOUT_FAMILY");

        // The undo puts Avi back, and the flag clears.
        assertThat(restore(json.createArrayNode(), reset.body().get("unseated")).status()).isEqualTo(200);
        assertThat(attention()).doesNotContainKey(baby.toString());
    }

    @Test
    void anotherWeddingsTagIsNotFoundAndNothingIsUnseated() throws Exception {
        UUID t1 = table(Map.of("capacity", 8)).id();
        List<UUID> guests = guests("Cohen", 1);
        assign(guests.getFirst(), t1);
        User bob = api.signIn("bob");
        UUID theirs = api.createWedding(bob).id();
        UUID theirTag = api.postJson(bob, "/api/v1/weddings/" + theirs + "/tags", Map.of("name", "Theirs")).id();

        assertThat(api.postJson(alice, path + "/reset-by-tag", Map.of("tagId", theirTag)).problem())
                .isEqualTo("not-found");
        assertThat(api.postJson(alice, path + "/reset-by-tag", Map.of("tagId", UUID.randomUUID())).problem())
                .isEqualTo("not-found");
        assertThat(seatOf(guests.getFirst())).isEqualTo(t1);
    }

    // ---- roles and tenancy ----------------------------------------------------------------------

    @Test
    void onlyEditorsMayResetOrRestoreAndNonMembersSeeNothing() throws Exception {
        UUID t1 = table(Map.of("capacity", 8)).id();
        List<UUID> guests = guests("Cohen", 1);
        assign(guests.getFirst(), t1);
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "Any")).id();
        Map<String, Object> restoreBody = Map.of("assignments", List.of(Map.of("guestId", guests.getFirst(),
                "tableId", t1)));

        for (User user : List.of(viewer, stranger)) {
            String expected = user == viewer ? "forbidden" : "not-found";
            assertThat(api.postJson(user, path + "/reset", Map.of("deleteTables", true)).problem())
                    .isEqualTo(expected);
            assertThat(api.postJson(user, path + "/reset-by-tag", Map.of("tagId", tag)).problem())
                    .isEqualTo(expected);
            assertThat(api.postJson(user, path + "/restore", restoreBody).problem()).isEqualTo(expected);
        }
        assertThat(seatOf(guests.getFirst())).isEqualTo(t1);
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isEqualTo(1);

        // A stranger resetting their own wedding never touches this one.
        UUID theirs = api.createWedding(stranger).id();
        api.postJson(stranger, "/api/v1/weddings/" + theirs + "/seating/tables", Map.of("capacity", 2));
        Response theirReset = api.postJson(stranger, "/api/v1/weddings/" + theirs + "/seating/reset",
                Map.of("deleteTables", true));
        assertThat(theirReset.body().get("tablesDeleted").asInt()).isEqualTo(1);
        assertThat(seatOf(guests.getFirst())).isEqualTo(t1);
    }

    @Test
    void aResetWithoutAPlanChangesNothingAndCreatesNoPlan() throws Exception {
        Response reset = api.postJson(alice, path + "/reset", Map.of("deleteTables", true));
        assertThat(reset.status()).isEqualTo(200);
        assertThat(reset.body().get("guestsUnseated").asInt()).isZero();
        assertThat(reset.body().get("tablesDeleted").asInt()).isZero();
        assertThat(count("SELECT count(*) FROM seating.seating_plan WHERE wedding_id = ?", wedding)).isZero();
    }

    // ---- the conditional unassign (the undo of a seat) ------------------------------------------

    @Test
    void anUnassignWithFromTableOnlyRemovesTheSeatAtThatTable() throws Exception {
        UUID t1 = table(Map.of("capacity", 8)).id();
        UUID t2 = table(Map.of("capacity", 8)).id();
        UUID guest = guests("Cohen", 1).getFirst();
        assign(guest, t2);

        Response changed = api.delete(alice, path + "/assignments/" + guest + "?fromTableId=" + t1);
        assertThat(changed.problem()).isEqualTo("seat-changed");
        assertThat(seatOf(guest)).isEqualTo(t2);
        assertThat(api.delete(alice, path + "/assignments/" + guest + "?fromTableId=" + t2).status()).isEqualTo(204);
        assertThat(seatOf(guest)).isNull();
        // Not seated any more: nothing to do.
        assertThat(api.delete(alice, path + "/assignments/" + guest + "?fromTableId=" + t2).status()).isEqualTo(204);
    }

    // ---- locks (CONCURRENCY §4e) ----------------------------------------------------------------

    /**
     * An assignment in flight holds its table's L6 until it commits. The reset waits for that L6
     * and then unseats the new guest too: after a reset, nobody is seated.
     */
    @Test
    void aResetWaitsForAnAssignmentInFlightAndUnseatsItToo(CapturedOutput output) throws Exception {
        UUID t1 = table(Map.of("capacity", 8)).id();
        List<UUID> guests = guests("Cohen", 2);
        assign(guests.get(0), t1);

        List<Response> results = whileRowIsHeld("seating.seating_table", t1, "FOR NO KEY UPDATE",
                holder -> {
                    try (PreparedStatement insert = holder.prepareStatement("""
                            INSERT INTO seating.seat_assignment (id, wedding_id, plan_id, table_id, guest_id,
                                   takes_seat, assigned_by_user_id, assigned_at, updated_at)
                            SELECT gen_random_uuid(), wedding_id, plan_id, id, ?, true, ?, now(), now()
                              FROM seating.seating_table WHERE id = ?""")) {
                        insert.setObject(1, guests.get(1));
                        insert.setObject(2, alice.id());
                        insert.setObject(3, t1);
                        insert.executeUpdate();
                    }
                },
                () -> api.postJson(alice, path + "/reset", Map.of()));

        assertThat(results.getFirst().body().get("guestsUnseated").asInt()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isZero();
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /** Resets serialize on the plan's L5a with the other plan-wide writers (group seating, numbering). */
    @Test
    void resetsWaitForThePlanLock() throws Exception {
        UUID t1 = table(Map.of("capacity", 8)).id();
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "Any")).id();
        List<UUID> guests = guests("Cohen", 1);
        tag(tag, guests);
        assign(guests.getFirst(), t1);
        UUID plan = UUID.fromString(api.get(viewer, path).body().get("planId").asString());

        List<Response> results = whileRowIsHeld("seating.seating_plan", plan, "FOR NO KEY UPDATE",
                holder -> {
                },
                () -> api.postJson(alice, path + "/reset-by-tag", Map.of("tagId", tag)),
                () -> api.postJson(alice, path + "/reset", Map.of("deleteTables", true)));

        assertThat(results.get(0).body().get("guestsUnseated").asInt()).isEqualTo(1);
        assertThat(results.get(1).body().get("guestsUnseated").asInt()).isZero();
        assertThat(results.get(1).body().get("tablesDeleted").asInt()).isEqualTo(1);
    }

    /** A reset that deletes the tables racing assignments: no deadlock, and no seat or table is left. */
    @Test
    void aResetRacingAssignmentsLeavesNothingBehind(CapturedOutput output) throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID a = table(Map.of("capacity", 10)).id();
            UUID b = table(Map.of("capacity", 10)).id();
            List<UUID> guests = guests("H" + round, 6);
            List<Callable<Response>> calls = new ArrayList<>();
            for (int i = 0; i < guests.size(); i++) {
                UUID guest = guests.get(i);
                UUID to = i % 2 == 0 ? a : b;
                calls.add(() -> api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", to)));
            }
            calls.add(() -> api.postJson(alice, path + "/reset", Map.of("deleteTables", true)));

            List<Response> results = together(calls);

            assertThat(results.subList(0, guests.size())).extracting(Response::status).isSubsetOf(201, 404);
            assertThat(results.getLast().status()).isEqualTo(200);
            assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isZero();
            assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isZero();
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    // ---- helpers --------------------------------------------------------------------------------

    private Response table(Map<String, Object> body) throws Exception {
        Response created = api.postJson(alice, path + "/tables", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created;
    }

    private void assign(UUID guest, UUID table) throws Exception {
        Response r = api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
    }

    private Response restore(JsonNode tables, JsonNode assignments) throws Exception {
        return api.postJson(alice, path + "/restore", Map.of("tables", tables, "assignments", assignments));
    }

    private static Map<String, Object> definition(UUID id, int number, UUID tag, Integer index) {
        Map<String, Object> d = new HashMap<>();
        d.put("id", id);
        d.put("number", number);
        d.put("name", null);
        d.put("capacity", 8);
        d.put("shape", "ROUND");
        d.put("posX", 0);
        d.put("posY", 0);
        d.put("rotation", 0);
        d.put("coupleTable", false);
        d.put("groupTagId", tag);
        d.put("groupIndex", index);
        return d;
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
        attendance.attending(ids);
        return ids;
    }

    private Map<String, String> attention() throws Exception {
        Map<String, String> items = new HashMap<>();
        api.get(alice, path + "/attention").body()
                .forEach(i -> items.put(i.get("guestId").asString(), i.get("reason").asString()));
        return items;
    }

    @SafeVarargs
    private Map<String, UUID> household(String name, Map<String, Object>... members) throws Exception {
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", name, "guests", List.of(members)));
        assertThat(created.status()).isEqualTo(201);
        Map<String, UUID> ids = new HashMap<>();
        created.body().get("members").forEach(m -> ids.put(m.get("firstName").asString(),
                UUID.fromString(m.get("id").asString())));
        attendance.attending(ids.values());
        return ids;
    }

    private void tag(UUID tag, List<UUID> guests) throws Exception {
        Response tagged = api.postJson(alice, "/api/v1/weddings/" + wedding + "/guests/bulk-tag",
                Map.of("guestIds", guests, "addTagIds", List.of(tag)));
        assertThat(tagged.status()).as(String.valueOf(tagged.body())).isLessThan(300);
    }

    private static UUID seatOf(UUID guest) throws Exception {
        List<Map<String, String>> rows = WeddingApi.rows(
                "SELECT table_id::text AS t FROM seating.seat_assignment WHERE guest_id = ?", guest);
        return rows.isEmpty() ? null : UUID.fromString(rows.getFirst().get("t"));
    }

    private static Map<UUID, UUID> seats(JsonNode result) {
        Map<UUID, UUID> out = new HashMap<>();
        result.get("unseated").forEach(s -> out.put(uuid(s.get("guestId")), uuid(s.get("tableId"))));
        return out;
    }

    private static Map<UUID, String> skipped(JsonNode result) {
        Map<UUID, String> out = new HashMap<>();
        result.get("skipped").forEach(s -> out.put(uuid(s.get("guestId")), s.get("reason").asString()));
        return out;
    }

    private static UUID uuid(JsonNode node) {
        return UUID.fromString(node.asString());
    }

    private static JsonNode find(JsonNode tables, UUID id) {
        for (JsonNode t : tables) {
            if (uuid(t.get("id")).equals(id)) {
                return t;
            }
        }
        throw new AssertionError("not found: " + id);
    }

    @FunctionalInterface
    private interface HolderStep {
        void run(Connection holder) throws Exception;
    }

    /**
     * Takes a row lock as the superuser, submits the calls one at a time, each once the previous
     * one is seen waiting on a lock, runs {@code beforeRelease} in the holder's transaction and
     * commits (as GuestConcurrencyIT; wf_app's 5 s {@code lock_timeout} bounds the wait).
     */
    @SafeVarargs
    private List<Response> whileRowIsHeld(String table, UUID id, String lockClause, HolderStep beforeRelease,
                                          Callable<Response>... calls) throws Exception {
        try (Connection holder = PostgresTestContainer.connectAsSuperuser()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT 1 FROM " + table + " WHERE id = ? " + lockClause)) {
                lock.setObject(1, id);
                lock.executeQuery().close();
            }
            List<Future<Response>> futures = new ArrayList<>();
            Instant deadline = Instant.now().plus(Duration.ofSeconds(4));
            for (Callable<Response> call : calls) {
                futures.add(pool.submit(call));
                awaitWaiters(futures.size(), deadline);
            }
            beforeRelease.run(holder);
            holder.commit();
            List<Response> results = new ArrayList<>();
            for (Future<Response> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    private static void awaitWaiters(int waiters, Instant deadline) throws Exception {
        while (count("""
                SELECT count(DISTINCT a.pid)
                  FROM pg_catalog.pg_stat_activity a
                 WHERE a.application_name = 'wf-app' AND a.wait_event_type = 'Lock'
                """) < waiters) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("requests not waiting: " + WeddingApi.rows("""
                        SELECT a.pid::text AS pid, a.state, a.wait_event_type, a.wait_event, left(a.query, 120) AS q
                          FROM pg_catalog.pg_stat_activity a WHERE a.application_name = 'wf-app'"""));
            }
            Thread.sleep(20);
        }
    }

    private List<Response> together(List<Callable<Response>> calls) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(calls.size());
        List<Future<Response>> futures = new ArrayList<>();
        for (Callable<Response> call : calls) {
            futures.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return call.call();
            }));
        }
        List<Response> results = new ArrayList<>();
        for (Future<Response> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        return results;
    }
}
