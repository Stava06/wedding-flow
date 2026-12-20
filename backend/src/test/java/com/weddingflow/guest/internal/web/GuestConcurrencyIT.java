package com.weddingflow.guest.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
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

import io.micrometer.core.instrument.MeterRegistry;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Concurrency of slice 7.3 (CONCURRENCY §0.2, §7, §10; LLD §6.6). Where two requests must
 * overlap, a superuser connection holds the contended row lock until the requests are seen
 * waiting on it in {@code pg_stat_activity}, as in {@code WeddingConcurrencyIT}.
 */
@ExtendWith(OutputCaptureExtension.class)
class GuestConcurrencyIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    MeterRegistry meters;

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
        path = "/api/v1/weddings/" + wedding;
        pool = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    /** GST-4: two creations at 199 tags both wait on L1; the second counts 200 and is refused. */
    @Test
    void theTagCapHoldsUnderConcurrentCreation() throws Exception {
        update("INSERT INTO guest.tag (wedding_id, name) SELECT ?, 'tag ' || g FROM generate_series(1, 199) AS g",
                wedding);

        List<Response> results = whileRowIsHeld("wedding.wedding", wedding, "FOR NO KEY UPDATE", holder -> {
                },
                () -> api.postJson(alice, path + "/tags", Map.of("name", "first")),
                () -> api.postJson(bob, path + "/tags", Map.of("name", "second")));

        assertThat(results.get(0).status()).isEqualTo(201);
        assertThat(results.get(1).status()).isEqualTo(400);
        assertThat(results.get(1).fieldErrors()).containsExactly(Map.entry("", "LIMIT_REACHED"));
        assertThat(count("SELECT count(*) FROM guest.tag WHERE wedding_id = ?", wedding)).isEqualTo(200);
    }

    /**
     * CONCURRENCY §7: deleteGuest reads the household unlocked, then waits for L3. The guest moves
     * to another household meanwhile; the re-checked L4 matches 0 rows, ConcurrentMoveDetected
     * re-runs the transaction, which finds the new household and deletes the guest there.
     */
    @Test
    void deleteGuestRetriesWhenTheGuestMovesWhileItWaits() throws Exception {
        UUID from = household("Levis");
        UUID to = household("Cohens");
        UUID guest = guest(from, "Dana");

        List<Response> results = whileRowIsHeld("guest.household", from, "FOR UPDATE", holder -> {
            try (PreparedStatement move = holder.prepareStatement(
                    "UPDATE guest.guest SET household_id = ?, version = version + 1 WHERE id = ?")) {
                move.setObject(1, to);
                move.setObject(2, guest);
                assertThat(move.executeUpdate()).isEqualTo(1);
            }
        }, () -> api.delete(alice, path + "/guests/" + guest));

        assertThat(results.getFirst().status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE id = ?", guest)).isZero();
        assertThat(rows("SELECT details->'ids'->>'householdId' AS h FROM audit.audit_entry "
                + "WHERE wedding_id = ? AND action = 'GUEST_DELETED'", wedding))
                .containsExactly(Map.of("h", to.toString()));
    }

    /**
     * GST-9: a guest created in a household that is being deleted waits on the household's lock
     * (L3, D-78) and then finds no household: 404; no guest is left without a household.
     */
    @Test
    void aGuestCantBeAddedToAHouseholdBeingDeleted() throws Exception {
        UUID id = household("Levis");
        guest(id, "Dana");

        List<Response> results = whileRowIsHeld("guest.household", id, "FOR UPDATE", holder -> {
                },
                () -> api.delete(alice, path + "/households/" + id),
                () -> api.postJson(bob, path + "/guests", Map.of("householdId", id, "firstName", "Late")));

        assertThat(results.get(0).status()).isEqualTo(204);
        assertThat(results.get(1).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isZero();
    }

    /**
     * D-78 (#39 review): an erasure of the last member and an add to the same household serialize
     * on L3. Erasure first: the household is anonymized and its link revoked, and the add then
     * finds it anonymized (409 {@code ANONYMIZED}).
     */
    @Test
    void anAddQueuedBehindTheLastErasureIsRefused() throws Exception {
        UUID id = household("Levis");
        UUID last = guest(id, "Dana");

        List<Response> results = whileRowIsHeld("guest.household", id, "FOR UPDATE", holder -> {
                },
                () -> api.postJson(alice, path + "/guests/" + last + "/erasure", Map.of()),
                () -> api.postJson(bob, path + "/guests", Map.of("householdId", id, "firstName", "Late")));

        assertThat(results.get(0).status()).isEqualTo(200);
        assertThat(results.get(1).status()).isEqualTo(409);
        assertThat(results.get(1).code()).isEqualTo("ANONYMIZED");
        assertThat(count("SELECT count(*) FROM guest.household WHERE id = ? AND anonymized_at IS NOT NULL", id))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE household_id = ?", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE household_id = ? AND token_hash IS NULL",
                id)).isEqualTo(1);
    }

    /**
     * D-78 (#39 review): add first. The erasure waits for it, then counts the new member, so the
     * household stays as it is and its link keeps working.
     */
    @Test
    void anErasureQueuedBehindAnAddLeavesTheHouseholdOpen() throws Exception {
        UUID id = household("Levis");
        UUID last = guest(id, "Dana");

        List<Response> results = whileRowIsHeld("guest.household", id, "FOR UPDATE", holder -> {
                },
                () -> api.postJson(bob, path + "/guests", Map.of("householdId", id, "firstName", "Early")),
                () -> api.postJson(alice, path + "/guests/" + last + "/erasure", Map.of()));

        assertThat(results.get(0).status()).isEqualTo(201);
        assertThat(results.get(1).status()).isEqualTo(200);
        assertThat(results.get(1).body().get("anonymized").asBoolean()).isTrue();
        assertThat(count("SELECT count(*) FROM guest.household WHERE id = ? AND anonymized_at IS NULL", id))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE household_id = ? AND token_hash IS NOT NULL "
                + "AND anonymized_at IS NULL AND revoked_at IS NULL", id)).isEqualTo(1);
    }

    /** D-27: two moves of the same guest from the same version: one wins, the other is stale; no deadlock. */
    @Test
    void concurrentMovesOfOneGuestLetOneWin(CapturedOutput output) throws Exception {
        UUID from = household("Levis");
        UUID a = household("Cohens");
        UUID b = household("Abadis");
        UUID guest = guest(from, "Dana");

        List<Response> results = together(
                () -> api.postJson(alice, path + "/guests/move", Map.of("targetHouseholdId", a, "guests",
                        List.of(Map.of("id", guest, "version", 0, "fromHouseholdId", from)))),
                () -> api.postJson(bob, path + "/guests/move", Map.of("targetHouseholdId", b, "guests",
                        List.of(Map.of("id", guest, "version", 0, "fromHouseholdId", from)))));

        assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(200, 409);
        assertThat(results.stream().filter(r -> r.status() == 409).findFirst().orElseThrow().problem())
                .isEqualTo("stale-version");
        assertThat(count("SELECT count(*) FROM guest.guest WHERE id = ? AND version = 1", guest)).isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /**
     * D-80 retry (#44 review): the deletion reads the household unlocked while another member is
     * still live, so it pre-locks no invitation, then waits for L3. Meanwhile that member is erased,
     * so under L3 the household qualifies without its L2: ConcurrentMoveDetected, exactly one
     * retry, which pre-locks the invitation and anonymizes the household and revokes its link.
     */
    @Test
    void aDeletionRetriesWhenItsHouseholdQualifiesOnlyUnderL3(CapturedOutput output) throws Exception {
        UUID id = household("Levis");
        UUID dana = guest(id, "Dana");
        UUID ori = guest(id, "Ori");
        UUID noa = guest(id, "Noa");
        assertThat(api.postJson(alice, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);
        double retriesBefore = concurrentMoveRetries();

        List<Response> results = whileRowIsHeld("guest.household", id, "FOR UPDATE", holder -> {
            try (PreparedStatement erase = holder.prepareStatement(
                    "UPDATE guest.guest SET anonymized_at = now() WHERE id = ?")) {
                erase.setObject(1, noa);
                assertThat(erase.executeUpdate()).isEqualTo(1);
            }
        }, () -> api.delete(alice, path + "/guests/" + ori));

        assertThat(results.getFirst().status()).isEqualTo(204);
        assertThat(concurrentMoveRetries() - retriesBefore).as("one concurrent-move retry").isEqualTo(1.0);
        assertThat(count("SELECT count(*) FROM guest.household WHERE id = ? AND anonymized_at IS NOT NULL", id))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE household_id = ? AND token_hash IS NULL "
                + "AND anonymized_at IS NOT NULL", id)).isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /**
     * D-83 (#44 review): a deletion and a move out of the same household serialize on its L3, so
     * the move can't commit after the deletion's re-check unseen. The deletion runs first and
     * leaves Ori live; the move then takes Ori out, leaving only the erased member, and anonymizes
     * the household and revokes its link.
     */
    @Test
    void aMoveOutQueuedBehindADeletionAnonymizesTheHousehold(CapturedOutput output) throws Exception {
        UUID id = household("Levis");
        UUID to = household("Cohens");
        UUID dana = guest(id, "Dana");
        UUID ori = guest(id, "Ori");
        UUID noa = guest(id, "Noa");
        assertThat(api.postJson(alice, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);

        List<Response> results = whileRowIsHeld("guest.household", id, "FOR UPDATE", holder -> {
                },
                () -> api.delete(alice, path + "/guests/" + noa),
                () -> api.postJson(bob, path + "/guests/move", Map.of("targetHouseholdId", to, "guests",
                        List.of(Map.of("id", ori, "version", 0, "fromHouseholdId", id)))));

        assertThat(results.get(0).status()).isEqualTo(204);
        assertThat(results.get(1).status()).as(String.valueOf(results.get(1).body())).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM guest.household WHERE id = ? AND anonymized_at IS NOT NULL", id))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE household_id = ? AND token_hash IS NULL "
                + "AND anonymized_at IS NOT NULL", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM guest.household WHERE id = ? AND anonymized_at IS NULL", to))
                .isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /**
     * D-83, the mirror of the case above (#46 review): the move takes the household's L3 first and
     * waits at L4 (Ori's row is held). The deletion of Noa reads the household unlocked while Ori is
     * still live, so it pre-locks no invitation, and queues on L3 behind the move. Once the move
     * commits, only the erased member is left after the deletion: under L3 the household qualifies
     * without its L2, so ConcurrentMoveDetected, exactly one retry, then anonymized and revoked.
     */
    @Test
    void aDeletionQueuedBehindAMoveOutRetriesAndAnonymizesTheHousehold(CapturedOutput output) throws Exception {
        UUID id = household("Levis");
        UUID to = household("Cohens");
        UUID dana = guest(id, "Dana");
        UUID ori = guest(id, "Ori");
        UUID noa = guest(id, "Noa");
        assertThat(api.postJson(alice, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);
        double retriesBefore = concurrentMoveRetries();

        List<Response> results = whileRowIsHeld("guest.guest", ori, "FOR UPDATE", holder -> {
                },
                () -> api.postJson(bob, path + "/guests/move", Map.of("targetHouseholdId", to, "guests",
                        List.of(Map.of("id", ori, "version", 0, "fromHouseholdId", id)))),
                () -> api.delete(alice, path + "/guests/" + noa));

        assertThat(results.get(0).status()).as(String.valueOf(results.get(0).body())).isEqualTo(200);
        assertThat(results.get(1).status()).isEqualTo(204);
        assertThat(concurrentMoveRetries() - retriesBefore).as("one concurrent-move retry").isEqualTo(1.0);
        assertThat(count("SELECT count(*) FROM guest.household WHERE id = ? AND anonymized_at IS NOT NULL", id))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE household_id = ? AND token_hash IS NULL "
                + "AND anonymized_at IS NOT NULL", id)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM guest.household WHERE id = ? AND anonymized_at IS NULL", to))
                .isEqualTo(1);
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    private double concurrentMoveRetries() {
        return meters.counter("db.retries", "cause", "concurrent-move", "sqlstate", "none").count();
    }

    /**
     * WED-6 (LLD §4.2, §6.7): the wedding deletion takes invitation's L2 first (listener order 1),
     * then guest's L3 and L4 immediately (order 2), and only then runs the end-phase deletes. While
     * it waits for a guest row (L4), it must hold the invitations' row locks (RowShareLock on the
     * table) and the households', but must not have deleted any invitation yet (no
     * RowExclusiveLock): in slice 7.5 that end-phase delete also takes L5.
     */
    @Test
    void weddingDeletionLocksGuestRowsBeforeTheEndPhase() throws Exception {
        UUID id = household("Levis");
        UUID guest = guest(id, "Dana");
        List<List<String>> seen = new ArrayList<>();

        List<Response> results = whileRowIsHeld("guest.guest", guest, "FOR UPDATE", holder -> {
            seen.add(tableLocks("invitation.invitation"));
            seen.add(tableLocks("guest.household"));
        }, () -> api.postJson(alice, path + "/deletion", Map.of("confirmName", "Dana & Noa")));

        assertThat(results.getFirst().status()).isEqualTo(204);
        assertThat(seen.get(0)).as("invitation: L2 held, nothing deleted yet").contains("RowShareLock")
                .doesNotContain("RowExclusiveLock");
        assertThat(seen.get(1)).as("guest: L3 held before L4").contains("RowShareLock");
        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isZero();
    }

    /** Table-level locks granted to the waiting app transaction on {@code table}. */
    private static List<String> tableLocks(String table) throws Exception {
        return rows("""
                SELECT l.mode FROM pg_catalog.pg_locks l
                  JOIN pg_catalog.pg_stat_activity a ON a.pid = l.pid
                 WHERE a.application_name = 'wf-app' AND a.wait_event_type = 'Lock'
                   AND l.locktype = 'relation' AND l.relation = ?::regclass AND l.granted
                """, table).stream().map(r -> r.get("mode")).toList();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private UUID household(String name) throws Exception {
        Response created = api.postJson(alice, path + "/households", Map.of("displayName", name));
        assertThat(created.status()).isEqualTo(201);
        return created.id();
    }

    private UUID guest(UUID household, String name) throws Exception {
        Response created = api.postJson(alice, path + "/guests", Map.of("householdId", household, "firstName", name));
        assertThat(created.status()).isEqualTo(201);
        return created.id();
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

    @FunctionalInterface
    private interface HolderStep {
        void run(Connection holder) throws Exception;
    }

    /**
     * Locks one row of {@code table} as the superuser and submits the calls one at a time, each
     * once the previous one is seen waiting on a row lock of that table (so they queue in the
     * given order), then runs {@code beforeRelease} in the holder's transaction and commits. All
     * within wf_app's 5 s {@code lock_timeout} (see {@code WeddingConcurrencyIT}).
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
                awaitWaiters(table, futures.size(), deadline);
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

    private static void awaitWaiters(String table, int waiters, Instant deadline) throws Exception {
        while (count("""
                SELECT count(DISTINCT a.pid)
                  FROM pg_catalog.pg_stat_activity a
                  JOIN pg_catalog.pg_locks l ON l.pid = a.pid
                 WHERE a.application_name = 'wf-app'
                   AND a.wait_event_type = 'Lock'
                   AND ((l.locktype = 'tuple' AND l.relation = ?::regclass) OR l.locktype = 'transactionid')
                """, table) < waiters) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("requests not waiting on " + table + ": " + rows("""
                        SELECT a.pid::text AS pid, a.state, a.wait_event_type, a.wait_event, left(a.query, 120) AS q
                          FROM pg_catalog.pg_stat_activity a WHERE a.application_name = 'wf-app'"""));
            }
            Thread.sleep(20);
        }
    }
}
