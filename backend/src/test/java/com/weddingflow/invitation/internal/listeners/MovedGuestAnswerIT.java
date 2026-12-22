package com.weddingflow.invitation.internal.listeners;

import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-100 (amends D-27; LLD §6.6, CONCURRENCY §7): a guest moved to another household keeps the
 * answer, now under the target household, with real answers given through the public RSVP. The
 * dashboard, the export, both households' public pages and the seating canvas all see it there.
 */
class MovedGuestAnswerIT extends AbstractPostgresIT {

    static final String RSVP = "/api/v1/public/rsvp";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;
    User owner;
    UUID wedding;
    String path;
    String ip;
    UUID fish;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        wedding = api.createWedding(owner).id();
        path = "/api/v1/weddings/" + wedding;
        ip = "10." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256) + "."
                + ThreadLocalRandom.current().nextInt(1, 255);
        fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
    }

    @Test
    void aMovedGuestKeepsTheAnswerInTheNewHousehold() throws Exception {
        UUID levis = household("The Levis", "Dana", "Ori");
        UUID cohens = household("The Cohens", "Avi");
        String levisToken = token(levis);
        String cohensToken = token(cohens);
        UUID dana = memberId(get(levisToken), "Dana");
        UUID ori = memberId(get(levisToken), "Ori");
        UUID avi = memberId(get(cohensToken), "Avi");
        assertThat(put(levisToken, 0, answer(dana, true, fish, "No nuts"), answer(ori, false, null, null)).status())
                .isEqualTo(200);
        JsonNode before = api.get(owner, path + "/dashboard").body();
        String historyBefore = history(levis);

        Response moved = moveGuest(dana, levis, cohens);
        assertThat(moved.status()).as(String.valueOf(moved.body())).isEqualTo(200);

        // The answer row now belongs to the target household, everything else as answered.
        Map<String, String> row = rows("""
                SELECT household_id::text AS h, attending::text AS a, meal_option_id::text AS m, dietary_notes AS n
                  FROM invitation.rsvp_response WHERE guest_id = ?""", dana).getFirst();
        assertThat(row).containsEntry("h", cohens.toString()).containsEntry("a", "true")
                .containsEntry("m", fish.toString()).containsEntry("n", "No nuts");
        assertThat(rsvpStatus(dana)).isEqualTo("ATTENDING");

        // The dashboard's counts are unchanged.
        JsonNode after = api.get(owner, path + "/dashboard").body();
        assertThat(after.get("guests")).isEqualTo(before.get("guests"));
        assertThat(after.get("meals")).isEqualTo(before.get("meals"));
        assertThat(after.get("attendingWithoutMeal")).isEqualTo(before.get("attendingWithoutMeal"));

        // The export shows the answer under the new household.
        assertThat(export()).contains("The Cohens,Dana,,ADULT,,,,,,,0,,,,,ATTENDING,Fish,No nuts,,MANUAL,0,");

        // The new household's link shows the answer; the old one no longer lists the guest.
        JsonNode cohensPage = get(cohensToken).body();
        JsonNode danaThere = member(cohensPage, dana);
        assertThat(danaThere.get("answer").get("attending").asBoolean()).isTrue();
        assertThat(danaThere.get("answer").get("mealOptionId").asString()).isEqualTo(fish.toString());
        assertThat(danaThere.get("answer").get("dietaryNotes").asString()).isEqualTo("No nuts");
        assertThat(member(cohensPage, avi).get("answer").isNull()).isTrue();
        JsonNode levisPage = get(levisToken).body();
        assertThat(levisPage.get("members")).hasSize(1);
        assertThat(member(levisPage, ori).get("answer").get("attending").asBoolean()).isFalse();

        // Both versions were bumped (open forms get stale-rsvp); the old household's history stays.
        assertThat(levisPage.get("rsvpVersion").asLong()).isEqualTo(2);
        assertThat(cohensPage.get("rsvpVersion").asLong()).isEqualTo(1);
        assertThat(put(levisToken, 1, answer(ori, true, fish, null)).problem()).isEqualTo("stale-rsvp");
        assertThat(history(levis)).isEqualTo(historyBefore);

        // The new household can answer for the guest; the next save keeps or changes it.
        assertThat(put(cohensToken, 1, answer(dana, true, fish, "No nuts"), answer(avi, true, fish, null)).status())
                .isEqualTo(200);
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE household_id = ?", cohens))
                .isEqualTo(2);
    }

    @Test
    void movingAGuestWithoutAnAnswerLeavesNoAnswer() throws Exception {
        UUID levis = household("The Levis", "Dana");
        UUID cohens = household("The Cohens", "Avi");
        UUID dana = memberId(get(token(levis)), "Dana");

        assertThat(moveGuest(dana, levis, cohens).status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE guest_id = ?", dana)).isZero();
        assertThat(rsvpStatus(dana)).isEqualTo("NO_ANSWER");
    }

    /** GST-9 is unchanged: a deleted guest still leaves no answer behind. */
    @Test
    void deletingAGuestStillDeletesTheAnswer() throws Exception {
        UUID levis = household("The Levis", "Dana", "Ori");
        String token = token(levis);
        UUID dana = memberId(get(token), "Dana");
        UUID ori = memberId(get(token), "Ori");
        assertThat(put(token, 0, answer(dana, true, fish, null), answer(ori, true, fish, null)).status())
                .isEqualTo(200);

        assertThat(api.delete(owner, path + "/guests/" + dana).status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE guest_id = ?", dana)).isZero();
    }

    /**
     * Seating (SEAT-7, D-15, D-100): a moved attending guest can be seated with the new household,
     * a seated one keeps the seat unflagged, and the canvas lists the household's members who
     * haven't answered (not placeable) but not its declined ones.
     */
    @Test
    void seatingSeesTheMovedGuestAsAttendingInTheNewHousehold() throws Exception {
        UUID levis = household("The Levis", "Dana", "Ori", "Maya");
        UUID cohens = household("The Cohens", "Avi", "Rina");
        String levisToken = token(levis);
        String cohensToken = token(cohens);
        UUID dana = memberId(get(levisToken), "Dana");
        UUID ori = memberId(get(levisToken), "Ori");
        UUID maya = memberId(get(levisToken), "Maya");
        UUID avi = memberId(get(cohensToken), "Avi");
        UUID rina = memberId(get(cohensToken), "Rina");
        assertThat(put(levisToken, 0, answer(dana, true, fish, null), answer(ori, true, fish, null),
                answer(maya, true, fish, null)).status()).isEqualTo(200);
        assertThat(put(cohensToken, 0, answer(avi, true, fish, null), answer(rina, false, null, null)).status())
                .isEqualTo(200);
        // Added after the household answered: no answer yet.
        UUID tom = api.postJson(owner, path + "/guests", Map.of("householdId", cohens, "firstName", "Tom")).id();
        UUID table = api.postJson(owner, path + "/seating/tables", Map.of("name", "Family", "capacity", 10)).id();
        assertThat(api.postJson(owner, path + "/seating/assignments", Map.of("guestId", ori, "tableId", table))
                .status()).isEqualTo(201);

        assertThat(moveGuests(levis, cohens, dana, ori).status()).isEqualTo(200);

        JsonNode plan = api.get(owner, path + "/seating").body();
        JsonNode danaOnCanvas = seatingGuest(plan, dana);
        assertThat(danaOnCanvas.get("householdId").asString()).isEqualTo(cohens.toString());
        assertThat(danaOnCanvas.get("rsvpStatus").asString()).isEqualTo("ATTENDING");
        assertThat(seatingGuest(plan, tom).get("rsvpStatus").asString()).isEqualTo("NO_ANSWER");
        assertThat(has(plan, rina)).as("declined and unseated: not on the canvas").isFalse();
        assertThat(seatingGuest(plan, ori).get("tableId").asString()).isEqualTo(table.toString());

        // The moved attending guest is seated with the new household; the seated one is not flagged.
        assertThat(api.postJson(owner, path + "/seating/assignments", Map.of("guestId", dana, "tableId", table))
                .status()).isEqualTo(201);
        assertThat(api.postJson(owner, path + "/seating/assignments", Map.of("guestId", avi, "tableId", table))
                .status()).isEqualTo(201);
        assertThat(api.postJson(owner, path + "/seating/assignments", Map.of("guestId", tom, "tableId", table))
                .problem()).as("SEAT-7: still waiting for an answer").isEqualTo("guest-not-attending");
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ? AND needs_attention",
                wedding)).isZero();
        assertThat(api.get(owner, path + "/seating/attention").body()).isEmpty();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private UUID household(String name, String... guests) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", name);
        body.put("guests", java.util.Arrays.stream(guests).map(g -> Map.of("firstName", g)).toList());
        Response created = api.postJson(owner, path + "/households", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private Response moveGuest(UUID guest, UUID from, UUID to) throws Exception {
        return moveGuests(from, to, guest);
    }

    private Response moveGuests(UUID from, UUID to, UUID... guests) throws Exception {
        List<Map<String, Object>> items = new ArrayList<>();
        for (UUID g : guests) {
            long version = api.get(owner, path + "/guests/" + g).body().get("version").asLong();
            items.add(Map.of("id", g, "version", version, "fromHouseholdId", from));
        }
        return api.postJson(owner, path + "/guests/move", Map.of("targetHouseholdId", to, "guests", items));
    }

    /** The guest's RSVP status as the guest list shows it (G-1). */
    private String rsvpStatus(UUID guest) throws Exception {
        for (JsonNode item : api.get(owner, path + "/guests?size=100").body().get("items")) {
            if (item.get("id").asString().equals(guest.toString())) {
                return item.get("rsvpStatus").asString();
            }
        }
        throw new AssertionError("not listed: " + guest);
    }

    private String history(UUID household) throws Exception {
        String invitation = invitationOf(household).get("id").asString();
        return api.get(owner, path + "/invitations/" + invitation + "/submissions").raw().getContentAsString();
    }

    private JsonNode invitationOf(UUID household) throws Exception {
        return api.get(owner, path + "/invitations?householdId=" + household).body().get("items").get(0);
    }

    private String token(UUID household) throws Exception {
        String url = api.postJson(owner, path + "/invitations/" + invitationOf(household).get("id").asString() + "/link",
                Map.of()).text("url");
        return url.substring(url.indexOf('#') + 1);
    }

    private List<String> export() throws Exception {
        Response response = api.get(owner, path + "/exports/guests.csv");
        assertThat(response.status()).isEqualTo(200);
        return List.of(new String(response.raw().getContentAsByteArray(), StandardCharsets.UTF_8).split("\r\n"));
    }

    private Response get(String token) throws Exception {
        return perform(MockMvcRequestBuilders.get(RSVP), token);
    }

    @SafeVarargs
    private Response put(String token, long version, Map<String, Object>... answers) throws Exception {
        return perform(MockMvcRequestBuilders.put(RSVP).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("rsvpVersion", version, "answers", List.of(answers),
                        "plusOnes", List.of()))), token);
    }

    private Response perform(MockHttpServletRequestBuilder request, String token) throws Exception {
        request.header("Authorization", "Invitation " + token);
        String address = ip;
        request.with(r -> {
            r.setRemoteAddr(address);
            return r;
        });
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString();
        return new Response(response.getStatus(), content.isEmpty() ? null : json.readTree(content), response);
    }

    private static Map<String, Object> answer(UUID guestId, boolean attending, UUID meal, String notes) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("guestId", guestId.toString());
        answer.put("attending", attending);
        if (meal != null) {
            answer.put("mealOptionId", meal);
        }
        if (notes != null) {
            answer.put("dietaryNotes", notes);
        }
        return answer;
    }

    private static UUID memberId(Response page, String firstName) {
        for (JsonNode m : page.body().get("members")) {
            if (m.get("firstName").asString().equals(firstName)) {
                return UUID.fromString(m.get("guestId").asString());
            }
        }
        throw new AssertionError("no member " + firstName);
    }

    private static JsonNode member(JsonNode page, UUID guest) {
        for (JsonNode m : page.get("members")) {
            if (m.get("guestId").asString().equals(guest.toString())) {
                return m;
            }
        }
        throw new AssertionError("not a member: " + guest);
    }

    private static boolean has(JsonNode plan, UUID guest) {
        for (JsonNode g : plan.get("guests")) {
            if (g.get("guestId").asString().equals(guest.toString())) {
                return true;
            }
        }
        return false;
    }

    private static JsonNode seatingGuest(JsonNode plan, UUID guest) {
        for (JsonNode g : plan.get("guests")) {
            if (g.get("guestId").asString().equals(guest.toString())) {
                return g;
            }
        }
        throw new AssertionError("not on the canvas: " + guest);
    }
}
