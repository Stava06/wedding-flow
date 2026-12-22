package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Callable;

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

import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-123 (PRD SEAT-35, CONCURRENCY §4f): {@code seatHousehold} moves a household to one table as a
 * whole, all or nothing: every attending member by default, or the members listed with the table
 * the client saw them at; members already there stay; too few free seats → 409
 * {@code not-enough-seats} and nothing changes; tenancy; and races for the last seats.
 */
@ExtendWith(OutputCaptureExtension.class)
class HouseholdSeatingIT extends AbstractPostgresIT {

    private static final int ROUNDS = 15;

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    WeddingApi api;
    User alice;
    User bob;
    UUID wedding;
    String path;
    ExecutorService pool;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        bob = api.signIn("bob");
        wedding = api.createWedding(alice).id();
        addMember(wedding, bob, "EDITOR");
        path = "/api/v1/weddings/" + wedding + "/seating";
        pool = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    @Test
    void theWholeHouseholdMovesFromWhereverItsMembersSit() throws Exception {
        Household riveras = household("The Riveras", adult("Maria"), adult("Tomas"), adult("Lia"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        assign(riveras.id("Maria"), t1);
        assign(riveras.id("Tomas"), t1);

        Response moved = seat(alice, riveras.id, t2, null);

        assertThat(moved.status()).isEqualTo(200);
        assertThat(moved.body().get("tableId").asString()).isEqualTo(t2.toString());
        Map<String, String> from = new HashMap<>();
        moved.body().get("moved").forEach(m -> from.put(m.get("guestId").asString(),
                m.get("fromTableId").isNull() ? null : m.get("fromTableId").asString()));
        assertThat(from).containsEntry(riveras.id("Maria").toString(), t1.toString())
                .containsEntry(riveras.id("Tomas").toString(), t1.toString())
                .containsEntry(riveras.id("Lia").toString(), null)
                .hasSize(3);
        assertThat(tableOf(riveras.id("Maria"))).isEqualTo(t2);
        assertThat(tableOf(riveras.id("Tomas"))).isEqualTo(t2);
        assertThat(tableOf(riveras.id("Lia"))).isEqualTo(t2);
        assertThat(seatsTaken(t1)).isZero();
        assertThat(seatsTaken(t2)).isEqualTo(3);
    }

    @Test
    void waitingAndDeclinedMembersStayWhereTheyAre() throws Exception {
        Household cohens = household("The Cohens", adult("Dana"), adult("Avi"), adult("Noa"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        assign(cohens.id("Avi"), t1);
        attendance.answer(cohens.id("Avi"), RsvpStatus.DECLINED);      // seated, then declined (D-15)
        attendance.answer(cohens.id("Noa"), RsvpStatus.NO_ANSWER);     // waiting (D-100)

        Response moved = seat(alice, cohens.id, t2, null);

        assertThat(moved.status()).isEqualTo(200);
        assertThat(moved.body().get("moved")).hasSize(1);
        assertThat(moved.body().get("skippedNotAttending").asInt()).isEqualTo(2);
        assertThat(tableOf(cohens.id("Dana"))).isEqualTo(t2);
        assertThat(tableOf(cohens.id("Avi"))).isEqualTo(t1);
        assertThat(tableOf(cohens.id("Noa"))).isNull();

        attendance.answer(cohens.id("Dana"), RsvpStatus.DECLINED);
        Response none = seat(alice, cohens.id, t1, null);
        assertThat(none.problem()).isEqualTo("no-guests-to-seat");
    }

    @Test
    void notEnoughSeatsMovesNobody() throws Exception {
        Household riveras = household("The Riveras", adult("Maria"), adult("Tomas"), adult("Lia"), adult("Ana"),
                adult("Leo"));
        Household other = household("Others", adult("Sam"), adult("Kim"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 5);
        assign(riveras.id("Maria"), t1);
        assign(other.id("Sam"), t2);
        assign(other.id("Kim"), t2);

        Response full = seat(alice, riveras.id, t2, null);

        assertThat(full.status()).isEqualTo(409);
        assertThat(full.problem()).isEqualTo("not-enough-seats");
        assertThat(full.body().get("tableId").asString()).isEqualTo(t2.toString());
        assertThat(full.body().get("householdId").asString()).isEqualTo(riveras.id.toString());
        assertThat(full.body().get("capacity").asInt()).isEqualTo(5);
        assertThat(full.body().get("freeSeats").asInt()).isEqualTo(3);
        assertThat(full.body().get("needed").asInt()).isEqualTo(5);
        assertThat(tableOf(riveras.id("Maria"))).isEqualTo(t1);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isEqualTo(3);
    }

    @Test
    void membersAlreadyAtTheTableStayAndDoNotCount() throws Exception {
        Household riveras = household("The Riveras", adult("Maria"), adult("Tomas"), adult("Lia"), adult("Ana"));
        Household other = household("Others", adult("Sam"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 5);
        assign(riveras.id("Maria"), t2);
        assign(riveras.id("Tomas"), t2);
        assign(riveras.id("Lia"), t1);
        assign(other.id("Sam"), t2);

        Response moved = seat(alice, riveras.id, t2, null);

        assertThat(moved.status()).as("2 free seats, 2 members to move").isEqualTo(200);
        assertThat(moved.body().get("moved")).hasSize(2);
        assertThat(seatsTaken(t2)).isEqualTo(5);
        assertThat(seatsTaken(t1)).isZero();

        Response again = seat(alice, riveras.id, t2, null);
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.body().get("moved")).isEmpty();
    }

    @Test
    void aListOfMembersMovesOnlyThemFromWhereTheClientSawThem() throws Exception {
        Household riveras = household("The Riveras", adult("Maria"), adult("Tomas"), adult("Lia"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        assign(riveras.id("Maria"), t1);
        assign(riveras.id("Tomas"), t1);

        Map<UUID, UUID> some = new LinkedHashMap<>();
        some.put(riveras.id("Maria"), t1);
        some.put(riveras.id("Lia"), null);
        Response moved = seat(alice, riveras.id, t2, some);

        assertThat(moved.status()).isEqualTo(200);
        assertThat(tableOf(riveras.id("Maria"))).isEqualTo(t2);
        assertThat(tableOf(riveras.id("Lia"))).isEqualTo(t2);
        assertThat(tableOf(riveras.id("Tomas"))).as("not listed").isEqualTo(t1);

        // The client's view is stale: Tomas is at t1, not unseated.
        Map<UUID, UUID> stale = new LinkedHashMap<>();
        stale.put(riveras.id("Tomas"), null);
        assertThat(seat(alice, riveras.id, t2, stale).problem()).isEqualTo("seat-changed");
        assertThat(tableOf(riveras.id("Tomas"))).isEqualTo(t1);

        // A guest of another household is not one of this household's members.
        Household other = household("Others", adult("Sam"));
        Map<UUID, UUID> foreign = new LinkedHashMap<>();
        foreign.put(other.id("Sam"), null);
        assertThat(seat(alice, riveras.id, t2, foreign).problem()).isEqualTo("not-found");

        // A listed member who isn't attending is refused, nothing moves.
        attendance.answer(riveras.id("Tomas"), RsvpStatus.NO_ANSWER);
        Map<UUID, UUID> waiting = new LinkedHashMap<>();
        waiting.put(riveras.id("Tomas"), t1);
        assertThat(seat(alice, riveras.id, t2, waiting).problem()).isEqualTo("guest-not-attending");
        assertThat(tableOf(riveras.id("Tomas"))).isEqualTo(t1);

        // Validation: an empty list and a guest listed twice.
        assertThat(api.postJson(alice, householdPath(riveras.id), Map.of("tableId", t2, "guests", List.of()))
                .status()).isEqualTo(400);
        Map<String, Object> dana = new HashMap<>();
        dana.put("guestId", riveras.id("Maria"));
        dana.put("fromTableId", t2);
        assertThat(api.postJson(alice, householdPath(riveras.id), Map.of("tableId", t1, "guests",
                List.of(dana, dana))).status()).isEqualTo(400);
    }

    @Test
    void infantsGoWithTheirFamily() throws Exception {
        Household levis = household("The Levis", adult("Ori"), adult("Gal"), infant("Baby", false),
                infant("Tiny", true));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 3);
        assign(levis.id("Ori"), t1);
        assign(levis.id("Baby"), t1);

        Response moved = seat(alice, levis.id, t2, null);

        assertThat(moved.status()).as("Ori, Gal and Tiny take the 3 seats; Baby has none").isEqualTo(200);
        assertThat(tableOf(levis.id("Baby"))).isEqualTo(t2);
        assertThat(tableOf(levis.id("Tiny"))).isEqualTo(t2);
        assertThat(seatsTaken(t2)).isEqualTo(3);

        // Moving only the parents takes the infants along (D-111), as moveSeat does.
        Map<UUID, UUID> parents = new LinkedHashMap<>();
        parents.put(levis.id("Ori"), t2);
        parents.put(levis.id("Gal"), t2);
        UUID t3 = table("Three", 10);
        assertThat(seat(alice, levis.id, t3, parents).status()).isEqualTo(200);
        assertThat(tableOf(levis.id("Baby"))).isEqualTo(t3);
        assertThat(tableOf(levis.id("Tiny"))).isEqualTo(t3);

        // An infant listed on its own to a table without family is refused.
        Map<UUID, UUID> alone = new LinkedHashMap<>();
        alone.put(levis.id("Baby"), t3);
        assertThat(seat(alice, levis.id, t1, alone).problem()).isEqualTo("infant-without-family");
    }

    @Test
    void anotherWeddingsHouseholdOrTableIsNotFound() throws Exception {
        Household riveras = household("The Riveras", adult("Maria"));
        UUID t1 = table("One", 10);
        User carol = api.signIn("carol");
        UUID theirs = api.createWedding(carol).id();
        String theirPath = "/api/v1/weddings/" + theirs + "/seating";
        UUID theirTable = api.postJson(carol, theirPath + "/tables", Map.of("name", "Theirs", "capacity", 5)).id();

        assertThat(api.postJson(carol, theirPath + "/households/" + riveras.id + "/seat",
                Map.of("tableId", theirTable)).problem()).isEqualTo("not-found");
        assertThat(seat(alice, riveras.id, theirTable, null).problem()).isEqualTo("not-found");
        assertThat(api.postJson(carol, householdPath(riveras.id), Map.of("tableId", t1)).status()).isEqualTo(404);
        assertThat(tableOf(riveras.id("Maria"))).isNull();
    }

    /** Two households race for the last seats: exactly one moves, the other gets not-enough-seats. */
    @Test
    void twoHouseholdsRacingForTheLastSeatsLetExactlyOneIn(CapturedOutput output) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            UUID table = table("T" + round, 4);
            Household a = household("A" + round, adult("A1"), adult("A2"), adult("A3"));
            Household b = household("B" + round, adult("B1"), adult("B2"), adult("B3"));

            List<Response> results = together(() -> seat(alice, a.id, table, null),
                    () -> seat(bob, b.id, table, null));

            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(200, 409);
            assertThat(results).filteredOn(r -> r.status() == 409).extracting(Response::problem)
                    .containsExactly("not-enough-seats");
            assertThat(seatsTaken(table)).isEqualTo(3);
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /** A household move against a single move for the last seats: the table never overflows. */
    @Test
    void aHouseholdRacingASingleMoveNeverOverfillsTheTable(CapturedOutput output) throws Exception {
        UUID source = table("Source", 30);
        for (int round = 0; round < ROUNDS; round++) {
            UUID table = table("T" + round, 3);
            Household family = household("F" + round, adult("F1"), adult("F2"), adult("F3"));
            Household single = household("S" + round, adult("S1"));
            assign(family.id("F1"), source);
            assign(single.id("S1"), source);

            List<Response> results = together(() -> seat(alice, family.id, table, null),
                    () -> move(bob, single.id("S1"), table, source));

            List<Integer> statuses = results.stream().map(Response::status).toList();
            if (statuses.getFirst() == 200) {
                assertThat(results.get(1).problem()).isEqualTo("capacity-exceeded");
            } else {
                assertThat(results.get(0).problem()).isEqualTo("not-enough-seats");
                assertThat(results.get(1).status()).isEqualTo(200);
            }
            assertThat(seatsTaken(table)).isLessThanOrEqualTo(3);
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    // ---- helpers --------------------------------------------------------------------------------------

    private record Household(UUID id, Map<String, UUID> members) {
        UUID id(String name) {
            return members.get(name);
        }
    }

    private static Map<String, Object> adult(String name) {
        return Map.of("firstName", name);
    }

    private static Map<String, Object> infant(String name, boolean needsSeat) {
        return Map.of("firstName", name, "ageGroup", "INFANT", "needsSeat", needsSeat);
    }

    @SafeVarargs
    private Household household(String name, Map<String, Object>... members) throws Exception {
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", name, "guests", List.of(members)));
        assertThat(created.status()).isEqualTo(201);
        Map<String, UUID> ids = new HashMap<>();
        created.body().get("members").forEach(m -> ids.put(m.get("firstName").asString(),
                UUID.fromString(m.get("id").asString())));
        attendance.attending(ids.values());
        return new Household(created.id(), ids);
    }

    private UUID table(String name, int capacity) throws Exception {
        return api.postJson(alice, path + "/tables", Map.of("name", name, "capacity", capacity)).id();
    }

    private void assign(UUID guest, UUID table) throws Exception {
        assertThat(api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table)).status())
                .isEqualTo(201);
    }

    private Response move(User user, UUID guest, UUID to, UUID from) throws Exception {
        return api.putJson(user, path + "/assignments/" + guest, Map.of("tableId", to, "fromTableId", from));
    }

    private String householdPath(UUID household) {
        return path + "/households/" + household + "/seat";
    }

    /** {@code members}: guest → the table the client saw it at (null: unseated); null: the whole household. */
    private Response seat(User user, UUID household, UUID table, Map<UUID, UUID> members) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("tableId", table);
        if (members != null) {
            List<Map<String, Object>> listed = new ArrayList<>();
            members.forEach((guest, from) -> {
                Map<String, Object> m = new HashMap<>();
                m.put("guestId", guest);
                m.put("fromTableId", from);
                listed.add(m);
            });
            body.put("guests", listed);
        }
        return api.postJson(user, householdPath(household), body);
    }

    private UUID tableOf(UUID guest) throws Exception {
        for (JsonNode g : api.get(alice, path).body().get("guests")) {
            if (g.get("guestId").asString().equals(guest.toString())) {
                return g.get("tableId").isNull() ? null : UUID.fromString(g.get("tableId").asString());
            }
        }
        return null;
    }

    private static long seatsTaken(UUID table) throws Exception {
        return count("SELECT count(*) FILTER (WHERE takes_seat) FROM seating.seat_assignment WHERE table_id = ?",
                table);
    }

    @SafeVarargs
    private List<Response> together(Callable<Response>... calls) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(calls.length);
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
