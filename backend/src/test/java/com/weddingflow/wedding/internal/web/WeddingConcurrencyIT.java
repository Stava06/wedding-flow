package com.weddingflow.wedding.internal.web;

import static com.weddingflow.wedding.internal.web.WeddingApi.addMember;
import static com.weddingflow.wedding.internal.web.WeddingApi.count;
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

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.wedding.internal.web.WeddingApi.Response;
import com.weddingflow.wedding.internal.web.WeddingApi.User;

/**
 * Concurrency of slice 7.2 (CONCURRENCY §0.2 lock order incl. L1a, §10 versions, §12 last owner,
 * §15.1; D-29). Where two requests must overlap, the test holds the wedding's L1 row lock from a
 * superuser connection until both are seen waiting on it in {@code pg_stat_activity}, then
 * releases it: the overlap is guaranteed, not left to timing.
 */
@ExtendWith(OutputCaptureExtension.class)
class WeddingConcurrencyIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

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
        addMember(wedding, bob, "OWNER");
        path = "/api/v1/weddings/" + wedding;
        pool = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    /**
     * CONC §12 test: two owners demote each other at once. The first wins; the second is
     * re-checked under L1, is no longer an OWNER, and gets 403 ROLE. Exactly one OWNER is left.
     */
    @Test
    void twoOwnersDemotingEachOtherLeaveExactlyOneOwner() throws Exception {
        List<Response> results = whileL1IsHeld(
                () -> api.patchJson(alice, path + "/members/" + bob.id(), Map.of("role", "EDITOR", "version", 0)),
                () -> api.patchJson(bob, path + "/members/" + alice.id(), Map.of("role", "EDITOR", "version", 0)));

        assertThat(results).extracting(Response::status).containsExactly(200, 403);
        assertThat(results.get(1).code()).isEqualTo("ROLE");
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND role = 'OWNER'",
                wedding)).isEqualTo(1);
    }

    /** CONC §12 test: two owners demote themselves at once → one succeeds, one gets last-owner. */
    @Test
    void twoOwnersDemotingThemselvesLeaveExactlyOneOwner() throws Exception {
        List<Response> results = whileL1IsHeld(
                () -> api.patchJson(alice, path + "/members/" + alice.id(), Map.of("role", "EDITOR", "version", 0)),
                () -> api.patchJson(bob, path + "/members/" + bob.id(), Map.of("role", "EDITOR", "version", 0)));

        assertThat(results).extracting(Response::status).containsExactly(200, 409);
        assertThat(results.get(1).problem()).isEqualTo("last-owner");
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND role = 'OWNER'",
                wedding)).isEqualTo(1);
    }

    /** CONC §12: two owners leaving at once can't leave a planning wedding without an owner. */
    @Test
    void twoOwnersLeavingAtOnceLeaveOneOwner() throws Exception {
        List<Response> results = whileL1IsHeld(
                () -> api.delete(alice, path + "/members/" + alice.id()),
                () -> api.delete(bob, path + "/members/" + bob.id()));
        assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(204, 409);
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND role = 'OWNER'",
                wedding)).isEqualTo(1);
    }

    /**
     * CONC §12, D-47: on a read-only wedding only the last OWNER removing <em>themselves</em> is
     * exempt. Two OWNERs removing each other at once: the first wins; the second is re-checked under
     * L1, is no longer a member, and gets 404. One OWNER is left.
     */
    @Test
    void twoOwnersRemovingEachOtherFromAnArchivedWeddingLeaveOneOwner() throws Exception {
        WeddingApi.forceStatus(wedding, "ARCHIVED");
        List<Response> results = whileL1IsHeld(
                () -> api.delete(alice, path + "/members/" + bob.id()),
                () -> api.delete(bob, path + "/members/" + alice.id()));

        assertThat(results).extracting(Response::status).containsExactly(204, 404);
        assertThat(results.get(1).problem()).isEqualTo("not-found");
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND role = 'OWNER'",
                wedding)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND user_id = ?",
                wedding, alice.id())).isEqualTo(1);
    }

    /**
     * An OWNER demoted while their own request waits on L1 has lost the right by the time it runs:
     * the re-check under L1 refuses it with 403 ROLE, so the third OWNER keeps the role.
     */
    @Test
    void aJustDemotedOwnerCannotDemoteAnotherOwner() throws Exception {
        User carol = api.signIn("carol");
        addMember(wedding, carol, "OWNER");
        List<Response> results = whileL1IsHeld(
                () -> api.patchJson(alice, path + "/members/" + bob.id(), Map.of("role", "EDITOR", "version", 0)),
                () -> api.patchJson(bob, path + "/members/" + carol.id(), Map.of("role", "EDITOR", "version", 0)));

        assertThat(results).extracting(Response::status).containsExactly(200, 403);
        assertThat(results.get(1).code()).isEqualTo("ROLE");
        assertThat(results.get(1).text("requiredRole")).isEqualTo("OWNER");
        assertThat(WeddingApi.rows("SELECT user_id::text AS u, role FROM wedding.wedding_member WHERE wedding_id = ?",
                wedding)).containsExactlyInAnyOrder(
                        Map.of("u", alice.id().toString(), "role", "OWNER"),
                        Map.of("u", bob.id().toString(), "role", "EDITOR"),
                        Map.of("u", carol.id().toString(), "role", "OWNER"));
    }

    /** The same stale check for removal: a just-demoted OWNER can't remove another member. */
    @Test
    void aJustDemotedOwnerCannotRemoveAnotherMember() throws Exception {
        User carol = api.signIn("carol");
        addMember(wedding, carol, "EDITOR");
        List<Response> results = whileL1IsHeld(
                () -> api.patchJson(alice, path + "/members/" + bob.id(), Map.of("role", "VIEWER", "version", 0)),
                () -> api.delete(bob, path + "/members/" + carol.id()));

        assertThat(results).extracting(Response::status).containsExactly(200, 403);
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND user_id = ?",
                wedding, carol.id())).isEqualTo(1);
    }

    /**
     * A meal option created while a cancellation holds L1: the guard passed on PLANNING, but the
     * status read under L1 is CANCELLED, so the create gets the read-only 409 and inserts nothing.
     */
    @Test
    void aMealOptionCreateRacingACancellationIsRefused() throws Exception {
        List<Response> results = whileL1IsHeld(holder -> {
            try (PreparedStatement cancel = holder.prepareStatement("""
                    UPDATE wedding.wedding SET status = 'CANCELLED', cancelled_at = now(), version = version + 1
                     WHERE id = ?""")) {
                cancel.setObject(1, wedding);
                cancel.executeUpdate();
            }
        }, () -> api.postJson(alice, path + "/meal-options", Map.of("name", "Fish")));

        assertThat(results.get(0).status()).isEqualTo(409);
        assertThat(results.get(0).problem()).isEqualTo("wedding-archived");
        assertThat(results.get(0).text("weddingStatus")).isEqualTo("CANCELLED");
        assertThat(count("SELECT count(*) FROM wedding.meal_option WHERE wedding_id = ?", wedding)).isZero();
    }

    /** WED-5: the 20-option cap is checked under L1, so two concurrent creates can't both pass at 19. */
    @Test
    void theMealOptionCapHoldsUnderConcurrency() throws Exception {
        for (int i = 0; i < 19; i++) {
            api.postJson(alice, path + "/meal-options", Map.of("name", "Dish " + i));
        }
        List<Response> results = whileL1IsHeld(
                () -> api.postJson(alice, path + "/meal-options", Map.of("name", "Last A")),
                () -> api.postJson(bob, path + "/meal-options", Map.of("name", "Last B")));
        assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(201, 400);
        assertThat(count("SELECT count(*) FROM wedding.meal_option WHERE wedding_id = ? AND retired_at IS NULL",
                wedding)).isEqualTo(20);
    }

    /** CONC §10: the same version sent twice at once → one 200, one 409 stale-version, never a lost update. */
    @Test
    void concurrentEditsWithTheSameVersionLoseNothing() throws Exception {
        List<Response> results = together(
                () -> api.patchJson(alice, path, Map.of("displayName", "Alice's", "version", 0)),
                () -> api.patchJson(bob, path, Map.of("venueName", "Bob's", "version", 0)));
        assertThat(results).extracting(Response::status).containsExactlyInAnyOrder(200, 409);
        assertThat(results.stream().filter(r -> r.status() == 409).findFirst().orElseThrow().problem())
                .isEqualTo("stale-version");
        assertThat(api.get(alice, path).version()).isEqualTo(1);
    }

    /** API.md §B2: a concurrent create to the same address → 409 invite-pending or a clean replace; one open invite. */
    @Test
    void concurrentInvitesToOneAddressLeaveOneOpenInvite() throws Exception {
        for (int round = 0; round < 3; round++) {
            String email = "race-" + round + "@example.test";
            List<Response> results = together(
                    () -> api.postJson(alice, path + "/member-invites", Map.of("email", email, "role", "EDITOR")),
                    () -> api.postJson(bob, path + "/member-invites", Map.of("email", email, "role", "OWNER")));
            for (Response r : results) {
                assertThat(r.status()).as(String.valueOf(r.body())).isIn(201, 409);
                if (r.status() == 409) {
                    assertThat(r.problem()).isEqualTo("invite-pending");
                }
            }
            assertThat(results).extracting(Response::status).contains(201);
            assertThat(count("""
                    SELECT count(*) FROM wedding.member_invite
                     WHERE wedding_id = ? AND email = ? AND accepted_at IS NULL AND revoked_at IS NULL
                    """, wedding, email)).isEqualTo(1);
        }
    }

    /**
     * CONC §0.2 / D-29 with L1a: cancellation (L1 → L1a → L8), revocation (L1a → L8) and invite
     * creation (L1a → L8) racing each other never deadlock or fail; afterwards the wedding is
     * cancelled and no invite into it can be accepted (§15.1 backstops).
     */
    @Test
    void cancellationRacingInviteChangesNeverDeadlocks(CapturedOutput output) throws Exception {
        List<UUID> invites = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            invites.add(api.postJson(alice, path + "/member-invites",
                    Map.of("email", "guest-" + i + "@example.test", "role", "EDITOR")).id());
        }
        List<Response> results = together(
                () -> api.postJson(alice, path + "/cancellation", Map.of("version", 0)),
                () -> api.delete(bob, path + "/member-invites/" + invites.get(3)),
                () -> api.delete(bob, path + "/member-invites/" + invites.get(0)),
                () -> api.postJson(bob, path + "/member-invites", Map.of("email", "late@example.test", "role", "OWNER")));

        assertThat(results.getFirst().status()).isEqualTo(200);
        for (Response r : results.subList(1, results.size())) {
            assertThat(r.status()).as(String.valueOf(r.body())).isIn(201, 204, 409);
            if (r.status() == 409) {
                assertThat(r.problem()).isEqualTo("wedding-archived");
            }
        }
        assertThat(api.get(alice, path).text("status")).isEqualTo("CANCELLED");
        for (UUID invite : invites) {
            assertThat(count("SELECT count(*) FROM wedding.member_invite WHERE id = ? AND revoked_at IS NULL", invite))
                    .as("invite %s", invite).isZero();
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    // ---- helpers ---------------------------------------------------------------------------------

    /** Runs the calls at once (a barrier), returning results in call order. */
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

    /** Work done on the L1 holder's connection, inside its transaction, before L1 is released. */
    @FunctionalInterface
    private interface HolderStep {
        void run(Connection holder) throws Exception;
    }

    @SafeVarargs
    private List<Response> whileL1IsHeld(Callable<Response>... calls) throws Exception {
        return whileL1IsHeld(holder -> {
        }, calls);
    }

    /**
     * Takes L1 ({@code FOR NO KEY UPDATE} on the wedding row) as the superuser and submits the calls
     * one at a time, each only once the previous one is seen waiting on that row. Postgres queues
     * row-lock waiters on the tuple lock in arrival order, so the calls get L1 in the order given:
     * the overlap and the order are both guaranteed. Then it runs {@code beforeRelease} in the
     * holder's transaction and commits, releasing L1.
     *
     * <p>Timing budget: wf_app's {@code lock_timeout} is 5 s and starts when the first call begins
     * waiting, so every call must be queued, and L1 released, within 5 s of that. The arrival
     * deadline is 4 s from the first submission, which leaves at least 1 s of margin; it fails
     * with a dump of the app sessions and their locks rather than letting a call hit 55P03 (503).
     */
    @SafeVarargs
    private List<Response> whileL1IsHeld(HolderStep beforeRelease, Callable<Response>... calls) throws Exception {
        try (Connection holder = PostgresTestContainer.connectAsSuperuser()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT 1 FROM wedding.wedding WHERE id = ? FOR NO KEY UPDATE")) {
                lock.setObject(1, wedding);
                lock.executeQuery().close();
            }
            List<Future<Response>> futures = new ArrayList<>();
            Instant deadline = Instant.now().plus(Duration.ofSeconds(4));   // < wf_app's lock_timeout (5 s)
            for (Callable<Response> call : calls) {
                futures.add(pool.submit(call));
                awaitWaitingOnTheWeddingRow(futures.size(), deadline);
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

    private static void awaitWaitingOnTheWeddingRow(int waiters, Instant deadline) throws Exception {
        while (sessionsWaitingOnTheWeddingRow() < waiters) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("requests not waiting on L1: " + WeddingApi.rows("""
                        SELECT a.pid::text AS pid, a.state, a.wait_event_type, a.wait_event,
                               string_agg(l.locktype || ':' || coalesce(l.relation::regclass::text, '-')
                                          || ':' || l.granted, ', ') AS locks,
                               left(a.query, 120) AS query
                          FROM pg_catalog.pg_stat_activity a
                          LEFT JOIN pg_catalog.pg_locks l ON l.pid = a.pid
                         WHERE a.application_name = 'wf-app'
                         GROUP BY a.pid, a.state, a.wait_event_type, a.wait_event, a.query"""));
            }
            Thread.sleep(20);
        }
    }

    /**
     * App sessions blocked behind a row lock on {@code wedding.wedding}. The first waiter holds the
     * tuple lock and waits on the holder's transaction id; later ones wait on the tuple lock itself.
     * Either way each has a tuple lock (granted or not) on that relation, which keeps sessions
     * waiting on unrelated locks out of the count.
     */
    private static long sessionsWaitingOnTheWeddingRow() throws Exception {
        return count("""
                SELECT count(DISTINCT a.pid)
                  FROM pg_catalog.pg_stat_activity a
                  JOIN pg_catalog.pg_locks l ON l.pid = a.pid
                 WHERE a.application_name = 'wf-app'
                   AND a.wait_event_type = 'Lock'
                   AND l.locktype = 'tuple'
                   AND l.relation = 'wedding.wedding'::regclass
                """);
    }
}
