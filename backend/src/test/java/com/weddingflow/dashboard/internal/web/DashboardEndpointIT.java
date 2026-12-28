package com.weddingflow.dashboard.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.forceStatus;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Slice 7.7, the dashboard (API.md §B8; DSH-1…4, DSH-6, D-44): every figure against a hand-built
 * wedding, the invitation counts against the invitation list's display states, tenant isolation,
 * access, and correctness at the planning size (500 households, A-03). Answers and seats are
 * written directly (their own endpoints are covered by slices 7.5 and 7.8); the figures are read
 * only through the endpoint.
 */
class DashboardEndpointIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;
    User owner;
    User viewer;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        viewer = api.signIn("viewer");
        wedding = api.createWedding(owner).id();
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding;
    }

    @Test
    void anEmptyWeddingHasZeroesEverywhere() throws Exception {
        Response response = api.get(viewer, path + "/dashboard");
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.raw().getHeader("Cache-Control")).contains("no-store");
        JsonNode d = response.body();
        assertThat(Instant.parse(d.get("generatedAt").asString())).isBefore(Instant.now().plusSeconds(1));
        assertThat(ints(d.get("guests"))).containsExactly(entry("invited", 0), entry("attending", 0),
                entry("declined", 0), entry("noAnswer", 0));
        assertThat(ints(d.get("attendingByAgeGroup"))).containsOnly(entry("adult", 0), entry("child", 0),
                entry("infant", 0));
        assertThat(d.get("meals")).isEmpty();
        assertThat(d.get("attendingWithoutMeal").asInt()).isZero();
        assertThat(ints(d.get("households"))).containsOnly(entry("invited", 0), entry("responded", 0));
        assertThat(d.get("responseRate").asDouble()).isZero();
        assertThat(d.get("rsvpDeadline").isNull()).isTrue();
        assertThat(d.get("daysUntilDeadline").isNull()).isTrue();
        assertThat(ints(d.get("invitations"))).containsExactly(entry("NOT_SENT", 0), entry("SENDING", 0),
                entry("SENT", 0), entry("FAILED", 0), entry("OPENED", 0), entry("RESPONDED", 0), entry("REVOKED", 0));
        assertThat(ints(d.get("seating"))).containsOnly(entry("attendingSeated", 0), entry("attendingUnseated", 0),
                entry("needsAttention", 0), entry("seatsTaken", 0), entry("totalCapacity", 0),
                entry("waitingForSeat", 0));
    }

    /** DSH-1…4 and D-44 on a wedding where every figure differs, plus a second wedding that must not leak in. */
    @Test
    void everyFigureIsComputedFromTheSourceTables() throws Exception {
        UUID fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
        api.postJson(owner, path + "/meal-options", Map.of("name", "Pasta"));
        UUID beef = api.postJson(owner, path + "/meal-options", Map.of("name", "Beef")).id();

        Map<String, UUID> g = new HashMap<>();
        UUID levis = household("The Levis", g, "Dana:ADULT", "Ori:ADULT", "Maya:CHILD");
        UUID cohens = household("The Cohens", g, "Avi:ADULT", "Noa:INFANT");
        UUID mizrahis = household("The Mizrahis", g, "Ruth:ADULT");
        UUID peretz = household("The Peretz", g, "Gil:ADULT");
        household("The Bitons", g, "Shir:ADULT");

        answer(levis, g.get("Dana"), true, fish);
        answer(levis, g.get("Ori"), false, null);
        answer(levis, g.get("Maya"), true, null);
        answer(cohens, g.get("Avi"), true, beef);
        answer(cohens, g.get("Noa"), true, fish);
        answer(peretz, g.get("Gil"), false, null);
        update("UPDATE invitation.invitation SET first_opened_at = now(), last_responded_at = now() "
                + "WHERE wedding_id = ? AND household_id IN (?, ?, ?)", wedding, levis, cohens, peretz);
        update("UPDATE invitation.invitation SET first_opened_at = now() WHERE wedding_id = ? AND household_id = ?",
                wedding, mizrahis);
        assertThat(api.postJson(owner, path + "/invitations/" + invitationId(peretz) + "/revoke", Map.of()).status())
                .isEqualTo(200);
        // Retired after it was chosen: still listed, marked, with its count (DSH-2, WED-5).
        assertThat(api.delete(owner, path + "/meal-options/" + beef).status()).isEqualTo(204);

        UUID tableA = table("Table A", 10);
        table("Table B", 4);
        seat(tableA, g.get("Dana"), true, false);
        seat(tableA, g.get("Noa"), false, false);   // an infant without a seat (D-19)
        seat(tableA, g.get("Ori"), true, true);     // seated, then declined (D-15)

        String zone = rows("SELECT time_zone FROM wedding.wedding WHERE id = ?", wedding).getFirst().get("time_zone");
        LocalDate deadline = LocalDate.now(ZoneId.of(zone)).plusDays(12);
        update("UPDATE wedding.wedding SET rsvp_deadline = ? WHERE id = ?", deadline, wedding);

        // Another wedding of the same owner with answers and seats: none of it may show.
        User other = api.signIn("other");
        UUID otherWedding = api.createWedding(other).id();
        Response stranger = api.postJson(other, "/api/v1/weddings/" + otherWedding + "/households",
                Map.of("displayName", "Strangers", "guests", List.of(Map.of("firstName", "Zed"))));
        assertThat(stranger.status()).isEqualTo(201);

        JsonNode d = dashboard(viewer);
        assertThat(ints(d.get("guests"))).containsExactly(entry("invited", 8), entry("attending", 4),
                entry("declined", 2), entry("noAnswer", 2));
        assertThat(ints(d.get("attendingByAgeGroup"))).containsOnly(entry("adult", 2), entry("child", 1),
                entry("infant", 1));
        assertThat(d.get("meals")).hasSize(3);
        Map<String, String> meals = new LinkedHashMap<>();
        d.get("meals").forEach(m -> meals.put(m.get("name").asString(),
                m.get("count").asInt() + (m.get("retired").asBoolean() ? " retired" : "")));
        assertThat(meals).containsOnly(entry("Fish", "2"), entry("Pasta", "0"), entry("Beef", "1 retired"));
        assertThat(d.get("attendingWithoutMeal").asInt()).isEqualTo(1);
        assertThat(ints(d.get("households"))).containsOnly(entry("invited", 5), entry("responded", 3));
        assertThat(d.get("responseRate").asDouble()).isEqualTo(0.6);
        assertThat(d.get("rsvpDeadline").asString()).isEqualTo(deadline.toString());
        assertThat(d.get("daysUntilDeadline").asLong()).isEqualTo(12);
        assertThat(ints(d.get("invitations"))).containsOnly(entry("NOT_SENT", 1), entry("SENDING", 0),
                entry("SENT", 0), entry("FAILED", 0), entry("OPENED", 1), entry("RESPONDED", 2), entry("REVOKED", 1));
        assertThat(ints(d.get("seating"))).containsOnly(entry("attendingSeated", 2), entry("attendingUnseated", 2),
                entry("needsAttention", 1), entry("seatsTaken", 2), entry("totalCapacity", 14),
                // D-124: Maya waits (Dana, of the Levis, is seated); Avi doesn't (only an infant of his is).
                entry("waitingForSeat", 1));

        // J3: the chip counts are the invitation list's display states, counted.
        Map<String, Integer> listed = new HashMap<>();
        api.get(viewer, path + "/invitations").body().get("items")
                .forEach(i -> listed.merge(i.get("displayState").asString(), 1, Integer::sum));
        ints(d.get("invitations")).forEach((state, n) -> assertThat(listed.getOrDefault(state, 0)).as(state).isEqualTo(n));

        // After the deadline the count goes negative (UX §6.4 "passed 3 days ago").
        update("UPDATE wedding.wedding SET rsvp_deadline = ? WHERE id = ?", deadline.minusDays(15), wedding);
        assertThat(dashboard(viewer).get("daysUntilDeadline").asLong()).isEqualTo(-3);
    }

    @Test
    void onlyMembersMayReadItOnEveryStatus() throws Exception {
        User outsider = api.signIn("outsider");
        assertThat(api.get(outsider, path + "/dashboard").problem()).isEqualTo("not-found");
        assertThat(mvc.perform(MockMvcRequestBuilders.get(path + "/dashboard")).andReturn().getResponse().getStatus())
                .isEqualTo(401);
        forceStatus(wedding, "ARCHIVED");
        assertThat(api.get(viewer, path + "/dashboard").status()).isEqualTo(200);
    }

    /** A-03 planning size: 500 households and 1,000 guests from one CSV import, answered in bulk. */
    @Test
    void theFiguresAreRightAtFiveHundredHouseholds() throws Exception {
        UUID fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
        StringBuilder csv = new StringBuilder("household,first_name,age_group\n");
        for (int h = 0; h < 500; h++) {
            csv.append("House ").append(h).append(",Adult").append(h).append(",ADULT\n");
            csv.append("House ").append(h).append(",Kid").append(h).append(",CHILD\n");
        }
        Response upload = api.upload(owner, path + "/imports", csv.toString().getBytes(StandardCharsets.UTF_8));
        assertThat(upload.status()).as(String.valueOf(upload.body())).isEqualTo(201);
        Response commit = api.postJson(owner, path + "/imports/" + upload.id() + "/commit", Map.of("version", 0),
                Map.of("Idempotency-Key", "dashboard-500-" + UUID.randomUUID()));
        assertThat(commit.status()).as(String.valueOf(commit.body())).isEqualTo(200);

        // Every adult answers: the even households attend with fish, the odd ones decline; kids don't answer.
        update("""
                INSERT INTO invitation.rsvp_response (wedding_id, guest_id, household_id, attending, meal_option_id,
                                                      submission_id)
                SELECT g.wedding_id, g.id, g.household_id, (substring(g.first_name from 6)::int % 2 = 0),
                       CASE WHEN substring(g.first_name from 6)::int % 2 = 0 THEN ?::uuid END, uuidv7()
                  FROM guest.guest g WHERE g.wedding_id = ? AND g.age_group = 'ADULT'
                """, fish, wedding);
        update("UPDATE invitation.invitation SET last_responded_at = now() WHERE wedding_id = ?", wedding);

        long started = System.nanoTime();
        JsonNode d = dashboard(viewer);
        long millis = (System.nanoTime() - started) / 1_000_000;
        assertThat(ints(d.get("guests"))).containsExactly(entry("invited", 1000), entry("attending", 250),
                entry("declined", 250), entry("noAnswer", 500));
        assertThat(ints(d.get("attendingByAgeGroup"))).containsOnly(entry("adult", 250), entry("child", 0),
                entry("infant", 0));
        assertThat(d.get("meals").get(0).get("count").asInt()).isEqualTo(250);
        assertThat(ints(d.get("households"))).containsOnly(entry("invited", 500), entry("responded", 500));
        assertThat(d.get("responseRate").asDouble()).isEqualTo(1.0);
        assertThat(d.get("invitations").get("RESPONDED").asInt()).isEqualTo(500);
        assertThat(d.get("seating").get("attendingUnseated").asInt()).isEqualTo(250);
        // Generous bound (shared CI runner, MockMvc, first call): catches an N+1, not a 500 ms budget check.
        assertThat(millis).isLessThan(5_000);
    }

    private JsonNode dashboard(User user) throws Exception {
        Response response = api.get(user, path + "/dashboard");
        assertThat(response.status()).as(String.valueOf(response.body())).isEqualTo(200);
        return response.body();
    }

    /** Guests as "Name:AGE_GROUP"; records each guest's id by first name. */
    private UUID household(String name, Map<String, UUID> ids, String... guests) throws Exception {
        List<Map<String, Object>> members = java.util.Arrays.stream(guests).map(s -> {
            String[] parts = s.split(":");
            Map<String, Object> guest = new HashMap<>(Map.of("firstName", parts[0], "ageGroup", parts[1]));
            if (parts[1].equals("INFANT")) {
                guest.put("needsSeat", false);
            }
            return guest;
        }).toList();
        Response created = api.postJson(owner, path + "/households", Map.of("displayName", name, "guests", members));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        for (Map<String, String> row : rows("SELECT id, first_name FROM guest.guest WHERE household_id = ?",
                created.id())) {
            ids.put(row.get("first_name"), UUID.fromString(row.get("id")));
        }
        return created.id();
    }

    private void answer(UUID household, UUID guest, boolean attending, UUID meal) throws Exception {
        update("""
                INSERT INTO invitation.rsvp_response (wedding_id, guest_id, household_id, attending, meal_option_id,
                                                      submission_id)
                VALUES (?, ?, ?, ?, ?, uuidv7())
                """, wedding, guest, household, attending, meal);
    }

    private UUID invitationId(UUID household) throws Exception {
        return UUID.fromString(rows("SELECT id FROM invitation.invitation WHERE household_id = ?", household)
                .getFirst().get("id"));
    }

    private UUID table(String name, int capacity) throws Exception {
        Response created = api.postJson(owner, path + "/seating/tables", Map.of("name", name, "capacity", capacity));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private void seat(UUID table, UUID guest, boolean takesSeat, boolean flagged) throws Exception {
        update("""
                INSERT INTO seating.seat_assignment (wedding_id, plan_id, table_id, guest_id, takes_seat,
                       needs_attention, attention_reason, attention_since, assigned_by_user_id)
                SELECT t.wedding_id, t.plan_id, t.id, ?, ?, ?, CASE WHEN ? THEN 'DECLINED' END,
                       CASE WHEN ? THEN now() END, ?
                  FROM seating.seating_table t WHERE t.id = ?
                """, guest, takesSeat, flagged, flagged, flagged, owner.id(), table);
    }

    private static Map<String, Integer> ints(JsonNode object) {
        Map<String, Integer> values = new LinkedHashMap<>();
        object.properties().forEach(e -> values.put(e.getKey(), e.getValue().asInt()));
        return values;
    }

    private static Map.Entry<String, Integer> entry(String key, int value) {
        return Map.entry(key, value);
    }

    private static Map.Entry<String, String> entry(String key, String value) {
        return Map.entry(key, value);
    }
}
