package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.app.AttentionReconciler;
import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-124 (owner, 2026-12-28, "Seat if room, else list"; PRD SEAT-36; CONCURRENCY §6a): a guest whose
 * answer becomes attending after their family was seated joins the family's table when it has a
 * free seat (a plus-one: the bringer's table), else waits unseated, counted on the dashboard. Never
 * over capacity (SEAT-5), infants only with family (D-111), a household with nobody seated isn't
 * late, a kept answer doesn't re-seat, a race with a move for the last seat, and tenancy.
 */
@ExtendWith(OutputCaptureExtension.class)
class LateAttendeesIT extends AbstractPostgresIT {

    private static final int ROUNDS = 15;
    private static final String SERVER = "00000000-0000-0000-0000-000000000000";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    @Autowired
    AttentionReconciler reconciler;

    @Autowired
    TenantContext tenant;

    @Autowired
    PlatformTransactionManager transactions;

    WeddingApi api;
    User alice;
    User bob;
    UUID wedding;
    String base;
    String path;
    String ip;
    ExecutorService pool;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        bob = api.signIn("bob");
        wedding = api.createWedding(alice).id();
        WeddingApi.addMember(wedding, bob, "EDITOR");
        base = "/api/v1/weddings/" + wedding;
        path = base + "/seating";
        ip = "10.78." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(1, 255);
        pool = Executors.newFixedThreadPool(4);
    }

    @AfterEach
    void tearDown() {
        pool.shutdownNow();
    }

    // ---- through the public RSVP and the durable consumer ------------------------------------------

    @Test
    void aGuestWhoSaysYesAfterTheirFamilyWasSeatedJoinsTheFamilysTable() throws Exception {
        Household levis = household("The Levis", 0, adult("Dana"), adult("Ori"));
        UUID t1 = table("One", 10);
        attendance.attending(List.of(levis.id("Dana")));
        assign(levis.id("Dana"), t1);

        rsvp(levis, Map.of("Dana", true, "Ori", true), List.of());
        awaitConsumer();

        assertThat(tableOf(levis.id("Ori"))).isEqualTo(t1);
        assertThat(rows("SELECT assigned_by_user_id::text AS by FROM seating.seat_assignment WHERE guest_id = ?",
                levis.id("Ori")).getFirst().get("by")).as("seated by the server").isEqualTo(SERVER);
        assertThat(dashboardSeating().get("waitingForSeat").asInt()).isZero();
    }

    @Test
    void aGuestWhoSaysYesWhenTheFamilysTableIsFullWaitsAndIsCounted() throws Exception {
        Household levis = household("The Levis", 0, adult("Dana"), adult("Ori"));
        Household other = household("The Others", 0, adult("Gil"));
        UUID t1 = table("One", 2);
        attendance.attending(List.of(levis.id("Dana"), other.id("Gil")));
        assign(levis.id("Dana"), t1);
        assign(other.id("Gil"), t1);

        rsvp(levis, Map.of("Dana", true, "Ori", true), List.of());
        awaitConsumer();

        assertThat(tableOf(levis.id("Ori"))).as("tables never go over capacity").isNull();
        assertThat(seatsTaken(t1)).isEqualTo(2);
        assertThat(dashboardSeating().get("waitingForSeat").asInt()).isEqualTo(1);
    }

    @Test
    void aPlusOneJoinsTheBringersTableEvenWhenMostOfTheFamilySitsElsewhere() throws Exception {
        Household levis = household("The Levis", 0, adultWithPlusOne("Dana"), adult("Ori"), adult("Maya"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        attendance.attending(List.of(levis.id("Dana"), levis.id("Ori"), levis.id("Maya")));
        assign(levis.id("Dana"), t2);
        assign(levis.id("Ori"), t1);
        assign(levis.id("Maya"), t1);

        rsvp(levis, Map.of("Dana", true, "Ori", true, "Maya", true), List.of(plusOne("Gal", levis.id("Dana"))));
        awaitConsumer();

        UUID gal = memberId(levis.id, "Gal");
        assertThat(tableOf(gal)).isEqualTo(t2);
    }

    @Test
    void keepingAnAttendingAnswerDoesNotSeatAgainAGuestTheCoupleUnseated() throws Exception {
        Household levis = household("The Levis", 0, adult("Dana"), adult("Ori"));
        UUID t1 = table("One", 10);
        attendance.attending(List.of(levis.id("Dana")));
        assign(levis.id("Dana"), t1);
        rsvp(levis, Map.of("Dana", true, "Ori", true), List.of());
        awaitConsumer();
        assertThat(tableOf(levis.id("Ori"))).isEqualTo(t1);

        assertThat(api.delete(alice, path + "/assignments/" + levis.id("Ori")).status()).isEqualTo(204);
        rsvp(levis, Map.of("Dana", true, "Ori", true), List.of());     // a meal change, say: still attending
        awaitConsumer();
        assertThat(tableOf(levis.id("Ori"))).as("not newly attending").isNull();
    }

    // ---- the rule, through the consumer's transaction ---------------------------------------------

    @Test
    void theTableWithMostOfTheFamilyWinsAndTiesGoToTheLowerNumber() throws Exception {
        Household cohens = household("The Cohens", 0, adult("A"), adult("B"), adult("C"), adult("D"), adult("E"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        UUID t3 = table("Three", 10);
        attending(cohens, "A", "B", "C");
        assign(cohens.id("A"), t1);
        assign(cohens.id("B"), t2);
        assign(cohens.id("C"), t2);
        late(cohens, "D");
        assertThat(tableOf(cohens.id("D"))).isEqualTo(t2);

        Household tie = household("The Ties", 0, adult("X"), adult("Y"), adult("Z"));
        attending(tie, "X", "Y");
        assign(tie.id("X"), t3);
        assign(tie.id("Y"), t1);
        late(tie, "Z");
        assertThat(tableOf(tie.id("Z"))).as("Table 1 has the lower number").isEqualTo(t1);
    }

    @Test
    void lateGuestsHeadingForOneTableAreSeatedTogetherOrWaitTogether() throws Exception {
        Household cohens = household("The Cohens", 0, adult("Dana"), adult("Avi"), adult("Noa"));
        Household other = household("The Others", 0, adult("Gil"));
        UUID t1 = table("One", 3);
        attending(cohens, "Dana");
        attendance.attending(List.of(other.id("Gil")));
        assign(cohens.id("Dana"), t1);
        assign(other.id("Gil"), t1);

        late(cohens, "Avi", "Noa");
        assertThat(tableOf(cohens.id("Avi"))).as("one free seat, two late guests: both wait").isNull();
        assertThat(tableOf(cohens.id("Noa"))).isNull();
        assertThat(seatsTaken(t1)).isEqualTo(2);
    }

    @Test
    void aSeatlessInfantJoinsAFullTableWithFamilyAndASeatedOneWaits() throws Exception {
        Household cohens = household("The Cohens", 0, adult("Dana"), infant("Baby", false), infant("Big", true));
        UUID t1 = table("One", 1);
        attending(cohens, "Dana");
        assign(cohens.id("Dana"), t1);

        late(cohens, "Baby");
        assertThat(tableOf(cohens.id("Baby"))).as("an infant without a seat needs none (D-19)").isEqualTo(t1);
        late(cohens, "Big");
        assertThat(tableOf(cohens.id("Big"))).as("an infant with a seat needs one").isNull();
        assertThat(attention()).isEmpty();
    }

    @Test
    void anInfantIsNeverSeatedWhereOnlyAnotherInfantOfTheFamilySits() throws Exception {
        Household cohens = household("The Cohens", 0, adult("Dana"), infant("Baby", false), infant("Twin", false));
        UUID t1 = table("One", 10);
        attending(cohens, "Dana", "Baby");
        assign(cohens.id("Dana"), t1);
        assign(cohens.id("Baby"), t1);
        assertThat(api.delete(alice, path + "/assignments/" + cohens.id("Dana")).status()).isEqualTo(204);
        assertThat(tableOf(cohens.id("Baby"))).as("D-111: the infant left with its parent").isNull();

        late(cohens, "Twin");
        assertThat(tableOf(cohens.id("Twin"))).as("nobody of the family is seated: not late").isNull();
    }

    @Test
    void aLateParentAndInfantJoinTheFamilyTogether() throws Exception {
        Household cohens = household("The Cohens", 0, adult("Grandma"), adult("Mom"), infant("Baby", true));
        UUID t1 = table("One", 3);
        attending(cohens, "Grandma");
        assign(cohens.id("Grandma"), t1);

        late(cohens, "Mom", "Baby");
        assertThat(tableOf(cohens.id("Mom"))).isEqualTo(t1);
        assertThat(tableOf(cohens.id("Baby"))).isEqualTo(t1);
        assertThat(seatsTaken(t1)).isEqualTo(3);
        assertThat(attention()).isEmpty();
    }

    @Test
    void aHouseholdWithNobodySeatedIsNotLate() throws Exception {
        Household cohens = household("The Cohens", 0, adult("Dana"), adult("Avi"));
        Household other = household("The Others", 0, adult("Gil"));
        UUID t1 = table("One", 10);
        attendance.attending(List.of(other.id("Gil")));
        assign(other.id("Gil"), t1);

        late(cohens, "Dana", "Avi");
        assertThat(tableOf(cohens.id("Dana"))).isNull();
        assertThat(tableOf(cohens.id("Avi"))).isNull();
    }

    @Test
    void aGuestWhoStillDoesNotAttendIsNotSeated() throws Exception {
        Household cohens = household("The Cohens", 0, adult("Dana"), adult("Avi"));
        UUID t1 = table("One", 10);
        attending(cohens, "Dana");
        assign(cohens.id("Dana"), t1);
        attendance.answer(cohens.id("Avi"), RsvpStatus.DECLINED);     // a later answer won meanwhile

        reconcile(cohens, List.of(cohens.id("Avi")), List.of(cohens.id("Avi")));
        assertThat(tableOf(cohens.id("Avi"))).isNull();
    }

    /** A late guest and a single move racing for a table's last seat: the table never overflows. */
    @Test
    void aLateGuestRacingAMoveForTheLastSeatNeverOverfillsTheTable(CapturedOutput output) throws Exception {
        UUID source = table("Source", 30);
        for (int round = 0; round < ROUNDS; round++) {
            UUID table = table("T" + round, 2);
            Household family = household("F" + round, 0, adult("F1"), adult("F2"));
            Household single = household("S" + round, 0, adult("S1"));
            attending(family, "F1");
            attendance.attending(List.of(single.id("S1")));
            assign(family.id("F1"), table);
            assign(single.id("S1"), source);
            attendance.answer(family.id("F2"), RsvpStatus.ATTENDING);

            List<Object> results = together(
                    () -> reconcile(family, List.of(family.id("F2")), List.of(family.id("F2"))),
                    () -> api.putJson(bob, path + "/assignments/" + single.id("S1"),
                            Map.of("tableId", table, "fromTableId", source)).status());

            assertThat(seatsTaken(table)).isEqualTo(2);
            boolean lateSeated = table.equals(tableOf(family.id("F2")));
            boolean moved = table.equals(tableOf(single.id("S1")));
            assertThat(lateSeated ^ moved).as("exactly one took the last seat (round %d)", round).isTrue();
            assertThat(results.get(1)).isEqualTo(moved ? 200 : 409);
        }
        assertThat(output.getAll()).doesNotContain("40P01", "deadlock detected");
    }

    @Test
    void anotherWeddingsHouseholdIsNeverSeatedAtThisWeddingsTables() throws Exception {
        Household cohens = household("The Cohens", 0, adult("Dana"), adult("Avi"));
        UUID t1 = table("One", 10);
        attending(cohens, "Dana");
        assign(cohens.id("Dana"), t1);

        User carol = api.signIn("carol");
        UUID theirs = api.createWedding(carol).id();
        attendance.answer(cohens.id("Avi"), RsvpStatus.ATTENDING);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tenant.callAs(WeddingId.of(theirs), () -> tx.execute(status -> reconciler.reconcile(WeddingId.of(theirs),
                HouseholdId.of(cohens.id), List.of(GuestId.of(cohens.id("Avi"))),
                Set.of(GuestId.of(cohens.id("Avi"))))));
        assertThat(tableOf(cohens.id("Avi"))).as("the other wedding sees none of it").isNull();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", theirs)).isZero();
        assertThat(api.get(carol, "/api/v1/weddings/" + theirs + "/dashboard").body().get("seating")
                .get("waitingForSeat").asInt()).isZero();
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

    private static Map<String, Object> adultWithPlusOne(String name) {
        return Map.of("firstName", name, "plusOneAllowance", 1);
    }

    private static Map<String, Object> infant(String name, boolean needsSeat) {
        return Map.of("firstName", name, "ageGroup", "INFANT", "needsSeat", needsSeat);
    }

    private static Map<String, Object> plusOne(String name, UUID bringer) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("firstName", name);
        p.put("ageGroup", "ADULT");
        p.put("attending", true);
        p.put("broughtByGuestId", bringer);
        return p;
    }

    /** A household; nobody's answer is scripted, so the stored answers (none yet) apply. */
    @SafeVarargs
    private Household household(String name, int pool, Map<String, Object>... members) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", name);
        body.put("plusOneAllowance", pool);
        body.put("guests", List.of(members));
        Response created = api.postJson(alice, base + "/households", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        Map<String, UUID> ids = new HashMap<>();
        created.body().get("members").forEach(m -> ids.put(m.get("firstName").asString(),
                UUID.fromString(m.get("id").asString())));
        return new Household(created.id(), ids);
    }

    private void attending(Household household, String... names) {
        for (String name : names) {
            attendance.answer(household.id(name), RsvpStatus.ATTENDING);
        }
    }

    /** The named members' answers became attending: the consumer's transaction, run directly. */
    private void late(Household household, String... names) {
        List<UUID> guests = new ArrayList<>();
        for (String name : names) {
            attendance.answer(household.id(name), RsvpStatus.ATTENDING);
            guests.add(household.id(name));
        }
        reconcile(household, guests, guests);
    }

    private int reconcile(Household household, List<UUID> listed, List<UUID> newlyAttending) {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        return tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> reconciler.reconcile(
                WeddingId.of(wedding), HouseholdId.of(household.id), listed.stream().map(GuestId::of).toList(),
                newlyAttending.stream().map(GuestId::of).toList())));
    }

    private UUID table(String name, int capacity) throws Exception {
        return api.postJson(alice, path + "/tables", Map.of("name", name, "capacity", capacity)).id();
    }

    private void assign(UUID guest, UUID table) throws Exception {
        Response r = api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
    }

    private UUID tableOf(UUID guest) throws Exception {
        List<Map<String, String>> seat = rows("SELECT table_id::text AS t FROM seating.seat_assignment WHERE guest_id = ?",
                guest);
        return seat.isEmpty() ? null : UUID.fromString(seat.getFirst().get("t"));
    }

    private static long seatsTaken(UUID table) throws Exception {
        return count("SELECT count(*) FILTER (WHERE takes_seat) FROM seating.seat_assignment WHERE table_id = ?",
                table);
    }

    private Map<String, String> attention() throws Exception {
        Map<String, String> items = new HashMap<>();
        api.get(alice, path + "/attention").body()
                .forEach(i -> items.put(i.get("guestId").asString(), i.get("reason").asString()));
        return items;
    }

    private JsonNode dashboardSeating() throws Exception {
        return api.get(alice, base + "/dashboard").body().get("seating");
    }

    private UUID memberId(UUID household, String first) throws Exception {
        for (JsonNode m : api.get(alice, base + "/households/" + household).body().get("members")) {
            if (m.get("firstName").asString().equals(first)) {
                return UUID.fromString(m.get("id").asString());
            }
        }
        throw new AssertionError("no member " + first);
    }

    /** A household-link save with the given answers (by first name) and new plus-ones. */
    private void rsvp(Household household, Map<String, Boolean> answers, List<Map<String, Object>> plusOnes)
            throws Exception {
        String invitation = api.get(alice, base + "/invitations?householdId=" + household.id).body().get("items")
                .get(0).get("id").asString();
        String url = api.postJson(alice, base + "/invitations/" + invitation + "/link", Map.of()).text("url");
        String token = url.substring(url.indexOf('#') + 1);
        Response page = public_(token, MockMvcRequestBuilders.get("/api/v1/public/rsvp"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (JsonNode m : page.body().get("members")) {
            if ("PLUS_ONE".equals(m.path("origin").asString(""))) {
                continue;
            }
            Boolean attending = answers.get(m.get("firstName").asString());
            list.add(Map.of("guestId", m.get("guestId").asString(), "attending", attending != null && attending));
        }
        Response saved = public_(token, MockMvcRequestBuilders.put("/api/v1/public/rsvp")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("rsvpVersion", page.body().get("rsvpVersion").asLong(),
                        "answers", list, "plusOnes", plusOnes))));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);
    }

    private Response public_(String token, MockHttpServletRequestBuilder request) throws Exception {
        request.header("Authorization", "Invitation " + token);
        request.with(r -> {
            r.setRemoteAddr(ip);
            return r;
        });
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString();
        return new Response(response.getStatus(), content.isEmpty() ? null : json.readTree(content), response);
    }

    /** Until the seating consumer has no incomplete publication left. */
    private static void awaitConsumer() throws Exception {
        Instant deadline = Instant.now().plusSeconds(10);
        while (count("SELECT count(*) FROM platform.event_publication WHERE completion_date IS NULL "
                + "AND listener_id LIKE '%SeatingRsvpListener%'") > 0) {
            assertThat(Instant.now()).as("the RsvpSubmitted consumer ran").isBefore(deadline);
            Thread.sleep(50);
        }
    }

    @SafeVarargs
    private List<Object> together(Callable<Object>... calls) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(calls.length);
        List<Future<Object>> futures = new ArrayList<>();
        for (Callable<Object> call : calls) {
            futures.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return call.call();
            }));
        }
        List<Object> results = new ArrayList<>();
        for (Future<Object> future : futures) {
            results.add(future.get(30, TimeUnit.SECONDS));
        }
        return results;
    }
}
