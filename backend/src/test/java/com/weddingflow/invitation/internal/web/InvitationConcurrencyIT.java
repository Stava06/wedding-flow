package com.weddingflow.invitation.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Concurrency of slice 7.4 (CONCURRENCY §8, §16): the send's L0 → L2 → L8 protocol under
 * duplicates and overlapping requests, and regenerate waiting for a holder of the invitation's L2.
 */
@ExtendWith(OutputCaptureExtension.class)
class InvitationConcurrencyIT extends AbstractPostgresIT {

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
        addMember(wedding, bob, "EDITOR");
        path = "/api/v1/weddings/" + wedding;
        pool = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    /** CONC §8 (a): the same key twice at once → one set of email rows and identical responses. */
    @Test
    void theSameKeyTwiceAtOnceQueuesOneEmailPerHousehold(CapturedOutput output) throws Exception {
        List<UUID> ids = List.of(invitation("Levis"), invitation("Cohens"));
        Map<String, Object> body = Map.of("invitationIds", ids);

        List<Response> results = together(() -> send(alice, body, "same"), () -> send(alice, body, "same"));

        assertThat(results).extracting(Response::status).containsExactly(202, 202);
        assertThat(results.get(0).body()).isEqualTo(results.get(1).body());
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /**
     * CONC §8 (c): two keys with overlapping households at once serialize on L2 (ascending id, no
     * deadlock); the second sees SENDING and skips, so each household has exactly one pending email.
     */
    @Test
    void overlappingSendsQueueOneEmailPerHousehold(CapturedOutput output) throws Exception {
        UUID a = invitation("Levis");
        UUID b = invitation("Cohens");
        UUID c = invitation("Abadis");

        List<Response> results = together(
                () -> send(alice, Map.of("invitationIds", List.of(a, b)), "k-alice"),
                () -> send(bob, Map.of("invitationIds", List.of(c, b)), "k-bob"));

        assertThat(results).extracting(Response::status).containsExactly(202, 202);
        Set<String> queued = new HashSet<>();
        int skipped = 0;
        for (Response r : results) {
            for (JsonNode id : r.body().get("queued")) {
                assertThat(queued.add(id.asString())).as("queued once: " + id).isTrue();
            }
            for (JsonNode s : r.body().get("skipped")) {
                assertThat(s.get("reason").asString()).isEqualTo("ALREADY_SENDING");
                skipped++;
            }
        }
        assertThat(queued).containsExactlyInAnyOrder(a.toString(), b.toString(), c.toString());
        assertThat(skipped).isEqualTo(1);
        assertThat(rows("SELECT content_ref::text AS ref, count(*)::text AS n FROM notification.email_message "
                + "WHERE wedding_id = ? AND status = 'PENDING' GROUP BY content_ref", wedding))
                .hasSize(3).allSatisfy(r -> assertThat(r).containsEntry("n", "1"));
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    /**
     * CONC §16: regenerate is one UPDATE of the uniquely indexed token_hash, so it waits for a
     * transaction holding the invitation's L2 (an in-flight RSVP from slice 7.5, here a superuser
     * holder with FOR SHARE) and commits after it, under the new generation.
     */
    @Test
    void regenerateWaitsForAHolderOfTheInvitationsL2() throws Exception {
        UUID id = invitation("Levis");
        List<Response> results;
        try (Connection holder = PostgresTestContainer.connectAsSuperuser()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement(
                    "SELECT 1 FROM invitation.invitation WHERE id = ? FOR SHARE")) {
                lock.setObject(1, id);
                lock.executeQuery().close();
            }
            Future<Response> regenerate = pool.submit(() -> api.postJson(bob,
                    path + "/invitations/" + id + "/regenerate", Map.of()));
            awaitWaiter();
            assertThat(count("SELECT count(*) FROM invitation.invitation WHERE id = ? AND token_generation = 1", id))
                    .as("not regenerated while L2 is held").isEqualTo(1);
            holder.commit();
            results = List.of(regenerate.get(30, TimeUnit.SECONDS));
        }
        assertThat(results.getFirst().status()).isEqualTo(200);
        assertThat(results.getFirst().body().get("tokenGeneration").asInt()).isEqualTo(2);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private UUID invitation(String household) throws Exception {
        Response created = api.postJson(alice, path + "/households", Map.of("displayName", household,
                "contactEmail", household.toLowerCase() + "@example.test"));
        assertThat(created.status()).isEqualTo(201);
        return UUID.fromString(rows("SELECT id::text AS id FROM invitation.invitation WHERE household_id = ?",
                created.id()).getFirst().get("id"));
    }

    private Response send(User user, Map<String, Object> body, String key) throws Exception {
        return api.postJson(user, path + "/invitations/send", body, Map.of("Idempotency-Key", key));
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

    private static void awaitWaiter() throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(4));
        while (count("""
                SELECT count(DISTINCT a.pid) FROM pg_catalog.pg_stat_activity a
                 WHERE a.application_name = 'wf-app' AND a.wait_event_type = 'Lock'
                """) < 1) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("regenerate is not waiting on a lock");
            }
            Thread.sleep(20);
        }
    }
}
