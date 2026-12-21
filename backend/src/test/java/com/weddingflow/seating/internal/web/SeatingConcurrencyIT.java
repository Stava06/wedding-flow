package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * The seating invariants under concurrent requests against real PostgreSQL (PRD NFR
 * "Concurrency", US-06; CONCURRENCY §2, §3, §4, §4a, §4b): capacity races, one seat per guest,
 * racing moves, crossing moves, a capacity reduction racing assignments, group seating (D-96)
 * racing itself and single assignments, and table numbering (D-98) under concurrent creates. Every race runs many rounds.
 */
@ExtendWith(OutputCaptureExtension.class)
class SeatingConcurrencyIT extends AbstractPostgresIT {

    private static final int ROUNDS = 25;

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
        pool = Executors.newFixedThreadPool(10);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    /** US-06 #1, CONC §2 (a): capacity 10, 9 seated, two different guests at once → one 201, one capacity-exceeded. */
    @Test
    void twoAssignmentsForTheLastSeatLetExactlyOneIn(CapturedOutput output) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            UUID table = table("T" + round, 10);
            List<UUID> guests = guests("H" + round, 11);
            for (UUID g : guests.subList(0, 9)) {
                assertThat(assign(alice, g, table).status()).isEqualTo(201);
            }

            List<Response> results = together(() -> assign(alice, guests.get(9), table),
                    () -> assign(bob, guests.get(10), table));

            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
            assertThat(results).filteredOn(r -> r.status() == 409).extracting(Response::problem)
                    .containsExactly("capacity-exceeded");
            assertThat(seated(table)).isEqualTo(10);
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /** CONC §2 (d): ten guests at once for a table of five → exactly five seats. */
    @Test
    void tenGuestsRacingForFiveSeatsFillItExactly(CapturedOutput output) throws Exception {
        for (int round = 0; round < 5; round++) {
            UUID table = table("T" + round, 5);
            List<UUID> guests = guests("H" + round, 10);
            List<Callable<Response>> calls = new ArrayList<>();
            for (int i = 0; i < guests.size(); i++) {
                UUID g = guests.get(i);
                User user = i % 2 == 0 ? alice : bob;
                calls.add(() -> assign(user, g, table));
            }

            List<Response> results = together(calls);

            assertThat(results).filteredOn(r -> r.status() == 201).hasSize(5);
            assertThat(results).filteredOn(r -> r.status() != 201).extracting(Response::problem)
                    .containsOnly("capacity-exceeded").hasSize(5);
            assertThat(seated(table)).isEqualTo(5);
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /** SEAT-4, CONC §3: one guest at two tables at once → one row, one 201 and one guest-already-seated. */
    @Test
    void oneGuestAssignedToTwoTablesAtOnceGetsOneSeat() throws Exception {
        UUID t1 = table("One", 30);
        UUID t2 = table("Two", 30);
        for (int round = 0; round < ROUNDS; round++) {
            UUID g = guests("H" + round, 1).getFirst();

            List<Response> results = together(() -> assign(alice, g, t1), () -> assign(bob, g, t2));

            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(201, 409);
            assertThat(results).filteredOn(r -> r.status() == 409).extracting(Response::problem)
                    .containsExactly("guest-already-seated");
            assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", g)).isEqualTo(1);
        }
    }

    /** US-06 #2, CONC §4 (a): a guest at T1 moved to T2 and T3 at once ends at exactly one of them. */
    @Test
    void twoMovesOfOneGuestLeaveItAtExactlyOneTable(CapturedOutput output) throws Exception {
        UUID t1 = table("One", 30);
        UUID t2 = table("Two", 30);
        UUID t3 = table("Three", 30);
        for (int round = 0; round < ROUNDS; round++) {
            UUID g = guests("H" + round, 1).getFirst();
            assertThat(assign(alice, g, t1).status()).isEqualTo(201);

            List<Response> results = together(() -> move(alice, g, t2, t1), () -> move(bob, g, t3, t1));

            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(200, 409);
            assertThat(results).filteredOn(r -> r.status() == 409).extracting(Response::problem)
                    .containsExactly("seat-changed");
            UUID winner = UUID.fromString(results.stream().filter(r -> r.status() == 200).findFirst().orElseThrow()
                    .text("tableId"));
            assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", g)).isEqualTo(1);
            assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND table_id = ?", g,
                    winner)).isEqualTo(1);
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /** CONC §4 (b): crossing moves between two tables one seat short of full → both succeed, no deadlock. */
    @Test
    void crossingMovesDoNotDeadlock(CapturedOutput output) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            UUID t1 = table("A" + round, 3);
            UUID t2 = table("B" + round, 3);
            List<UUID> guests = guests("H" + round, 4);
            assign(alice, guests.get(0), t1);
            assign(alice, guests.get(1), t1);
            assign(alice, guests.get(2), t2);
            assign(alice, guests.get(3), t2);

            List<Response> results = together(() -> move(alice, guests.get(0), t2, t1),
                    () -> move(bob, guests.get(2), t1, t2));

            assertThat(results).extracting(Response::status).containsExactly(200, 200);
            assertThat(seated(t1)).isEqualTo(2);
            assertThat(seated(t2)).isEqualTo(2);
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /** CONC §4 (c): lowering capacity while guests are being seated never leaves more seated than capacity. */
    @Test
    void aCapacityReductionRacingAssignmentsNeverOverfillsTheTable(CapturedOutput output) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            UUID table = table("T" + round, 4);
            List<UUID> guests = guests("H" + round, 4);
            assign(alice, guests.get(0), table);
            assign(alice, guests.get(1), table);

            List<Response> results = together(
                    () -> api.patchJson(bob, path + "/tables/" + table, Map.of("capacity", 2, "version", 0)),
                    () -> assign(alice, guests.get(2), table),
                    () -> assign(alice, guests.get(3), table));

            int capacity = (int) count("SELECT capacity FROM seating.seating_table WHERE id = ?", table);
            assertThat(seated(table)).isLessThanOrEqualTo(capacity);
            Response reduction = results.getFirst();
            if (reduction.status() == 200) {
                assertThat(capacity).isEqualTo(2);
                assertThat(seated(table)).isEqualTo(2);
            } else {
                assertThat(reduction.problem()).isEqualTo("capacity-below-assigned");
                assertThat(capacity).isEqualTo(4);
            }
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    // ---- seating v2 (D-96, D-98; CONCURRENCY §4a, §4b) ------------------------------------------

    /** CONC §4a (a): the same tag seated twice at once → one creates the tables, the other finds nobody left. */
    @Test
    void theSameTagSeatedTwiceAtOnceSeatsEveryGuestOnce(CapturedOutput output) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "Tag" + round)).id();
            List<UUID> members = new ArrayList<>();
            members.addAll(guests("A" + round, 4));
            members.addAll(guests("B" + round, 4));
            members.addAll(guests("C" + round, 3));
            assertThat(api.postJson(alice, "/api/v1/weddings/" + wedding + "/guests/bulk-tag",
                    Map.of("guestIds", members, "addTagIds", List.of(tag))).status()).isLessThan(300);

            List<Response> results = together(() -> fromTag(alice, tag), () -> fromTag(bob, tag));

            assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(200, 409);
            assertThat(results).filteredOn(r -> r.status() == 409).extracting(Response::problem)
                    .containsExactly("no-guests-to-seat");
            for (UUID g : members) {
                assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", g)).isEqualTo(1);
            }
            assertNoTableOverfull();
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /**
     * CONC §4a (b): a household seated at new tables while its members are assigned one by one to
     * an existing table → every guest has at most one seat, no table overfills, and the group
     * seating either wins or fails as a whole (guest-already-seated: nothing of it remains).
     */
    @Test
    void aGroupSeatingRacingSingleAssignmentsKeepsEveryInvariant(CapturedOutput output) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            UUID existing = table("Existing" + round, 2);
            List<UUID> household = guests("H" + round, 4);
            UUID householdId = UUID.fromString(com.weddingflow.support.WeddingApi.rows(
                    "SELECT household_id::text AS h FROM guest.guest WHERE id = ?", household.getFirst())
                    .getFirst().get("h"));
            long tablesBefore = count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding);

            List<Response> results = together(
                    () -> api.postJson(alice, path + "/tables/from-households",
                            Map.of("householdIds", List.of(householdId))),
                    () -> assign(bob, household.get(0), existing),
                    () -> assign(bob, household.get(1), existing),
                    () -> assign(alice, household.get(2), existing));

            Response group = results.getFirst();
            assertThat(group.status()).as(String.valueOf(group.body())).isIn(200, 409);
            if (group.status() == 409) {
                assertThat(group.problem()).isIn("guest-already-seated", "no-guests-to-seat");
                assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding))
                        .isEqualTo(tablesBefore);
            }
            for (Response single : results.subList(1, results.size())) {
                assertThat(single.status()).isIn(201, 409);
            }
            for (UUID g : household) {
                assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", g))
                        .isLessThanOrEqualTo(1);
            }
            assertThat(seated(existing)).isLessThanOrEqualTo(2);
            assertNoTableOverfull();
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /** CONC §4b: tables created at once (single and inventory) never share a number. */
    @Test
    void tablesCreatedAtOnceGetDistinctNumbers(CapturedOutput output) throws Exception {
        List<Callable<Response>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            User user = i % 2 == 0 ? alice : bob;
            calls.add(() -> api.postJson(user, path + "/tables", Map.of("capacity", 8)));
        }
        calls.add(() -> api.postJson(alice, path + "/tables/bulk-create",
                Map.of("rows", List.of(Map.of("count", 5, "capacity", 10)))));
        calls.add(() -> api.postJson(bob, path + "/tables/renumber", Map.of()));

        List<Response> results = together(calls);

        assertThat(results).extracting(Response::status).containsOnly(200, 201);
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isEqualTo(13);
        assertThat(count("SELECT count(DISTINCT number) FROM seating.seating_table WHERE wedding_id = ?", wedding))
                .isEqualTo(13);
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    private Response fromTag(User user, UUID tag) throws Exception {
        return api.postJson(user, path + "/tables/from-tag", Map.of("tagId", tag));
    }

    private void assertNoTableOverfull() throws Exception {
        assertThat(count("""
                SELECT count(*) FROM seating.seating_table t
                 WHERE t.wedding_id = ? AND t.capacity < (SELECT count(*) FILTER (WHERE a.takes_seat)
                                                            FROM seating.seat_assignment a WHERE a.table_id = t.id)
                """, wedding)).isZero();
    }

    // ---- helpers --------------------------------------------------------------------------------

    private UUID table(String name, int capacity) throws Exception {
        Response created = api.postJson(alice, path + "/tables", Map.of("name", name, "capacity", capacity));
        assertThat(created.status()).isEqualTo(201);
        return created.id();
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

    private Response assign(User user, UUID guest, UUID table) throws Exception {
        return api.postJson(user, path + "/assignments", Map.of("guestId", guest, "tableId", table));
    }

    private Response move(User user, UUID guest, UUID to, UUID from) throws Exception {
        return api.perform(user, api.unsafe(MockMvcRequestBuilders.put(path + "/assignments/" + guest)
                .contentType("application/json")
                .content(api.write(Map.of("tableId", to, "fromTableId", from)))));
    }

    private static long seated(UUID table) throws Exception {
        return count("SELECT count(*) FILTER (WHERE takes_seat) FROM seating.seat_assignment WHERE table_id = ?",
                table);
    }

    @SafeVarargs
    private List<Response> together(Callable<Response>... calls) throws Exception {
        return together(List.of(calls));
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
