package com.weddingflow.invitation.internal.publicweb;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.forceStatus;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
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
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import io.micrometer.core.instrument.MeterRegistry;

import com.weddingflow.invitation.internal.app.InvitationPrincipal;
import com.weddingflow.invitation.internal.app.RsvpService;
import com.weddingflow.invitation.internal.app.RsvpSubmission;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.MutableClock;
import com.weddingflow.support.PostgresTestContainer;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Slice 7.5, the public RSVP (API.md §B7; RSVP-1…10, US-04, US-05, CONCURRENCY §5, §7, §16,
 * THREAT_MODEL AT-03/AT-04, TENANCY T3b/T3c) and the couple's RSVP history (§B6
 * {@code listRsvpSubmissions}). Every test uses its own client address, so the per-IP buckets of
 * one test never throttle another.
 */
@ExtendWith(OutputCaptureExtension.class)
class RsvpEndpointIT extends AbstractPostgresIT {

    static final String RSVP = "/api/v1/public/rsvp";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    MutableClock clock;

    @Autowired
    RsvpService rsvpService;

    @Autowired
    MeterRegistry meters;

    @LocalServerPort
    int port;

    WeddingApi api;
    User owner;
    User viewer;
    UUID wedding;
    String path;
    String ip;
    UUID fish;
    UUID pasta;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        viewer = api.signIn("viewer");
        wedding = api.createWedding(owner).id();
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding;
        ip = "10." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256) + "."
                + ThreadLocalRandom.current().nextInt(1, 255);
        fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
        pasta = api.postJson(owner, path + "/meal-options", Map.of("name", "Pasta")).id();
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    /** US-05 #1: 3 members and 1 plus-one → 4 answers; OPENED, RESPONDED, history, confirmation (D-18). */
    @Test
    void aHouseholdAnswersForEveryMemberAndNamesAPlusOne() throws Exception {
        UUID household = household("The Levis", "levis@example.test", 1, "Dana", "Ori", "Maya");
        String token = token(household);

        Response page = get(token);
        assertThat(page.status()).isEqualTo(200);
        JsonNode body = page.body();
        assertThat(body.get("householdName").asString()).isEqualTo("The Levis");
        assertThat(body.get("plusOneAllowance").asInt()).isEqualTo(1);
        assertThat(body.get("rsvpVersion").asLong()).isZero();
        assertThat(body.get("closed").asBoolean()).isFalse();
        assertThat(body.get("confirmationEmailSent").isNull()).isTrue();
        assertThat(body.get("wedding").get("partner1Name").asString()).isEqualTo("Dana");
        assertThat(body.get("wedding").get("startTime").asString()).isEqualTo("19:30");
        assertThat(body.get("members")).hasSize(3);
        assertThat(body.get("members").get(0).get("answer").isNull()).isTrue();
        assertThat(body.get("mealOptions")).hasSize(2);
        assertThat(page.raw().getContentAsString()).doesNotContain("levis@example.test").doesNotContain(wedding.toString())
                .doesNotContain(household.toString());
        assertThat(display(household)).isEqualTo("OPENED");

        List<Map<String, Object>> answers = new ArrayList<>();
        for (JsonNode m : body.get("members")) {
            answers.add(answer(m.get("guestId").asString(), true, fish, m.get("firstName").asString().equals("Maya")
                    ? "No nuts" : null));
        }
        for (int i = 0; i < answers.size(); i++) {
            if (body.get("members").get(i).get("firstName").asString().equals("Ori")) {
                answers.set(i, answer(body.get("members").get(i).get("guestId").asString(), false, null, null));
            }
        }
        Response saved = put(token, Map.of("rsvpVersion", 0, "answers", answers,
                "plusOnes", List.of(plusOne(null, "Avi", "Cohen", true, pasta))));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);
        assertThat(saved.body().get("rsvpVersion").asLong()).isEqualTo(1);
        assertThat(saved.body().get("confirmationEmailSent").asBoolean()).isTrue();
        assertThat(saved.body().get("members")).hasSize(4);
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE household_id = ?", household)).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE household_id = ? AND origin = 'PLUS_ONE'", household))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE kind = 'RSVP_CONFIRMATION' "
                + "AND content_ref = ? AND status = 'PENDING'", household)).isEqualTo(1);

        JsonNode invitation = invitationOf(household);
        assertThat(invitation.get("displayState").asString()).isEqualTo("RESPONDED");
        assertThat(invitation.get("attendingCount").asInt()).isEqualTo(3);
        assertThat(invitation.get("memberCount").asInt()).isEqualTo(4);
        assertThat(invitation.get("anonymized").asBoolean()).isFalse();

        // A second save coalesces into the same pending confirmation (D-18, CONCURRENCY §14).
        Response again = put(token, Map.of("rsvpVersion", 1, "answers", answers, "plusOnes",
                List.of(plusOne(plusOneId(saved), "Avi", "Cohen", true, pasta))));
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.body().get("confirmationEmailSent").asBoolean()).isTrue();
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE kind = 'RSVP_CONFIRMATION' "
                + "AND content_ref = ?", household)).isEqualTo(1);

        // History (RSVP-9): two entries, newest first; the no-op save is recorded with an empty diff.
        String submissions = path + "/invitations/" + invitation.get("id").asString() + "/submissions";
        Response history = api.get(owner, submissions);
        assertThat(history.status()).isEqualTo(200);
        assertThat(history.body().get("totalItems").asLong()).isEqualTo(2);
        assertThat(history.body().get("items").get(0).get("changes")).isEmpty();
        JsonNode first = history.body().get("items").get(1).get("changes");
        assertThat(fields(first)).contains("attending", "mealOptionId", "dietaryNotes", "firstName", "lastName",
                "ageGroup");
        assertThat(history.body().get("items").get(1).get("tokenGeneration").asInt()).isEqualTo(1);
        // D-57, D-67: a VIEWER never sees the dietary notes, not even in the history.
        Response viewed = api.get(viewer, submissions);
        assertThat(fields(viewed.body().get("items").get(1).get("changes"))).doesNotContain("dietaryNotes");
        assertThat(viewed.raw().getContentAsString()).doesNotContain("No nuts");

        // G-1: the couple sees the answers on the household and in the guest list facets.
        assertThat(api.get(owner, path + "/households/" + household).raw().getContentAsString()).contains("No nuts");
        Response declined = api.get(owner, path + "/guests?rsvpStatus=DECLINED");
        assertThat(declined.body().get("totalItems").asLong()).isEqualTo(1);
        Response withFish = api.get(owner, path + "/guests?mealOptionId=" + fish);
        assertThat(withFish.body().get("totalItems").asLong()).isEqualTo(2);
    }

    /** US-05 #2, RSVP-6: the second form based on the same version is rejected as stale; nothing is lost. */
    @Test
    void aStaleFormIsRejectedAndTheFirstAnswersStay() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String token = token(household);
        String dana = get(token).body().get("members").get(0).get("guestId").asString();
        double saved = submissions("household");

        assertThat(put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, fish, null)))).status())
                .isEqualTo(200);
        Response stale = put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, false, null, null))));
        assertThat(stale.status()).isEqualTo(409);
        // OPERATIONS §7.3: the saved submission counts, the refused one doesn't.
        assertThat(submissions("household") - saved).isEqualTo(1.0);
        assertThat(stale.problem()).isEqualTo("stale-rsvp");
        assertThat(stale.body().get("currentRsvpVersion").asLong()).isEqualTo(1);
        assertThat(rows("SELECT attending FROM invitation.rsvp_response WHERE guest_id = ?", UUID.fromString(dana))
                .getFirst()).containsEntry("attending", "t");
        assertThat(get(token).body().get("confirmationEmailSent").isNull()).isTrue();
    }

    /** RSVP-2, TENANCY T3b: a guest of another household of the same wedding → 409, nothing written. */
    @Test
    void anAnswerForAnotherHouseholdsGuestIsRejected() throws Exception {
        UUID levis = household("The Levis", null, 0, "Dana");
        UUID cohens = household("The Cohens", null, 0, "Avi");
        String token = token(levis);
        String dana = get(token).body().get("members").get(0).get("guestId").asString();
        String avi = get(token(cohens)).body().get("members").get(0).get("guestId").asString();

        Response foreign = put(token, Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, true, null, null), answer(avi, true, null, null))));
        assertThat(foreign.status()).isEqualTo(409);
        assertThat(foreign.problem()).isEqualTo("stale-rsvp");
        Response missing = put(token, Map.of("rsvpVersion", 0, "answers", List.of()));
        assertThat(missing.problem()).isEqualTo("stale-rsvp");
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM invitation.rsvp_submission WHERE wedding_id = ?", wedding)).isZero();
    }

    /** TENANCY T3c: bypassing the app check, the D-32 household FK still refuses the row at commit. */
    @Test
    void theHouseholdForeignKeyBlocksACrossHouseholdAnswer() throws Exception {
        UUID levis = household("The Levis", null, 0, "Dana");
        UUID cohens = household("The Cohens", null, 0, "Avi");
        UUID avi = UUID.fromString(get(token(cohens)).body().get("members").get(0).get("guestId").asString());
        try (Connection app = PostgresTestContainer.connectAsApp()) {
            app.setAutoCommit(false);
            app.createStatement().execute("SELECT set_config('app.wedding_id', '" + wedding + "', true)");
            app.createStatement().execute("INSERT INTO invitation.rsvp_response (wedding_id, guest_id, household_id, "
                    + "attending, submission_id) VALUES ('" + wedding + "', '" + avi + "', '" + levis + "', true, '"
                    + UUID.randomUUID() + "')");
            assertThatThrownBy(app::commit).isInstanceOfSatisfying(SQLException.class,
                    e -> assertThat(e.getSQLState()).isEqualTo("23503"));
        }
    }

    @Test
    void invalidAnswersAreRejectedWithFieldErrors() throws Exception {
        UUID household = household("The Levis", null, 1, "Dana");
        String token = token(household);
        String dana = get(token).body().get("members").get(0).get("guestId").asString();

        Map<String, Object> notAttendingWithMeal = new HashMap<>(answer(dana, false, fish, "x"));
        assertThat(put(token, Map.of("rsvpVersion", 0, "answers", List.of(notAttendingWithMeal))).fieldErrors())
                .containsEntry("/answers/0/mealOptionId", "ONLY_WHEN_ATTENDING")
                .containsEntry("/answers/0/dietaryNotes", "ONLY_WHEN_ATTENDING");
        assertThat(put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, "x".repeat(501)))))
                .fieldErrors()).containsEntry("/answers/0/dietaryNotes", "TOO_LONG");
        assertThat(put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, null)),
                "plusOnes", List.of(plusOne(null, "A", null, true, null), plusOne(null, "B", null, true, null))))
                .fieldErrors()).containsEntry("/plusOnes", "TOO_MANY_PLUS_ONES");
        assertThat(put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, null)),
                "plusOnes", List.of(plusOne(null, " ", null, true, null)))).fieldErrors())
                .containsEntry("/plusOnes/0/firstName", "REQUIRED");
        api.delete(owner, path + "/meal-options/" + pasta);
        assertThat(put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, pasta, null))))
                .fieldErrors()).containsEntry("/answers/0/mealOptionId", "MEAL_NOT_ACTIVE");
        assertThat(put(token, Map.of("answers", List.of(answer(dana, true, null, null)))).fieldErrors())
                .containsEntry("/rsvpVersion", "REQUIRED");
        assertThat(get(token).body().get("mealOptions")).hasSize(1);
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE wedding_id = ?", wedding)).isZero();
    }

    /**
     * WED-5: a retired meal stays with the members who chose it. The household link sends every
     * member's answer, so an unchanged retired meal is accepted; a new choice of it is refused, and the
     * page lists it (flagged {@code retired}) only while someone on the form still has it.
     */
    @Test
    void aRetiredMealIsKeptByWhoeverChoseItButNotOfferedAnew() throws Exception {
        UUID household = household("The Levis", null, 2, "Dana", "Ori");
        String token = token(household);
        JsonNode members = get(token).body().get("members");
        String dana = members.get(0).get("guestId").asString();
        String ori = members.get(1).get("guestId").asString();
        Response first = put(token, Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, true, fish, null), answer(ori, true, pasta, null)),
                "plusOnes", List.of(plusOne(null, "Avi", null, true, fish))));
        assertThat(first.status()).as(String.valueOf(first.body())).isEqualTo(200);
        String avi = plusOneId(first);
        assertThat(api.delete(owner, path + "/meal-options/" + fish).status()).isEqualTo(204);

        JsonNode page = get(token).body();
        assertThat(page.get("mealOptions")).extracting(o -> o.get("name").asString() + ":" + o.get("retired").asBoolean())
                .containsExactlyInAnyOrder("Fish:true", "Pasta:false");

        // Ori changes only their notes; Dana and Avi send their retired Fish back unchanged.
        Response kept = put(token, Map.of("rsvpVersion", 1,
                "answers", List.of(answer(dana, true, fish, null), answer(ori, true, pasta, "No nuts")),
                "plusOnes", List.of(plusOne(avi, "Avi", null, true, fish))));
        assertThat(kept.status()).as(String.valueOf(kept.body())).isEqualTo(200);

        // Choosing the retired Fish anew: Ori, and a new plus-one.
        assertThat(put(token, Map.of("rsvpVersion", 2,
                "answers", List.of(answer(dana, true, fish, null), answer(ori, true, fish, null)),
                "plusOnes", List.of(plusOne(avi, "Avi", null, true, fish), plusOne(null, "Ben", null, true, fish))))
                .fieldErrors())
                .containsEntry("/answers/1/mealOptionId", "MEAL_NOT_ACTIVE")
                .containsEntry("/plusOnes/1/mealOptionId", "MEAL_NOT_ACTIVE")
                .doesNotContainKey("/answers/0/mealOptionId")
                .doesNotContainKey("/plusOnes/0/mealOptionId");

        // Dana and Avi move to Pasta; once nobody has Fish it is gone from the page and can't come back.
        Response moved = put(token, Map.of("rsvpVersion", 2,
                "answers", List.of(answer(dana, true, pasta, null), answer(ori, true, pasta, null)),
                "plusOnes", List.of(plusOne(avi, "Avi", null, true, pasta))));
        assertThat(moved.status()).as(String.valueOf(moved.body())).isEqualTo(200);
        assertThat(moved.body().get("mealOptions")).extracting(o -> o.get("name").asString()).containsExactly("Pasta");
        assertThat(put(token, Map.of("rsvpVersion", 3,
                "answers", List.of(answer(dana, true, fish, null), answer(ori, true, pasta, null)),
                "plusOnes", List.of(plusOne(avi, "Avi", null, true, pasta)))).fieldErrors())
                .containsEntry("/answers/0/mealOptionId", "MEAL_NOT_ACTIVE");
    }

    /** RSVP-4, CONCURRENCY §7: plus-ones are a declarative set: renamed, removed (answer and guest gone). */
    @Test
    void plusOnesAreUpdatedAndRemovedDeclaratively() throws Exception {
        UUID household = household("The Levis", null, 2, "Dana");
        String token = token(household);
        String dana = get(token).body().get("members").get(0).get("guestId").asString();
        Response first = put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, null)),
                "plusOnes", List.of(plusOne(null, "Avi", null, true, fish), plusOne(null, "Ben", null, false, null))));
        assertThat(first.status()).isEqualTo(200);
        Map<String, String> plusOnes = new HashMap<>();
        first.body().get("members").forEach(m -> {
            if (m.get("origin").asString().equals("PLUS_ONE")) {
                plusOnes.put(m.get("firstName").asString(), m.get("guestId").asString());
            }
        });

        Response second = put(token, Map.of("rsvpVersion", 1, "answers", List.of(answer(dana, true, null, null)),
                "plusOnes", List.of(plusOne(plusOnes.get("Avi"), "Avraham", "Levi", true, fish))));
        assertThat(second.status()).as(String.valueOf(second.body())).isEqualTo(200);
        List<String> names = new ArrayList<>();
        second.body().get("members").forEach(m -> names.add(m.get("firstName").asString()));
        assertThat(names).containsExactlyInAnyOrder("Dana", "Avraham");
        assertThat(count("SELECT count(*) FROM guest.guest WHERE id = ?", UUID.fromString(plusOnes.get("Ben")))).isZero();
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE guest_id = ?",
                UUID.fromString(plusOnes.get("Ben")))).isZero();

        // An existingId that isn't one of this household's plus-ones → the household changed.
        Response unknown = put(token, Map.of("rsvpVersion", 2, "answers", List.of(answer(dana, true, null, null)),
                "plusOnes", List.of(plusOne(dana, "Dana", null, true, null))));
        assertThat(unknown.problem()).isEqualTo("stale-rsvp");
    }

    /** RSVP-5: after the deadline in the wedding's zone the page is read-only and saves are refused. */
    @Test
    void afterTheDeadlineThePageIsClosed() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String token = token(household);
        String dana = get(token).body().get("members").get(0).get("guestId").asString();
        update("UPDATE wedding.wedding SET rsvp_deadline = ? WHERE id = ?", LocalDate.now().plusDays(1), wedding);
        assertThat(get(token).body().get("closed").asBoolean()).isFalse();

        clock.advance(Duration.ofDays(3));
        Response page = get(token);
        assertThat(page.body().get("closed").asBoolean()).isTrue();
        Response closed = put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, null))));
        assertThat(closed.status()).isEqualTo(409);
        assertThat(closed.problem()).isEqualTo("rsvp-closed");
        assertThat(closed.body().get("deadline").asString()).isEqualTo(LocalDate.now().plusDays(1).toString());
    }

    /**
     * RSVP-7, AT-03: every cause of an unusable link gets the same response, and none is 401/403;
     * a regenerated link's old token stops working at once (INV-6, CONCURRENCY §16).
     */
    @Test
    void everyInvalidLinkGetsTheSameGenericResponse() throws Exception {
        UUID levis = household("The Levis", null, 0, "Dana");
        UUID cohens = household("The Cohens", null, 0, "Avi");
        UUID peretz = household("The Peretz", null, 0, "Ori");
        String revoked = token(levis);
        String regenerated = token(cohens);
        String completedWedding = token(peretz);
        api.postJson(owner, path + "/invitations/" + invitationOf(levis).get("id").asString() + "/revoke", Map.of());
        api.postJson(owner, path + "/invitations/" + invitationOf(cohens).get("id").asString() + "/regenerate", Map.of());

        List<Response> responses = new ArrayList<>();
        responses.add(perform(MockMvcRequestBuilders.get(RSVP), null));
        responses.add(perform(MockMvcRequestBuilders.get(RSVP).header("Authorization", "Bearer x"), null));
        responses.add(get("too-short"));
        responses.add(get("A".repeat(43)));
        responses.add(get(revoked));
        responses.add(get(regenerated));
        forceStatus(wedding, "COMPLETED");
        responses.add(get(completedWedding));
        String shape = responses.getFirst().problemShape();
        for (Response r : responses) {
            assertThat(r.status()).isEqualTo(404);
            assertThat(r.problemShape()).isEqualTo(shape);
            assertThat(r.raw().getHeader("WWW-Authenticate")).isNull();
            assertThat(r.raw().getHeader("Set-Cookie")).isNull();
            assertThat(r.raw().getHeader("Cache-Control")).contains("no-store");
            assertThat(r.raw().getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        }
        assertThat(shape).contains("invalid-invitation").contains("INVALID_INVITATION");
    }

    /**
     * US-04, AT-04: 10 failed lookups from one client, then every further failed lookup gets 429
     * with Retry-After instead of the generic 404, until P2 refills.
     */
    @Test
    void failedLookupsFromOneClientAreThrottled() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertThat(get("B".repeat(42) + i).status()).isEqualTo(404);
        }
        Response throttled = get("C".repeat(43));
        assertThat(throttled.status()).isEqualTo(429);
        assertThat(throttled.problem()).isEqualTo("rate-limited");
        assertThat(Long.parseLong(throttled.raw().getHeader("Retry-After"))).isBetween(1L, 60L);
        assertThat(get(null).status()).as("a missing header is a failed lookup too").isEqualTo(429);
        String other = ip;
        ip = "10.200.0.1";
        assertThat(get("C".repeat(43)).status()).as("another client").isEqualTo(404);
        ip = other;
        clock.advance(Duration.ofMinutes(2));
        assertThat(get("C".repeat(43)).status()).as("refilled").isEqualTo(404);
    }

    /**
     * PR #60 review, P2 behind a carrier-grade NAT: many guests share one address. Somebody else's
     * stale links empty the address's P2 bucket, yet a guest with a valid link still answers.
     */
    @Test
    void aValidLinkIsNotLockedOutByOtherGuestsFailuresOnTheSameAddress() throws Exception {
        String token = token(household("The Levis", null, 0, "Dana"));
        for (int i = 0; i < 11; i++) {
            get("D".repeat(42) + i);
        }
        assertThat(get("E".repeat(43)).status()).as("P2 empty for the shared address").isEqualTo(429);
        Response page = get(token);
        assertThat(page.status()).isEqualTo(200);
        String dana = page.body().get("members").get(0).get("guestId").asString();
        assertThat(put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, fish, null)))).status())
                .isEqualTo(200);
        assertThat(get("E".repeat(43)).status()).as("still throttled for failures").isEqualTo(429);
    }

    /** P4: 10 saves per link, then 429 with Retry-After (one back every 30 s). */
    @Test
    void savesPerLinkAreLimited() throws Exception {
        String token = token(household("The Levis", null, 0, "Dana"));
        String dana = get(token).body().get("members").get(0).get("guestId").asString();
        for (int version = 0; version < 10; version++) {
            assertThat(put(token, Map.of("rsvpVersion", version,
                    "answers", List.of(answer(dana, version % 2 == 0, null, null)))).status()).isEqualTo(200);
        }
        double refused = meters.get("weddingflow.ratelimit.rejections").tag("limit", "P4").counter().count();
        Response throttled = put(token, Map.of("rsvpVersion", 10, "answers", List.of(answer(dana, true, null, null))));
        assertThat(throttled.status()).isEqualTo(429);
        assertThat(meters.get("weddingflow.ratelimit.rejections").tag("limit", "P4").counter().count() - refused)
                .as("OPERATIONS §7.3").isEqualTo(1.0);
        assertThat(throttled.problem()).isEqualTo("rate-limited");
        assertThat(Long.parseLong(throttled.raw().getHeader("Retry-After"))).isBetween(1L, 30L);
        assertThat(get(token).status()).as("reads have their own bucket").isEqualTo(200);
    }

    /**
     * TM-D1, PR #60 review: the 32 KB cap holds on the bytes received. A chunked body (no
     * {@code Content-Length}) over the cap → 413 over real HTTP; a declared length over it → 413;
     * a chunked body within it reaches the controller intact.
     */
    @Test
    void theBodyLimitHoldsForChunkedBodiesToo() throws Exception {
        String token = token(household("The Levis", null, 0, "Dana"));
        String dana = get(token).body().get("members").get(0).get("guestId").asString();
        HttpClient http = HttpClient.newHttpClient();

        byte[] big = ("{\"rsvpVersion\":0,\"answers\":[],\"pad\":\"" + "x".repeat(40 * 1024) + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> chunked = http.send(chunkedPut(token, big), HttpResponse.BodyHandlers.ofString());
        assertThat(chunked.statusCode()).isEqualTo(413);
        assertThat(json.readTree(chunked.body()).get("code").asString()).isEqualTo("PAYLOAD_TOO_LARGE");

        Response declared = perform(MockMvcRequestBuilders.put(RSVP).contentType(MediaType.APPLICATION_JSON)
                .content(big), token);
        assertThat(declared.status()).isEqualTo(413);

        byte[] small = json.writeValueAsBytes(Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, fish,
                null))));
        HttpResponse<String> ok = http.send(chunkedPut(token, small), HttpResponse.BodyHandlers.ofString());
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        assertThat(json.readTree(ok.body()).get("rsvpVersion").asLong()).isEqualTo(1);
    }

    private HttpRequest chunkedPut(String token, byte[] body) {
        // ofInputStream has no known length, so the client sends Transfer-Encoding: chunked.
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + RSVP))
                .header("Authorization", "Invitation " + token)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)))
                .build();
    }

    /** PRV-3: an erasure removes the guest's notes and scrubs the household's history. */
    @Test
    void anErasureScrubsNotesAndHistory() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana", "Ori");
        String token = token(household);
        JsonNode members = get(token).body().get("members");
        String dana = members.get(0).get("guestId").asString();
        String ori = members.get(1).get("guestId").asString();
        assertThat(put(token, Map.of("rsvpVersion", 0, "answers",
                List.of(answer(dana, true, fish, "Vegan"), answer(ori, true, null, null)))).status()).isEqualTo(200);

        assertThat(api.postJson(owner, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);
        assertThat(rows("SELECT dietary_notes, attending FROM invitation.rsvp_response WHERE guest_id = ?",
                UUID.fromString(dana)).getFirst()).containsEntry("dietary_notes", null).containsEntry("attending", "t");
        assertThat(rows("SELECT changes::text AS c FROM invitation.rsvp_submission WHERE wedding_id = ?", wedding)
                .getFirst().get("c")).doesNotContain("Vegan");
        Response history = api.get(owner, path + "/invitations/" + invitationOf(household).get("id").asString()
                + "/submissions");
        assertThat(history.body().get("items").get(0).get("changes").isNull()).isTrue();

        // The erased member leaves the form; the other one still answers.
        JsonNode after = get(token).body();
        assertThat(after.get("members")).hasSize(1);
        assertThat(put(token, Map.of("rsvpVersion", after.get("rsvpVersion").asLong(),
                "answers", List.of(answer(ori, false, null, null)))).status()).isEqualTo(200);
    }

    private double submissions(String link) {
        var counter = meters.find(PublicRsvpController.SUBMISSIONS).tag("link", link).counter();
        return counter == null ? 0 : counter.count();
    }

    /** RSVP-8, AT-14: the token appears in no log line, even after an RSVP and its failures. */
    @Test
    void theTokenIsNeverLogged(CapturedOutput output) throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String token = token(household);
        String dana = get(token).body().get("members").get(0).get("guestId").asString();
        put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, null))));
        put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, null))));
        put(token, Map.of("rsvpVersion", 1, "answers", List.of(Map.of("guestId", dana))));
        assertThat(output.getAll()).doesNotContain(token);
    }

    /**
     * US-05 #2 under real concurrency (CONCURRENCY §5 test a): two saves on the same version,
     * repeated; always one success and one {@code stale-rsvp}, the stored answer is the winner's.
     * Called on the service, so the per-link write bucket (P4) doesn't cap the iterations.
     */
    @Test
    void concurrentSavesOnOneVersionLeaveExactlyOneWinner() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String token = token(household);
        UUID dana = UUID.fromString(get(token).body().get("members").get(0).get("guestId").asString());
        InvitationPrincipal principal = rsvpService.resolve(token).orElseThrow();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 20; i++) {
                long version = i;
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<String> yes = pool.submit(() -> attempt(barrier, principal, version, dana, true));
                Future<String> no = pool.submit(() -> attempt(barrier, principal, version, dana, false));
                String a = yes.get();
                String b = no.get();
                assertThat(List.of(a, b)).as("iteration " + i).containsExactlyInAnyOrder("ok", "stale");
                String stored = rows("SELECT attending FROM invitation.rsvp_response WHERE guest_id = ?", dana)
                        .getFirst().get("attending");
                assertThat(stored).isEqualTo(a.equals("ok") ? "t" : "f");
            }
        }
        assertThat(count("SELECT count(*) FROM invitation.rsvp_submission WHERE wedding_id = ?", wedding)).isEqualTo(20);
    }

    private String attempt(CyclicBarrier barrier, InvitationPrincipal principal, long version, UUID guest,
                           boolean attending) throws Exception {
        barrier.await();
        try {
            rsvpService.submit(principal, new RsvpSubmission(version,
                    List.of(new RsvpSubmission.AnswerInput(guest, attending, null, null)), List.of()));
            return "ok";
        } catch (DomainProblem e) {
            assertThat(e.type()).isEqualTo(ProblemType.STALE_RSVP);
            return "stale";
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private UUID household(String name, String email, int allowance, String... guests) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", name);
        body.put("plusOneAllowance", allowance);
        if (email != null) {
            body.put("contactEmail", email);
        }
        body.put("guests", java.util.Arrays.stream(guests).map(g -> Map.of("firstName", g)).toList());
        Response created = api.postJson(owner, path + "/households", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private JsonNode invitationOf(UUID household) throws Exception {
        Response list = api.get(owner, path + "/invitations?householdId=" + household);
        return list.body().get("items").get(0);
    }

    private String display(UUID household) throws Exception {
        return invitationOf(household).get("displayState").asString();
    }

    /** The household's link through "Copy link" (INV-5): the fragment after {@code #}. */
    private String token(UUID household) throws Exception {
        String url = api.postJson(owner, path + "/invitations/" + invitationOf(household).get("id").asString() + "/link",
                Map.of()).text("url");
        return url.substring(url.indexOf('#') + 1);
    }

    private Response get(String token) throws Exception {
        return perform(MockMvcRequestBuilders.get(RSVP), token);
    }

    private Response put(String token, Object body) throws Exception {
        return perform(MockMvcRequestBuilders.put(RSVP).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)), token);
    }

    private Response perform(MockHttpServletRequestBuilder request, String token) throws Exception {
        if (token != null) {
            request.header("Authorization", "Invitation " + token);
        }
        String address = ip;
        request.with(r -> {
            r.setRemoteAddr(address);
            return r;
        });
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString();
        return new Response(response.getStatus(), content.isEmpty() ? null : json.readTree(content), response);
    }

    private static Map<String, Object> answer(String guestId, boolean attending, UUID meal, String notes) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("guestId", guestId);
        answer.put("attending", attending);
        if (meal != null) {
            answer.put("mealOptionId", meal);
        }
        if (notes != null) {
            answer.put("dietaryNotes", notes);
        }
        return answer;
    }

    private static Map<String, Object> plusOne(String existingId, String first, String last, boolean attending,
                                               UUID meal) {
        Map<String, Object> plusOne = new LinkedHashMap<>();
        if (existingId != null) {
            plusOne.put("existingId", existingId);
        }
        plusOne.put("firstName", first);
        if (last != null) {
            plusOne.put("lastName", last);
        }
        plusOne.put("ageGroup", "ADULT");
        plusOne.put("attending", attending);
        if (meal != null) {
            plusOne.put("mealOptionId", meal);
        }
        return plusOne;
    }

    private static String plusOneId(Response page) {
        for (JsonNode m : page.body().get("members")) {
            if (m.get("origin").asString().equals("PLUS_ONE")) {
                return m.get("guestId").asString();
            }
        }
        throw new AssertionError("no plus-one");
    }

    private static List<String> fields(JsonNode changes) {
        List<String> fields = new ArrayList<>();
        changes.forEach(c -> fields.add(c.get("field").asString()));
        return fields;
    }
}
