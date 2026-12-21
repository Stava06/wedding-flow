package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.count;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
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
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.ai.AdvisorException;
import com.weddingflow.seating.internal.ai.AdvisorFailure;
import com.weddingflow.seating.internal.ai.AdvisorReply;
import com.weddingflow.seating.internal.ai.AdvisorRequest;
import com.weddingflow.seating.internal.ai.FakeSeatingAdvisor;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.MutableClock;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * The AI seating suggestion end to end with a fake AI (API.md §B9a; SEAT-18…23, D-101…D-104):
 * preferences, rules and pins, the job's life cycle, what the AI is sent (D-102), apply under
 * changed plans and under concurrent seating, roles, the disabled feature and wedding isolation.
 */
class SeatingSuggestionIT extends AbstractPostgresIT {

    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    @Autowired
    FakeSeatingAdvisor advisor;

    @Autowired
    MutableClock clock;

    WeddingApi api;
    User alice;
    User viewer;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        advisor.reset();
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        viewer = api.signIn("vera");
        wedding = api.createWedding(alice).id();
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding + "/seating";
    }

    @AfterEach
    void tearDown() {
        advisor.reset();
        clock.reset();
    }

    // ---- the happy path ---------------------------------------------------------------------------

    @Test
    void aSuggestionIsGeneratedCheckedPreviewedAndApplied() throws Exception {
        UUID t1 = table(6);
        UUID t2 = table(6);
        UUID cousins = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "Cousins")).id();
        List<UUID> levis = household("Levi family", 3, cousins);
        List<UUID> cohens = household("Cohen family", 2, null);
        attendance.attending(levis);
        attendance.attending(cohens);
        assertThat(api.postJson(alice, path + "/rules", Map.of("kind", "APART",
                "a", Map.of("type", "HOUSEHOLD", "id", householdOf(levis.getFirst())),
                "b", Map.of("type", "HOUSEHOLD", "id", householdOf(cohens.getFirst())))).status()).isEqualTo(201);
        long version = api.get(alice, path + "/preferences").body().get("version").asLong();
        assertThat(api.patchJson(alice, path + "/preferences", Map.of("instructions",
                "Cousins near the dance floor.", "version", version)).status()).isEqualTo(200);
        // The AI puts everyone at the first table; the checker must split the two households.
        advisor.respond(request -> everyoneAt(request, "T1"));

        Response created = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY"));
        assertThat(created.status()).as(created.body().toString()).isEqualTo(202);
        assertThat(created.raw().getHeader("Location")).endsWith("/seating/suggestions/" + created.id());
        assertThat(created.body().get("status").asString()).isIn("PENDING", "RUNNING", "READY");

        JsonNode ready = await(created.id());
        assertThat(ready.get("status").asString()).isEqualTo("READY");
        assertThat(ready.get("planChanged").asBoolean()).isFalse();
        Map<UUID, UUID> draft = seats(ready.get("assignments"));
        assertThat(draft).hasSize(5);
        assertThat(levis).allMatch(g -> t1.equals(draft.get(g)));
        assertThat(cohens).allMatch(g -> t2.equals(draft.get(g)));
        assertThat(ready.get("repaired").asInt()).isPositive();
        assertThat(ready.get("tableNotes").get(0).get("note").asString()).isEqualTo("\"Cousins\" sit at Table 1");
        assertThat(ready.get("tableNotes").get(0).get("tableNumber").asInt()).isEqualTo(1);
        assertThat(ready.get("summary").asString()).isEqualTo("Everyone at Table 1.");

        // D-102: no name, email, note or real id reaches the AI; tag names and instructions do.
        AdvisorRequest sent = advisor.requests().getFirst();
        String everything = sent.systemPrompt() + sent.userContent();
        assertThat(everything).doesNotContain("Levi", "Cohen", "Guest0", "Surname", "example.com", "peanuts",
                "+972");
        assertThat(UUID_TEXT.matcher(everything).find()).isFalse();
        assertThat(sent.userContent()).contains("Cousins", "Cousins near the dance floor.");

        Response applied = api.postJson(alice, path + "/suggestions/" + created.id() + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("seated").asInt()).isEqualTo(5);
        assertThat(applied.body().get("skipped")).isEmpty();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ? AND table_id = ?",
                wedding, t1)).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ? AND table_id = ?",
                wedding, t2)).isEqualTo(2);
        assertThat(get(created.id()).get("status").asString()).isEqualTo("APPLIED");
        assertThat(auditActions(wedding)).contains("SEATING_SUGGESTION_REQUESTED", "SEATING_SUGGESTION_APPLIED");

        Response again = api.postJson(alice, path + "/suggestions/" + created.id() + "/apply", Map.of());
        assertThat(again.problem()).isEqualTo("suggestion-not-ready");
        JsonNode list = api.get(viewer, path + "/suggestions").body();
        assertThat(list.get("aiSuggestionsAvailable").asBoolean()).isTrue();
        assertThat(list.get("items")).hasSize(1);
        assertThat(api.delete(alice, path + "/suggestions/" + created.id()).status()).isEqualTo(204);
        assertThat(api.get(alice, path + "/suggestions/" + created.id()).problem()).isEqualTo("not-found");
    }

    /** D-111 (PRD SEAT-24): an applied draft never seats an infant away from its family. */
    @Test
    void anAppliedDraftNeverSeatsAnInfantAwayFromItsFamily() throws Exception {
        UUID t1 = table(6);
        UUID t2 = table(6);
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households", Map.of(
                "displayName", "Cohen family", "guests", List.of(Map.of("firstName", "Dana"),
                        Map.of("firstName", "Baby", "ageGroup", "INFANT"))));
        Map<String, UUID> cohens = new HashMap<>();
        created.body().get("members").forEach(m -> cohens.put(m.get("firstName").asString(),
                UUID.fromString(m.get("id").asString())));
        UUID dana = cohens.get("Dana");
        UUID baby = cohens.get("Baby");
        attendance.answer(dana, com.weddingflow.seating.internal.app.RsvpStatus.DECLINED);
        attendance.answer(baby, com.weddingflow.seating.internal.app.RsvpStatus.ATTENDING);
        List<UUID> levis = household("Levi family", 2, null);
        attendance.attending(levis);
        assign(levis.getFirst(), t2);
        // The AI seats everyone still unseated at Table 1: the Cohens' infant would sit alone.
        advisor.respond(request -> everyoneAt(request, "T1"));

        UUID id = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
        assertThat(await(id).get("status").asString()).isEqualTo("READY");
        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("skipped")).anySatisfy(s -> {
            assertThat(s.get("guestId").asString()).isEqualTo(baby.toString());
            assertThat(s.get("reason").asString()).isEqualTo("RULE_CONFLICT");
        });
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ? AND guest_id = ?",
                wedding, baby)).isZero();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ? AND guest_id = ?",
                wedding, levis.get(1))).as("the others are seated as drafted").isEqualTo(1);
        assertThat(t1).isNotNull();
    }

    @Test
    void startOverReplacesSeatsButKeepsNeedsAttentionOnes() throws Exception {
        UUID t1 = table(4);
        UUID t2 = table(4);
        List<UUID> a = household("A", 2, null);
        List<UUID> b = household("B", 2, null);
        attendance.attending(a);
        attendance.attending(b);
        a.forEach(g -> assign(g, t1));
        b.forEach(g -> assign(g, t2));
        advisor.respond(request -> swap(request));

        UUID id = api.postJson(alice, path + "/suggestions", Map.of("mode", "START_OVER")).id();
        JsonNode ready = await(id);
        assertThat(ready.get("status").asString()).isEqualTo("READY");
        Map<UUID, UUID> draft = seats(ready.get("assignments"));
        assertThat(draft).hasSize(4);
        assertThat(draft.get(a.get(0))).isEqualTo(draft.get(a.get(1)));
        assertThat(draft.get(b.get(0))).isEqualTo(draft.get(b.get(1))).isNotEqualTo(draft.get(a.get(0)));
        assertThat(ready.get("assignments").get(0).get("currentTableId").isNull()).isFalse();

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("seated").asInt()).isEqualTo(4);
        assertThat(applied.body().get("unseated").asInt()).isZero();
        for (Map.Entry<UUID, UUID> seat : draft.entrySet()) {
            assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND table_id = ?",
                    seat.getKey(), seat.getValue())).isEqualTo(1);
        }
    }

    /**
     * D-111 with "Start over": an infant flagged INFANT_WITHOUT_FAMILY is no longer held in place;
     * the draft moves it to its family's table and the flag clears on apply.
     */
    @Test
    void startOverMovesALoneInfantToItsFamilysTable() throws Exception {
        UUID t1 = table(4);
        UUID t2 = table(4);
        List<UUID> family = household("Cohen", 2, null);
        attendance.attending(family);
        UUID parent = family.get(0);
        UUID baby = family.get(1);
        assign(parent, t1);
        assign(baby, t2);
        long version = api.get(alice, "/api/v1/weddings/" + wedding + "/guests/" + baby).body().get("version").asLong();
        assertThat(api.patchJson(alice, "/api/v1/weddings/" + wedding + "/guests/" + baby,
                Map.of("ageGroup", "INFANT", "version", version)).status()).isEqualTo(200);
        assertThat(api.get(alice, path + "/attention").body().get(0).get("reason").asString())
                .isEqualTo("INFANT_WITHOUT_FAMILY");

        UUID id = api.postJson(alice, path + "/suggestions", Map.of("mode", "START_OVER")).id();
        JsonNode ready = await(id);
        assertThat(ready.get("status").asString()).as(ready.toString()).isEqualTo("READY");
        Map<UUID, UUID> draft = seats(ready.get("assignments"));
        assertThat(draft).containsKey(baby);
        assertThat(draft.get(baby)).isEqualTo(draft.get(parent));

        Response applied = api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("skipped")).isEmpty();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND table_id = ?", baby,
                draft.get(parent))).isEqualTo(1);
        assertThat(api.get(alice, path + "/attention").body()).as("the flag cleared").isEmpty();
    }

    /**
     * Owner, 2026-12-22 ("the notes are unreadable"): the AI's notes and summary come back with the
     * guests' and households' names and the tables' numbers, resolved for the couple only; the
     * stored draft and the AI request hold no names (D-102).
     */
    @Test
    void theNotesNameTheGuestsHouseholdsAndTablesForTheCoupleOnly() throws Exception {
        UUID t1 = table(6);
        table(6);
        List<UUID> levis = household("Levi family", 2, null);
        attendance.attending(levis);
        advisor.respond(request -> {
            AdvisorReply plan = everyoneAt(request, "T1");
            String guest = plan.assignments().getFirst().guest();
            return new AdvisorReply(plan.assignments(), List.of(),
                    List.of(new AdvisorReply.TableNote("T1", guest + " sits with H1 at T1; G999 is unknown.")),
                    "From T1 to T2.", AdvisorReply.Usage.NONE);
        });

        UUID id = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
        JsonNode ready = await(id);

        String note = ready.get("tableNotes").get(0).get("note").asString();
        assertThat(note).matches("Guest[01] Surname[01] sits with Levi family at Table 1; a guest is unknown\\.");
        assertThat(ready.get("summary").asString()).isEqualTo("From Table 1 to Table 2.");
        String stored = WeddingApi.rows("SELECT result::text AS r, summary FROM seating.seating_suggestion WHERE id = ?",
                id).getFirst().toString();
        assertThat(stored).doesNotContain("Levi", "Guest0", "Guest1", "Surname");
        String sent = advisor.requests().getFirst().userContent();
        assertThat(sent).doesNotContain("Levi", "Guest0");
        assertThat(t1).isNotNull();
    }

    @Test
    void startOverIsRefusedOnceThePlanChangedWhileFillEmptyAppliesWhatStillHolds() throws Exception {
        UUID t1 = table(4);
        UUID t2 = table(4);
        List<UUID> a = household("A", 2, null);
        List<UUID> b = household("B", 1, null);
        attendance.attending(a);
        attendance.attending(b);

        UUID over = api.postJson(alice, path + "/suggestions", Map.of("mode", "START_OVER")).id();
        assertThat(await(over).get("status").asString()).isEqualTo("READY");
        assign(b.getFirst(), t2);                                        // the plan changes after the preview
        assertThat(get(over).get("planChanged").asBoolean()).isTrue();
        Response outdated = api.postJson(alice, path + "/suggestions/" + over + "/apply", Map.of());
        assertThat(outdated.status()).isEqualTo(409);
        assertThat(outdated.problem()).isEqualTo("suggestion-outdated");
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isEqualTo(1);
        api.delete(alice, path + "/suggestions/" + over);

        UUID fill = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
        assertThat(await(fill).get("status").asString()).isEqualTo("READY");
        assign(a.getFirst(), t1);                                        // one draft guest is seated by hand
        Response applied = api.postJson(alice, path + "/suggestions/" + fill + "/apply", Map.of());
        assertThat(applied.status()).as(applied.body().toString()).isEqualTo(200);
        assertThat(applied.body().get("planChanged").asBoolean()).isTrue();
        assertThat(applied.body().get("skipped")).extracting(s -> s.get("guestId").asString())
                .contains(a.getFirst().toString());
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", a.getFirst()))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND table_id <> ?",
                a.get(1), t1)).as("the household is never split").isZero();
    }

    // ---- failures, limits, the disabled feature -----------------------------------------------------

    @Test
    void failuresAreReportedWithAClosedCode() throws Exception {
        // D-115: with nobody to seat there is nothing to do, tables or not (a suggestion may add tables).
        UUID noTables = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
        assertThat(await(noTables).get("errorCode").asString()).isEqualTo("NOTHING_TO_SEAT");

        table(4);
        UUID nobody = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
        assertThat(await(nobody).get("errorCode").asString()).isEqualTo("NOTHING_TO_SEAT");

        attendance.attending(household("A", 1, null));
        advisor.respond(request -> {
            throw new AdvisorException(AdvisorFailure.AI_REFUSED, AdvisorReply.Usage.NONE);
        });
        UUID refused = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
        JsonNode failed = await(refused);
        assertThat(failed.get("status").asString()).isEqualTo("FAILED");
        assertThat(failed.get("errorCode").asString()).isEqualTo("AI_REFUSED");
        assertThat(failed.get("assignments")).isEmpty();
        assertThat(api.postJson(alice, path + "/suggestions/" + refused + "/apply", Map.of()).problem())
                .isEqualTo("suggestion-not-ready");

        assertThat(api.postJson(alice, path + "/suggestions", Map.of()).fieldErrors())
                .containsEntry("/mode", "REQUIRED");
    }

    @Test
    void oneRunAtATimeAndAStaleRunTimesOut() throws Exception {
        table(4);
        attendance.attending(household("A", 2, null));
        advisor.hold();
        try {
            UUID first = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
            Response second = api.postJson(alice, path + "/suggestions", Map.of("mode", "START_OVER"));
            assertThat(second.status()).isEqualTo(409);
            assertThat(second.problem()).isEqualTo("suggestion-in-progress");
            assertThat(second.body().get("suggestionId").asString()).isEqualTo(first.toString());

            clock.advance(Duration.ofMinutes(11));
            JsonNode stale = get(first);
            assertThat(stale.get("status").asString()).isEqualTo("FAILED");
            assertThat(stale.get("errorCode").asString()).isEqualTo("TIMED_OUT");
            advisor.open();
            Thread.sleep(300);                                           // the late result is dropped
            assertThat(get(first).get("errorCode").asString()).isEqualTo("TIMED_OUT");
            Response third = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY"));
            assertThat(third.status()).as(third.body().toString()).isEqualTo(202);
            assertThat(await(third.id()).get("status").asString()).isEqualTo("READY");
        } finally {
            advisor.open();
        }
    }

    /**
     * #84 review: a run that waits for one of the two global permits must not start the AI call
     * when the call could no longer end before stale-after (its paid answer would be dropped).
     */
    @Test
    void aRunThatWaitedTooLongForAPermitTimesOutWithoutCallingTheAi() throws Exception {
        advisor.maxCallTime(Duration.ofMinutes(4));
        advisor.hold();
        User owner = alice;
        UUID mine = wedding;
        try {
            for (int i = 0; i < 2; i++) {                                // max-concurrent: 2, both held
                alice = api.signIn("permit-holder-" + i);
                wedding = api.createWedding(alice).id();
                path = "/api/v1/weddings/" + wedding + "/seating";
                table(4);
                attendance.attending(household("Holder " + i, 2, null));
                assertThat(api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).status())
                        .isEqualTo(202);
            }
            for (int i = 0; i < 200 && advisor.requests().size() < 2; i++) {
                Thread.sleep(25);
            }
            assertThat(advisor.requests()).hasSize(2);
            alice = owner;
            wedding = mine;
            path = "/api/v1/weddings/" + wedding + "/seating";
            table(4);
            attendance.attending(household("Queued", 2, null));
            UUID queued = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();

            clock.advance(Duration.ofMinutes(7));                        // 7 min waited > 10 - 4: no time left
            advisor.open();

            JsonNode result = await(queued);
            assertThat(result.get("status").asString()).isEqualTo("FAILED");
            assertThat(result.get("errorCode").asString()).isEqualTo("TIMED_OUT");
            assertThat(advisor.requests()).as("no paid call for a run that can't finish in time").hasSize(2);
        } finally {
            alice = owner;
            wedding = mine;
            path = "/api/v1/weddings/" + wedding + "/seating";
            advisor.open();
        }
    }

    @Test
    void tenSuggestionsADayThenRateLimited() throws Exception {
        table(4);
        attendance.attending(household("A", 1, null));
        for (int i = 0; i < 10; i++) {
            Response r = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY"));
            assertThat(r.status()).as(r.body().toString()).isEqualTo(202);
            await(r.id());
        }
        Response limited = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY"));
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.problem()).isEqualTo("rate-limited");
    }

    @Test
    void withoutAnApiKeyTheFeatureIsOff() throws Exception {
        advisor.available(false);
        table(4);

        assertThat(api.get(viewer, path + "/preferences").body().get("aiSuggestionsAvailable").asBoolean())
                .isFalse();
        assertThat(api.get(viewer, path + "/suggestions").body().get("aiSuggestionsAvailable").asBoolean())
                .isFalse();
        Response off = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY"));
        assertThat(off.status()).isEqualTo(409);
        assertThat(off.problem()).isEqualTo("ai-suggestions-unavailable");
        assertThat(count("SELECT count(*) FROM seating.seating_suggestion WHERE wedding_id = ?", wedding)).isZero();
        // Rules, pins and instructions still work: they are the couple's notes for manual seating too.
        assertThat(api.patchJson(alice, path + "/preferences", Map.of("instructions", "x", "version", 0)).status())
                .isEqualTo(200);
    }

    // ---- preferences --------------------------------------------------------------------------------

    @Test
    void instructionsRulesAndPinsAreValidatedAndVersioned() throws Exception {
        UUID t = table(4);
        List<UUID> a = household("A", 2, null);
        UUID other = household("B", 1, null).getFirst();

        JsonNode empty = api.get(viewer, path + "/preferences").body();
        assertThat(empty.get("instructions").isNull()).isTrue();
        long v = empty.get("version").asLong();
        Response set = api.patchJson(alice, path + "/preferences", Map.of("instructions", "  Keep it calm.\r\nThanks ",
                "version", v));
        assertThat(set.body().get("instructions").asString()).isEqualTo("Keep it calm.\nThanks");
        assertThat(api.patchJson(alice, path + "/preferences", Map.of("instructions", "y", "version", v)).problem())
                .isEqualTo("stale-version");
        long v2 = set.body().get("version").asLong();
        assertThat(api.patchJson(alice, path + "/preferences", Map.of("instructions", "x".repeat(2001),
                "version", v2)).fieldErrors()).containsEntry("/instructions", "TOO_LONG");
        assertThat(api.patchJson(alice, path + "/preferences", Map.of("instructions", "a\u0007b",
                "version", v2)).fieldErrors()).containsEntry("/instructions", "INVALID_CHARACTERS");
        Map<String, Object> clear = new HashMap<>();
        clear.put("instructions", null);
        clear.put("version", v2);
        assertThat(api.patchJson(alice, path + "/preferences", clear).body().get("instructions").isNull()).isTrue();

        Map<String, Object> ga = Map.of("type", "GUEST", "id", a.getFirst());
        Map<String, Object> gb = Map.of("type", "GUEST", "id", other);
        Response rule = api.postJson(alice, path + "/rules", Map.of("kind", "TOGETHER", "a", gb, "b", ga));
        assertThat(rule.status()).isEqualTo(201);
        assertThat(rule.raw().getHeader("Location")).endsWith("/seating/rules/" + rule.id());
        assertThat(rule.body().get("a").get("label").asString()).isNotBlank();
        assertThat(api.postJson(alice, path + "/rules", Map.of("kind", "APART", "a", ga, "b", gb)).problem())
                .as("one rule per pair, either order").isEqualTo("seating-rule-exists");
        assertThat(api.postJson(alice, path + "/rules", Map.of("kind", "APART", "a", ga, "b", ga)).fieldErrors())
                .containsEntry("/b", "DUPLICATE_VALUE");
        assertThat(api.postJson(alice, path + "/rules", Map.of("a", ga)).fieldErrors())
                .containsEntry("/kind", "REQUIRED").containsEntry("/b", "REQUIRED");
        assertThat(api.postJson(alice, path + "/rules", Map.of("kind", "APART", "a", ga,
                "b", Map.of("type", "GUEST", "id", UUID.randomUUID()))).problem()).isEqualTo("not-found");

        Response pin = api.postJson(alice, path + "/pins", Map.of("subject", ga, "tableId", t));
        assertThat(pin.status()).isEqualTo(201);
        assertThat(pin.body().get("tableNumber").asInt()).isEqualTo(1);
        assertThat(api.postJson(alice, path + "/pins", Map.of("subject", ga, "tableId", t)).problem())
                .isEqualTo("seating-rule-exists");
        assertThat(api.postJson(alice, path + "/pins", Map.of("subject", gb)).fieldErrors())
                .containsEntry("/tableId", "REQUIRED");
        assertThat(api.postJson(alice, path + "/pins", Map.of("subject", gb, "tableId", UUID.randomUUID()))
                .problem()).isEqualTo("not-found");

        JsonNode prefs = api.get(viewer, path + "/preferences").body();
        assertThat(prefs.get("rules")).hasSize(1);
        assertThat(prefs.get("pins")).hasSize(1);

        // A deleted guest takes its rules and pins along (GuestDeleted).
        assertThat(api.delete(alice, "/api/v1/weddings/" + wedding + "/guests/" + a.getFirst()).status())
                .isEqualTo(204);
        for (int i = 0; i < 100 && count("SELECT count(*) FROM seating.seating_rule WHERE wedding_id = ?",
                wedding) > 0; i++) {
            Thread.sleep(50);
        }
        assertThat(count("SELECT count(*) FROM seating.seating_rule WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM seating.seating_pin WHERE wedding_id = ?", wedding)).isZero();

        assertThat(api.delete(alice, path + "/rules/" + rule.id()).problem()).isEqualTo("not-found");
        assertThat(api.delete(alice, path + "/pins/" + pin.id()).problem()).isEqualTo("not-found");
    }

    // ---- roles and isolation ----------------------------------------------------------------------

    @Test
    void viewersReadAndOtherWeddingsSeeNothing() throws Exception {
        table(4);
        attendance.attending(household("A", 1, null));
        UUID id = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
        await(id);

        assertThat(api.postJson(viewer, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).status())
                .isEqualTo(403);
        assertThat(api.postJson(viewer, path + "/suggestions/" + id + "/apply", Map.of()).status()).isEqualTo(403);
        assertThat(api.delete(viewer, path + "/suggestions/" + id).status()).isEqualTo(403);
        assertThat(api.patchJson(viewer, path + "/preferences", Map.of("instructions", "x", "version", 0)).status())
                .isEqualTo(403);
        assertThat(api.get(viewer, path + "/suggestions/" + id).status()).isEqualTo(200);

        User mallory = api.signIn("mallory");
        UUID hers = api.createWedding(mallory).id();
        String herPath = "/api/v1/weddings/" + hers + "/seating";
        assertThat(api.get(mallory, herPath + "/suggestions/" + id).problem()).isEqualTo("not-found");
        assertThat(api.postJson(mallory, herPath + "/suggestions/" + id + "/apply", Map.of()).problem())
                .isEqualTo("not-found");
        assertThat(api.delete(mallory, herPath + "/suggestions/" + id).problem()).isEqualTo("not-found");
        assertThat(api.get(mallory, herPath + "/suggestions").body().get("items")).isEmpty();
        assertThat(api.get(mallory, path + "/suggestions/" + id).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM seating.seating_suggestion WHERE id = ? AND status = 'READY'", id))
                .isEqualTo(1);
    }

    // ---- concurrency (CONCURRENCY §4d) ------------------------------------------------------------

    /** Apply racing a manual seat for the same last seat: SEAT-4/5 hold either way, no deadlock. */
    @Test
    void applyRacingAManualAssignmentKeepsEverySeatingInvariant() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 8; round++) {
                setUp();
                UUID t = table(1);
                UUID drafted = household("A" + round, 1, null).getFirst();
                attendance.attending(List.of(drafted));
                UUID id = api.postJson(alice, path + "/suggestions", Map.of("mode", "FILL_EMPTY")).id();
                assertThat(await(id).get("status").asString()).isEqualTo("READY");
                UUID late = household("B" + round, 1, null).getFirst();
                attendance.attending(List.of(late));
                User bob = api.signIn("bob" + round);
                addMember(wedding, bob, "EDITOR");

                CyclicBarrier barrier = new CyclicBarrier(2);
                List<Callable<Response>> calls = List.of(
                        () -> {
                            barrier.await();
                            return api.postJson(alice, path + "/suggestions/" + id + "/apply", Map.of());
                        },
                        () -> {
                            barrier.await();
                            return api.postJson(bob, path + "/assignments", Map.of("guestId", late, "tableId", t));
                        });
                List<Response> results = new ArrayList<>();
                for (Future<Response> f : pool.invokeAll(calls, 30, TimeUnit.SECONDS)) {
                    results.add(f.get());
                }

                Response apply = results.get(0);
                Response manual = results.get(1);
                assertThat(apply.status()).as(apply.body().toString()).isEqualTo(200);
                if (manual.status() == 201) {
                    assertThat(apply.body().get("seated").asInt()).isZero();
                    assertThat(apply.body().get("skipped").get(0).get("reason").asString()).isEqualTo("NO_ROOM");
                } else {
                    assertThat(manual.problem()).isEqualTo("capacity-exceeded");
                    assertThat(apply.body().get("seated").asInt()).isEqualTo(1);
                }
                assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE table_id = ?", t)).isEqualTo(1);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------

    /** The fake AI's answer: every guest to seat at one table alias, with a note and a summary. */
    private AdvisorReply everyoneAt(AdvisorRequest request, String table) {
        JsonNode plan = plan(request);
        List<AdvisorReply.Assignment> seats = new ArrayList<>();
        plan.get("toSeat").forEach(g -> seats.add(new AdvisorReply.Assignment(g.get("id").asString(), table)));
        return new AdvisorReply(seats, List.of(), List.of(new AdvisorReply.TableNote(table, "K1 sit at " + table)),
                "Everyone at " + table + ".", new AdvisorReply.Usage("fake", 100, 50, 0, 0));
    }

    /** START_OVER: each household to the other of two tables. */
    private AdvisorReply swap(AdvisorRequest request) {
        JsonNode plan = plan(request);
        List<AdvisorReply.Assignment> seats = new ArrayList<>();
        plan.get("toSeat").forEach(g -> seats.add(new AdvisorReply.Assignment(g.get("id").asString(),
                g.get("household").asString().equals("H1") ? "T2" : "T1")));
        return new AdvisorReply(seats, List.of(), List.of(), "Swapped.", AdvisorReply.Usage.NONE);
    }

    private JsonNode plan(AdvisorRequest request) {
        String content = request.userContent();
        return json.readTree(content.substring(content.indexOf('{')));
    }

    private JsonNode get(UUID id) throws Exception {
        return api.get(viewer, path + "/suggestions/" + id).body();
    }

    private JsonNode await(UUID id) throws Exception {
        for (int i = 0; i < 200; i++) {
            JsonNode s = get(id);
            String status = s.get("status").asString();
            if (!status.equals("PENDING") && !status.equals("RUNNING")) {
                return s;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("still running: " + id);
    }

    private static Map<UUID, UUID> seats(JsonNode assignments) {
        Map<UUID, UUID> out = new HashMap<>();
        assignments.forEach(a -> out.put(UUID.fromString(a.get("guestId").asString()),
                UUID.fromString(a.get("tableId").asString())));
        return out;
    }

    private UUID table(int capacity) throws Exception {
        Response r = api.postJson(alice, path + "/tables", Map.of("capacity", capacity));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.id();
    }

    private void assign(UUID guest, UUID table) {
        try {
            Response r = api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
            assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** A household of adults with personal data the AI must never see (D-102). */
    private List<UUID> household(String name, int n, UUID tag) throws Exception {
        List<Map<String, Object>> members = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Map<String, Object> m = new HashMap<>(Map.of("firstName", "Guest" + i, "lastName", "Surname" + i,
                    "email", "guest" + i + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.com",
                    "phone", "+97250000000" + i, "notes", "Allergic to peanuts"));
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

    private static UUID householdOf(UUID guest) throws Exception {
        return UUID.fromString(WeddingApi.rows("SELECT household_id::text AS h FROM guest.guest WHERE id = ?", guest)
                .getFirst().get("h"));
    }
}
