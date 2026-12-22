package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.ai.AdvisorReply;
import com.weddingflow.seating.internal.ai.AdvisorRequest;
import com.weddingflow.seating.internal.ai.FakeSeatingAdvisor;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * SEAT-23, "Fix warnings" end to end with the fake AI (API.md §B9a; CONCURRENCY §4d): the fewest
 * moves off a table over capacity (D-107), declined seats unseated without an AI call (D-15), a
 * raise instead of moves, nothing to fix, and a draft made outdated by a change.
 */
class SeatingFixWarningsIT extends AbstractPostgresIT {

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

    @BeforeEach
    void setUp() throws Exception {
        advisor.reset();
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        wedding = api.createWedding(alice).id();
        path = "/api/v1/weddings/" + wedding + "/seating";
    }

    @AfterEach
    void tearDown() {
        advisor.reset();
    }

    @Test
    void theFewestGuestsLeaveATableOverCapacityAndApplyMovesThem() throws Exception {
        UUID full = table(6);
        UUID roomy = table(6);
        List<UUID> four = household("Avrahami", 4);
        List<UUID> two = household("Barzilai", 2);
        seat(four, full);
        seat(two, full);
        overCapacity(full, 5);                                  // D-107: late attendees, 6 of 5

        UUID id = suggest();
        JsonNode draft = await(id);

        assertThat(draft.get("status").asString()).as(draft.toString()).isEqualTo("READY");
        assertThat(draft.get("mode").asString()).isEqualTo("FIX_WARNINGS");
        assertThat(draft.get("moves")).hasSize(2);
        draft.get("moves").forEach(m -> {
            assertThat(UUID.fromString(m.get("guestId").asString())).isIn(two);
            assertThat(m.get("fromTableId").asString()).isEqualTo(full.toString());
            assertThat(m.get("toTableId").asString()).isEqualTo(roomy.toString());
            assertThat(m.get("toTableNumber").asInt()).isEqualTo(2);
            assertThat(m.get("reason").asString()).isEqualTo("OVER_CAPACITY");
        });
        assertThat(draft.get("assignments")).hasSize(2);
        assertThat(draft.get("assignments").get(0).get("currentTableId").asString()).isEqualTo(full.toString());
        JsonNode warning = draft.get("warnings").get(0);
        assertThat(draft.get("warnings")).hasSize(1);
        assertThat(warning.get("kind").asString()).isEqualTo("OVER_CAPACITY");
        assertThat(warning.get("seats").asInt()).isEqualTo(6);
        assertThat(warning.get("capacity").asInt()).isEqualTo(5);
        assertThat(warning.get("fixed").asBoolean()).isTrue();
        assertThat(draft.get("unplaced")).isEmpty();

        // D-102: the AI got aliases with the current tables and the warnings, never a name or an id.
        AdvisorRequest sent = advisor.requests().getFirst();
        String everything = sent.systemPrompt() + sent.userContent();
        assertThat(everything).doesNotContain("Avrahami", "Barzilai");
        assertThat(java.util.regex.Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                .matcher(everything).find()).isFalse();
        JsonNode plan = plan(sent);
        assertThat(plan.get("toSeat")).hasSize(6);
        assertThat(plan.get("toSeat").get(0).get("currentTable").asString()).isEqualTo("T1");
        assertThat(plan.get("warnings").get(0).get("kind").asString()).isEqualTo("OVER_CAPACITY");
        assertThat(plan.get("tables").get(0).get("overCapacity").asBoolean()).isTrue();
        assertThat(plan.get("tables").get(0).get("freeSeats").asInt()).isZero();

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("seated").asInt()).isEqualTo(2);
        assertThat(applied.body().get("unseated").asInt()).isZero();
        assertThat(applied.body().get("seatChanges")).hasSize(2);
        assertThat(applied.body().get("seatChanges").get(0).get("fromTableId").asString()).isEqualTo(full.toString());
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", full)).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", roomy)).isEqualTo(2);
        assertThat(auditActions(wedding)).contains("SEATING_SUGGESTION_APPLIED");
    }

    @Test
    void declinedSeatsAreUnseatedWithoutCallingTheAi() throws Exception {
        UUID t1 = table(6);
        List<UUID> family = household("Cohen", 3);
        seat(family, t1);
        attendance.answer(family.getFirst(), RsvpStatus.DECLINED);
        update("""
                UPDATE seating.seat_assignment SET needs_attention = true, attention_reason = 'DECLINED',
                       attention_since = now() WHERE guest_id = ?
                """, family.getFirst());

        UUID id = suggest();
        JsonNode draft = await(id);

        assertThat(draft.get("status").asString()).as(draft.toString()).isEqualTo("READY");
        assertThat(advisor.requests()).as("nothing for the AI to decide").isEmpty();
        assertThat(draft.get("moves")).hasSize(1);
        JsonNode move = draft.get("moves").get(0);
        assertThat(move.get("guestId").asString()).isEqualTo(family.getFirst().toString());
        assertThat(move.get("toTableId").isNull()).isTrue();
        assertThat(move.get("reason").asString()).isEqualTo("DECLINED");
        assertThat(draft.get("warnings").get(0).get("kind").asString()).isEqualTo("DECLINED");
        assertThat(draft.get("assignments")).isEmpty();

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("unseated").asInt()).isEqualTo(1);
        assertThat(applied.body().get("seatChanges").get(0).get("toTableId").isNull()).isTrue();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", family.getFirst()))
                .isZero();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", t1)).isEqualTo(2);
    }

    @Test
    void theAiMayRaiseTheTableInsteadOfMovingAnyone() throws Exception {
        UUID full = table(8);
        List<UUID> four = household("Dahan", 4);
        List<UUID> three = household("Eliav", 3);
        seat(four, full);
        seat(three, full);
        overCapacity(full, 6);                                  // 7 of 6
        advisor.respond(request -> new AdvisorReply(List.of(), List.of(), List.of(), "One more seat at Table 1.",
                List.of(), List.of(), List.of(new AdvisorReply.CapacityChange("T1", 7)), AdvisorReply.Usage.NONE));

        UUID id = suggest();
        JsonNode draft = await(id);

        assertThat(draft.get("moves")).isEmpty();
        JsonNode raise = draft.get("capacityChanges").get(0);
        assertThat(raise.get("from").asInt()).isEqualTo(6);
        assertThat(raise.get("to").asInt()).isEqualTo(7);
        assertThat(raise.get("reason").asString()).isEqualTo("OVER_CAPACITY");
        assertThat(draft.get("warnings").get(0).get("fixed").asBoolean()).isTrue();

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("capacityChanges").get(0).get("version").isNumber()).isTrue();
        assertThat(count("SELECT capacity FROM seating.seating_table WHERE id = ?", full)).isEqualTo(7);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", full)).isEqualTo(7);
    }

    @Test
    void aPlanWithoutWarningsHasNothingToFix() throws Exception {
        UUID t1 = table(6);
        seat(household("Friedman", 2), t1);

        JsonNode draft = await(suggest());

        assertThat(draft.get("status").asString()).isEqualTo("FAILED");
        assertThat(draft.get("errorCode").asString()).isEqualTo("NOTHING_TO_FIX");
        assertThat(advisor.requests()).isEmpty();
    }

    @Test
    void aChangeAfterTheDraftMakesItOutdated() throws Exception {
        UUID full = table(6);
        table(6);
        List<UUID> two = household("Gabay", 2);
        List<UUID> three = household("Halevi", 3);
        seat(two, full);
        seat(three, full);
        overCapacity(full, 4);                                  // 5 of 4
        UUID id = suggest();
        assertThat(await(id).get("status").asString()).isEqualTo("READY");
        Response unseat = api.delete(alice, path + "/assignments/" + three.getFirst());
        assertThat(unseat.status()).as(unseat.body() == null ? "" : unseat.body().toString()).isEqualTo(204);

        assertThat(api.get(alice, path + "/suggestions/" + id).body().get("planChanged").asBoolean()).isTrue();
        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).isEqualTo(409);
        assertThat(applied.body().get("type").asString()).endsWith("/suggestion-outdated");
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", full)).isEqualTo(4);
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private void overCapacity(UUID table, int capacity) throws Exception {
        update("UPDATE seating.seating_table SET capacity = ? WHERE id = ?", capacity, table);
    }

    private JsonNode plan(AdvisorRequest request) {
        String content = request.userContent();
        return json.readTree(content.substring(content.indexOf('{')));
    }

    private UUID suggest() throws Exception {
        Response created = api.postJson(alice, path + "/suggestions", Map.of("mode", "FIX_WARNINGS"));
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

    private UUID table(int capacity) throws Exception {
        Response r = api.postJson(alice, path + "/tables", Map.of("capacity", capacity));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.id();
    }

    private void seat(List<UUID> guests, UUID table) throws Exception {
        attendance.attending(guests);
        for (UUID guest : guests) {
            Response r = api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
            assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        }
    }

    private List<UUID> household(String name, int n) throws Exception {
        List<Map<String, Object>> members = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            members.add(new HashMap<>(Map.of("firstName", name + "-" + i, "lastName", name)));
        }
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", name, "guests", members));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(201);
        List<UUID> ids = new ArrayList<>();
        created.body().get("members").forEach(m -> ids.add(UUID.fromString(m.get("id").asString())));
        return ids;
    }
}
