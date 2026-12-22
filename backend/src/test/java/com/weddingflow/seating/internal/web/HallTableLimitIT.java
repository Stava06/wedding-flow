package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static org.assertj.core.api.Assertions.assertThat;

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

import com.weddingflow.seating.internal.ai.FakeSeatingAdvisor;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-118 (PRD SEAT-33; API.md §B9; CONCURRENCY §4b): the hall's table limit. Set and cleared in
 * the venue setup; enforced on a single table, the inventory, group tables (all or nothing), the
 * undo's restore and the AI draft; never lowered below the plan's table count; per wedding; and
 * exact when two creates race for the last table.
 */
@ExtendWith(OutputCaptureExtension.class)
class HallTableLimitIT extends AbstractPostgresIT {

    private static final int ROUNDS = 10;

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
    User bob;
    User viewer;
    UUID wedding;
    String path;
    long version;

    @BeforeEach
    void setUp() throws Exception {
        advisor.reset();
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        bob = api.signIn("bob");
        viewer = api.signIn("vera");
        wedding = api.createWedding(alice).id();
        addMember(wedding, bob, "EDITOR");
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding + "/seating";
        version = 0;
    }

    @AfterEach
    void tearDown() {
        advisor.reset();
    }

    @Test
    void theLimitIsOptionalVersionedAndCanBeCleared() throws Exception {
        assertThat(api.get(viewer, path).body().get("maxTables").isNull()).isTrue();

        Response set = setLimit(3);
        assertThat(set.status()).as(set.body().toString()).isEqualTo(200);
        assertThat(set.body().get("maxTables").asInt()).isEqualTo(3);
        assertThat(set.body().get("defaultTableCapacity").asInt()).isEqualTo(10);   // untouched
        assertThat(api.get(viewer, path).body().get("maxTables").asInt()).isEqualTo(3);

        // Changing only the default size keeps the limit.
        Response size = api.patchJson(alice, path, Map.of("defaultTableCapacity", 8, "version", version));
        version = size.version();
        assertThat(size.body().get("maxTables").asInt()).isEqualTo(3);

        Response cleared = setLimit(null);
        assertThat(cleared.status()).isEqualTo(200);
        assertThat(cleared.body().get("maxTables").isNull()).isTrue();
        assertThat(api.get(viewer, path).body().get("maxTables").isNull()).isTrue();

        assertThat(patch(alice, 0, version).fieldErrors()).containsEntry("/maxTables", "OUT_OF_RANGE");
        assertThat(patch(alice, 151, version).fieldErrors()).containsEntry("/maxTables", "OUT_OF_RANGE");
        assertThat(patch(alice, 5, version - 1).problem()).isEqualTo("stale-version");
        assertThat(patch(viewer, 5, version).problem()).isEqualTo("forbidden");
        // With no limit, today's behaviour: the plan cap of 150 (SEAT-11).
        assertThat(createTables(5).status()).isEqualTo(200);
    }

    @Test
    void aTableOverTheLimitIsRefusedWithAConflict() throws Exception {
        assertThat(setLimit(2).status()).isEqualTo(200);
        assertThat(api.postJson(alice, path + "/tables", Map.of("capacity", 8)).status()).isEqualTo(201);
        assertThat(api.postJson(alice, path + "/tables", Map.of("capacity", 8)).status()).isEqualTo(201);

        Response refused = api.postJson(alice, path + "/tables", Map.of("capacity", 8));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.problem()).isEqualTo("hall-table-limit-reached");
        assertThat(refused.body().get("maxTables").asInt()).isEqualTo(2);
        assertThat(refused.body().get("tables").asInt()).isEqualTo(2);
        assertThat(refused.body().get("requested").asInt()).isEqualTo(1);
        assertThat(createTables(1).problem()).isEqualTo("hall-table-limit-reached");
        assertThat(tables()).isEqualTo(2);

        // Raising it makes room again; clearing it restores the plan cap.
        assertThat(setLimit(4).status()).isEqualTo(200);
        assertThat(createTables(2).status()).isEqualTo(200);
        assertThat(createTables(1).problem()).isEqualTo("hall-table-limit-reached");
        assertThat(setLimit(null).status()).isEqualTo(200);
        assertThat(createTables(1).status()).isEqualTo(200);
        assertThat(tables()).isEqualTo(5);
    }

    @Test
    void groupTablesOverTheLimitCreateNothing() throws Exception {
        api.patchJson(alice, path, Map.of("defaultTableCapacity", 4, "version", version));
        version++;
        assertThat(setLimit(3).status()).isEqualTo(200);
        assertThat(api.postJson(alice, path + "/tables", Map.of("capacity", 4)).status()).isEqualTo(201);
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "School")).id();
        List<UUID> households = new ArrayList<>();
        for (String name : List.of("Avrahami", "Barzilai", "Carmeli")) {           // 3 of 3: one table each
            List<UUID> members = household(name, 3, tag);
            attendance.attending(members);
            households.add(householdOf(members.getFirst()));
        }

        Response fromTag = api.postJson(alice, path + "/tables/from-tag", Map.of("tagId", tag));
        assertThat(fromTag.problem()).isEqualTo("hall-table-limit-reached");
        assertThat(fromTag.body().get("requested").asInt()).isEqualTo(3);
        Response fromHouseholds = api.postJson(alice, path + "/tables/from-households",
                Map.of("householdIds", households));
        assertThat(fromHouseholds.problem()).isEqualTo("hall-table-limit-reached");
        assertThat(tables()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isZero();

        // Two households still fit the two tables left.
        Response two = api.postJson(alice, path + "/tables/from-households",
                Map.of("householdIds", households.subList(0, 2)));
        assertThat(two.status()).as(two.body().toString()).isEqualTo(200);
        assertThat(tables()).isEqualTo(3);
    }

    @Test
    void theUndoRestoreRespectsTheLimit() throws Exception {
        assertThat(setLimit(1).status()).isEqualTo(200);
        assertThat(api.postJson(alice, path + "/tables", Map.of("capacity", 8)).status()).isEqualTo(201);
        Map<String, Object> gone = new HashMap<>(Map.of("id", UUID.randomUUID(), "number", 7, "capacity", 8,
                "shape", "ROUND", "posX", 0, "posY", 400, "rotation", 0, "coupleTable", false));
        gone.put("name", null);
        gone.put("groupTagId", null);
        gone.put("groupIndex", null);
        Response restore = api.postJson(alice, path + "/restore", Map.of("tables", List.of(gone)));
        assertThat(restore.problem()).as(String.valueOf(restore.body())).isEqualTo("hall-table-limit-reached");
        assertThat(tables()).isEqualTo(1);
    }

    @Test
    void theLimitCanNotBeLoweredBelowTheTableCount() throws Exception {
        assertThat(createTables(3).status()).isEqualTo(200);

        Response refused = setLimit(2);
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.problem()).isEqualTo("hall-table-limit-below-tables");
        assertThat(refused.body().get("maxTables").asInt()).isEqualTo(2);
        assertThat(refused.body().get("tables").asInt()).isEqualTo(3);
        JsonNode plan = api.get(viewer, path).body();
        assertThat(plan.get("maxTables").isNull()).isTrue();
        assertThat(plan.get("planVersion").asLong()).isEqualTo(version);          // nothing changed

        assertThat(setLimit(3).status()).isEqualTo(200);                            // exactly the count is fine
    }

    @Test
    void theAiDraftNeverAddsMoreTablesThanTheHallHoldsAndSaysWhy() throws Exception {
        api.patchJson(alice, path, Map.of("defaultTableCapacity", 4, "version", version));
        version++;
        assertThat(setLimit(2).status()).isEqualTo(200);
        List<UUID> everyone = new ArrayList<>();
        for (String name : List.of("A", "B", "C")) {                                // 3 households of 4
            List<UUID> members = household(name, 4, null);
            attendance.attending(members);
            everyone.addAll(members);
        }

        UUID id = api.postJson(alice, path + "/suggestions", Map.of("mode", "START_OVER")).id();
        JsonNode draft = await(id);   // the fake AI proposes nothing: the checker's greedy pass adds tables

        assertThat(draft.get("status").asString()).as(draft.toString()).isEqualTo("READY");
        assertThat(draft.get("addedTables")).hasSize(2);
        assertThat(draft.get("unplaced")).hasSize(4);
        assertThat(draft.get("unplaced")).extracting(u -> u.get("reason").asString()).containsOnly("HALL_FULL");
        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(tables()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isEqualTo(8);

        // Without the limit, the same plan gets its third table.
        assertThat(setLimit(null).status()).isEqualTo(200);
        UUID again = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
        JsonNode open = await(again);
        assertThat(open.get("addedTables")).hasSize(1);
        assertThat(open.get("unplaced")).isEmpty();
    }

    @Test
    void theLimitBelongsToOneWedding() throws Exception {
        User carol = api.signIn("carol");
        UUID other = api.createWedding(carol).id();
        String otherPath = "/api/v1/weddings/" + other + "/seating";
        assertThat(setLimit(1).status()).isEqualTo(200);

        // Another wedding's member can neither read nor change this limit ...
        Response foreign = api.patchJson(carol, path, limitBody(5, version));
        assertThat(foreign.status()).isIn(403, 404);
        assertThat(api.get(carol, path).status()).isIn(403, 404);
        assertThat(api.get(viewer, path).body().get("maxTables").asInt()).isEqualTo(1);
        // ... and it doesn't limit their wedding.
        for (int i = 0; i < 3; i++) {
            assertThat(api.postJson(carol, otherPath + "/tables", Map.of("capacity", 8)).status()).isEqualTo(201);
        }
        assertThat(api.get(carol, otherPath).body().get("maxTables").isNull()).isTrue();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", other)).isZero();
    }

    /** CONC §4b: at one table below the limit, two creates at once: exactly one wins, every round. */
    @Test
    void twoCreatesRacingForTheLastTableLetExactlyOneIn(CapturedOutput output) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            assertThat(setLimit(2).status()).isEqualTo(200);
            for (int round = 0; round < ROUNDS; round++) {
                update("DELETE FROM seating.seating_table WHERE wedding_id = ?", wedding);
                assertThat(api.postJson(alice, path + "/tables", Map.of("capacity", 8)).status()).isEqualTo(201);
                List<Response> results = race(pool,
                        () -> api.postJson(alice, path + "/tables", Map.of("capacity", 8)),
                        () -> api.postJson(bob, path + "/tables/bulk-create",
                                Map.of("rows", List.of(Map.of("count", 1, "capacity", 6)))));
                assertThat(results.stream().filter(r -> r.status() < 300).count()).isEqualTo(1);
                assertThat(results.stream().filter(r -> r.status() >= 300).map(Response::problem).toList())
                        .containsExactly("hall-table-limit-reached");
                assertThat(tables()).isEqualTo(2);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /** CONC §4b: lowering the limit racing a create never leaves more tables than the limit. */
    @Test
    void loweringTheLimitRacingACreateNeverLeavesMoreTablesThanTheLimit(CapturedOutput output) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                update("DELETE FROM seating.seating_table WHERE wedding_id = ?", wedding);
                assertThat(setLimit(3).status()).isEqualTo(200);
                assertThat(api.postJson(alice, path + "/tables", Map.of("capacity", 8)).status()).isEqualTo(201);
                long current = version;
                List<Response> results = race(pool,
                        () -> api.postJson(alice, path + "/tables", Map.of("capacity", 8)),
                        () -> patch(bob, 1, current));
                Response create = results.get(0);
                Response lower = results.get(1);
                if (create.status() == 201) {
                    assertThat(lower.problem()).isIn("hall-table-limit-below-tables", "stale-version");
                    assertThat(tables()).isEqualTo(2);
                } else {
                    assertThat(create.problem()).isEqualTo("hall-table-limit-reached");
                    assertThat(lower.status()).isEqualTo(200);
                    assertThat(tables()).isEqualTo(1);
                }
                version = api.get(alice, path).body().get("planVersion").asLong();
                long limit = api.get(alice, path).body().get("maxTables").asLong();
                assertThat(tables()).isLessThanOrEqualTo(limit);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    // ---- helpers --------------------------------------------------------------------------------

    private Response setLimit(Integer limit) throws Exception {
        Response r = patch(alice, limit, version);
        if (r.status() == 200) {
            version = r.version();
        }
        return r;
    }

    private Response patch(User user, Integer limit, long expected) throws Exception {
        return api.patchJson(user, path, limitBody(limit, expected));
    }

    private static Map<String, Object> limitBody(Integer limit, long expected) {
        Map<String, Object> body = new HashMap<>();
        body.put("maxTables", limit);
        body.put("version", expected);
        return body;
    }

    private Response createTables(int count) throws Exception {
        return api.postJson(alice, path + "/tables/bulk-create",
                Map.of("rows", List.of(Map.of("count", count, "capacity", 8))));
    }

    private long tables() throws Exception {
        return count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding);
    }

    private static void update(String sql, Object... params) throws Exception {
        WeddingApi.update(sql, params);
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

    private UUID householdOf(UUID guest) throws Exception {
        return UUID.fromString(WeddingApi.rows("SELECT household_id::text AS h FROM guest.guest WHERE id = ?", guest)
                .getFirst().get("h"));
    }

    private List<Response> race(ExecutorService pool, Callable<Response> first, Callable<Response> second)
            throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        List<Future<Response>> futures = new ArrayList<>();
        for (Callable<Response> call : List.of(first, second)) {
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
