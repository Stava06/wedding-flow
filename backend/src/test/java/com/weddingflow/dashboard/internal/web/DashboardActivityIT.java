package com.weddingflow.dashboard.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.forceStatus;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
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
 * DSH-5, recent RSVP activity ({@code getDashboardActivity}, API.md §B8): the summary of real
 * public-RSVP submissions, ordering and paging across households, tenant isolation, scrubbed
 * entries, personal links (D-106) and access. No dietary notes, meal ids or plus-one names reach
 * any role (D-57, D-67).
 */
class DashboardActivityIT extends AbstractPostgresIT {

    static final String RSVP = "/api/v1/public/rsvp";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;
    User owner;
    User viewer;
    UUID wedding;
    String path;
    String ip;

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
    }

    @Test
    void anEmptyWeddingHasNoActivity() throws Exception {
        Response response = api.get(viewer, path + "/dashboard/activity");
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.raw().getHeader("Cache-Control")).contains("no-store");
        assertThat(response.body().get("items")).isEmpty();
        assertThat(response.body().get("totalItems").asLong()).isZero();
        assertThat(response.body().get("size").asInt()).isEqualTo(20);
    }

    /** Two real submissions: a first answer with a plus-one, then an edit; newest first, counts only. */
    @Test
    void realSubmissionsAreSummarisedNewestFirstWithoutNotesOrNames() throws Exception {
        UUID fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
        UUID pasta = api.postJson(owner, path + "/meal-options", Map.of("name", "Pasta")).id();
        UUID levis = household("The Levis", 1, "Dana", "Ori");
        String token = token(levis);
        JsonNode form = rsvp(MockMvcRequestBuilders.get(RSVP), token).body();
        Map<String, String> ids = new HashMap<>();
        form.get("members").forEach(m -> ids.put(m.get("firstName").asString(), m.get("guestId").asString()));

        Response first = put(token, Map.of("rsvpVersion", 0,
                "answers", List.of(answer(ids.get("Dana"), true, fish, "No nuts please"),
                        answer(ids.get("Ori"), false, null, null)),
                "plusOnes", List.of(plusOne("Avishai", true, pasta))));
        assertThat(first.status()).as(String.valueOf(first.body())).isEqualTo(200);
        Response second = put(token, Map.of("rsvpVersion", 1,
                "answers", List.of(answer(ids.get("Dana"), true, fish, "No nuts please"),
                        answer(ids.get("Ori"), true, fish, null)),
                "plusOnes", List.of()));
        assertThat(second.status()).as(String.valueOf(second.body())).isEqualTo(200);

        String invitation = api.get(owner, path + "/invitations?householdId=" + levis).body().get("items").get(0)
                .get("id").asString();
        for (User user : List.of(owner, viewer)) {
            Response response = api.get(user, path + "/dashboard/activity");
            assertThat(response.status()).isEqualTo(200);
            JsonNode items = response.body().get("items");
            assertThat(items).hasSize(2);
            assertThat(response.body().get("totalItems").asLong()).isEqualTo(2);
            JsonNode edit = items.get(0);
            assertThat(edit.get("householdName").asString()).isEqualTo("The Levis");
            assertThat(edit.get("householdId").asString()).isEqualTo(levis.toString());
            assertThat(edit.get("invitationId").asString()).isEqualTo(invitation);
            assertThat(edit.get("personalGuestId").isNull()).isTrue();
            assertThat(edit.get("personName").isNull()).isTrue();
            assertThat(ints(edit.get("changes"))).containsOnly(entry("attending", 1), entry("declined", 0),
                    entry("plusOnesAdded", 0), entry("plusOnesRemoved", 1), entry("mealChanges", 1));
            assertThat(ints(items.get(1).get("changes"))).containsOnly(entry("attending", 2), entry("declined", 1),
                    entry("plusOnesAdded", 1), entry("plusOnesRemoved", 0), entry("mealChanges", 2));
            assertThat(OffsetDateTime.parse(edit.get("submittedAt").asString()))
                    .isAfterOrEqualTo(OffsetDateTime.parse(items.get(1).get("submittedAt").asString()));
            // D-57, D-67: no notes for any role, and no plus-one names or meal ids either.
            assertThat(response.raw().getContentAsString()).doesNotContain("No nuts").doesNotContain("Avishai")
                    .doesNotContain(fish.toString()).doesNotContain(pasta.toString());
        }
    }

    /** Ordering across households (time, then id), offset paging, and another wedding's rows kept out. */
    @Test
    void entriesAreOrderedAndPagedAcrossHouseholdsOfThisWeddingOnly() throws Exception {
        UUID a = household("House A", 0, "Ann");
        UUID b = household("House B", 0, "Ben");
        UUID c = household("House C", 0, "Cal");
        OffsetDateTime t = OffsetDateTime.of(2026, 12, 1, 12, 0, 0, 0, ZoneOffset.UTC);
        UUID oldest = submission(a, t, "[]", null);
        UUID middle = submission(b, t.plusMinutes(5), "[]", null);
        UUID tieLow = submission(c, t.plusMinutes(10), "[]", null);
        UUID tieHigh = submission(a, t.plusMinutes(10), "[]", null);
        UUID newest = submission(b, t.plusMinutes(20), "[]", null);
        List<UUID> expected = new ArrayList<>(List.of(newest, tieLow, tieHigh, middle, oldest));
        // The same instant is ordered by id, descending (PostgreSQL compares uuids bytewise, as their text sorts).
        if (tieLow.toString().compareTo(tieHigh.toString()) > 0) {
            expected.set(1, tieLow);
            expected.set(2, tieHigh);
        } else {
            expected.set(1, tieHigh);
            expected.set(2, tieLow);
        }

        // Another wedding, with newer activity: none of it may show.
        User other = api.signIn("other");
        UUID otherWedding = api.createWedding(other).id();
        Response stranger = api.postJson(other, "/api/v1/weddings/" + otherWedding + "/households",
                Map.of("displayName", "Strangers", "guests", List.of(Map.of("firstName", "Zed"))));
        assertThat(stranger.status()).isEqualTo(201);
        update("""
                INSERT INTO invitation.rsvp_submission (id, wedding_id, invitation_id, submitted_at, token_generation,
                                                        rsvp_version_after, changes)
                SELECT uuidv7(), i.wedding_id, i.id, ?, 1, 1, '[]'::jsonb FROM invitation.invitation i
                 WHERE i.household_id = ?
                """, t.plusHours(1), stranger.id());

        List<String> all = new ArrayList<>();
        for (int page = 0; page < 3; page++) {
            Response response = api.get(viewer, path + "/dashboard/activity?size=2&page=" + page);
            assertThat(response.status()).isEqualTo(200);
            assertThat(response.body().get("totalItems").asLong()).isEqualTo(5);
            assertThat(response.body().get("page").asInt()).isEqualTo(page);
            response.body().get("items").forEach(i -> all.add(i.get("submissionId").asString()));
        }
        assertThat(all).containsExactlyElementsOf(expected.stream().map(UUID::toString).toList());
        assertThat(api.get(viewer, path + "/dashboard/activity?page=3&size=2").body().get("items")).isEmpty();
        JsonNode first = api.get(viewer, path + "/dashboard/activity").body().get("items").get(0);
        assertThat(first.get("householdName").asString()).isEqualTo("House B");
        assertThat(ints(first.get("changes"))).containsOnly(entry("attending", 0), entry("declined", 0),
                entry("plusOnesAdded", 0), entry("plusOnesRemoved", 0), entry("mealChanges", 0));
    }

    /** PRV-3: a scrubbed entry stays in the feed without its summary; a personal link names its person (D-106). */
    @Test
    void scrubbedEntriesHaveNoChangesAndPersonalLinksNameThePerson() throws Exception {
        UUID household = household("The Cohens", 0, "Avi", "Noa");
        UUID avi = UUID.fromString(rows("SELECT id FROM guest.guest WHERE household_id = ? AND first_name = 'Avi'",
                household).getFirst().get("id"));
        OffsetDateTime t = OffsetDateTime.of(2026, 12, 2, 9, 0, 0, 0, ZoneOffset.UTC);
        String declined = "[{\"guestId\": \"" + avi + "\", \"field\": \"attending\", \"from\": null, \"to\": \"false\"}]";
        UUID scrubbed = submission(household, t, declined, null);
        update("UPDATE invitation.rsvp_submission SET scrubbed_at = now() WHERE id = ?", scrubbed);
        submission(household, t.plusMinutes(1), declined, avi);

        JsonNode items = api.get(viewer, path + "/dashboard/activity").body().get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("personalGuestId").asString()).isEqualTo(avi.toString());
        assertThat(items.get(0).get("personName").asString()).isEqualTo("Avi");
        assertThat(ints(items.get(0).get("changes"))).containsEntry("declined", 1);
        assertThat(items.get(1).get("submissionId").asString()).isEqualTo(scrubbed.toString());
        assertThat(items.get(1).get("changes").isNull()).isTrue();
        assertThat(items.get(1).get("householdName").asString()).isEqualTo("The Cohens");
    }

    @Test
    void onlyMembersMayReadItAndThePageIsValidated() throws Exception {
        User outsider = api.signIn("outsider");
        assertThat(api.get(outsider, path + "/dashboard/activity").problem()).isEqualTo("not-found");
        assertThat(mvc.perform(MockMvcRequestBuilders.get(path + "/dashboard/activity")).andReturn().getResponse()
                .getStatus()).isEqualTo(401);
        for (String query : List.of("size=0", "size=101", "page=-1")) {
            Response bad = api.get(viewer, path + "/dashboard/activity?" + query);
            assertThat(bad.status()).as(query).isEqualTo(400);
            assertThat(bad.problem()).isEqualTo("validation-failed");
        }
        forceStatus(wedding, "ARCHIVED");
        assertThat(api.get(viewer, path + "/dashboard/activity").status()).isEqualTo(200);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private UUID household(String name, int allowance, String... guests) throws Exception {
        Response created = api.postJson(owner, path + "/households", Map.of("displayName", name,
                "plusOneAllowance", allowance,
                "guests", java.util.Arrays.stream(guests).map(g -> Map.of("firstName", g)).toList()));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private UUID submission(UUID household, OffsetDateTime at, String changes, UUID personalGuest) throws Exception {
        UUID id = UUID.randomUUID();
        update("""
                INSERT INTO invitation.rsvp_submission (id, wedding_id, invitation_id, submitted_at, token_generation,
                                                        rsvp_version_after, changes, personal_guest_id)
                SELECT ?, i.wedding_id, i.id, ?, 1, 1, ?::jsonb, ? FROM invitation.invitation i
                 WHERE i.household_id = ?
                """, id, at, changes, personalGuest, household);
        return id;
    }

    private String token(UUID household) throws Exception {
        String invitation = api.get(owner, path + "/invitations?householdId=" + household).body().get("items").get(0)
                .get("id").asString();
        String url = api.postJson(owner, path + "/invitations/" + invitation + "/link", Map.of()).text("url");
        return url.substring(url.indexOf('#') + 1);
    }

    private Response put(String token, Object body) throws Exception {
        return rsvp(MockMvcRequestBuilders.put(RSVP).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)), token);
    }

    private Response rsvp(MockHttpServletRequestBuilder request, String token) throws Exception {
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

    private static Map<String, Object> plusOne(String first, boolean attending, UUID meal) {
        Map<String, Object> plusOne = new LinkedHashMap<>();
        plusOne.put("firstName", first);
        plusOne.put("ageGroup", "ADULT");
        plusOne.put("attending", attending);
        plusOne.put("mealOptionId", meal);
        return plusOne;
    }

    private static Map<String, Integer> ints(JsonNode object) {
        Map<String, Integer> values = new LinkedHashMap<>();
        object.properties().forEach(e -> values.put(e.getKey(), e.getValue().asInt()));
        return values;
    }

    private static Map.Entry<String, Integer> entry(String key, int value) {
        return Map.entry(key, value);
    }
}
