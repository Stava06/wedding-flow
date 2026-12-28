package com.weddingflow.invitation.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.forceStatus;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.AfterEach;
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
import com.weddingflow.support.MutableClock;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-125 (amends D-54): the couple records a household's answer ({@code getRecordedRsvp},
 * {@code recordRsvp}, API.md §B6). EDITOR and OWNER only, the tenant from the membership, also
 * after the deadline, with a revoked link and with personal links (D-106); the history names the
 * member; the same {@code RsvpSubmitted} as a guest's save reaches seating; no confirmation email.
 */
class RecordRsvpIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    MutableClock clock;

    WeddingApi api;
    User owner;
    User editor;
    User viewer;
    UUID wedding;
    String path;
    UUID fish;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        editor = api.signIn("editor");
        viewer = api.signIn("viewer");
        wedding = api.createWedding(owner).id();
        addMember(wedding, editor, "EDITOR");
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding;
        fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    /** The phone answer after the deadline: saved, RESPONDED, "Recorded by", no email to the guests. */
    @Test
    void anEditorRecordsTheHouseholdsAnswersAfterTheDeadline() throws Exception {
        UUID household = household("The Levis", "levis@example.test", 1, "Dana", "Ori");
        String invitation = invitationId(household);
        update("UPDATE wedding.wedding SET rsvp_deadline = ? WHERE id = ?", LocalDate.now().plusDays(1), wedding);
        clock.advance(Duration.ofDays(3));

        Response form = api.get(editor, rsvp(invitation));
        assertThat(form.status()).as(String.valueOf(form.body())).isEqualTo(200);
        assertThat(form.raw().getHeader("Cache-Control")).contains("no-store");
        assertThat(form.body().get("closed").asBoolean()).isTrue();
        assertThat(form.body().get("scope").asString()).isEqualTo("HOUSEHOLD");
        assertThat(form.body().get("rsvpVersion").asLong()).isZero();
        assertThat(form.body().get("members")).hasSize(2);
        Map<String, String> ids = memberIds(form.body());

        Response saved = api.putJson(editor, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(ids.get("Dana"), true, fish, "No nuts"), answer(ids.get("Ori"), false, null, null)),
                "plusOnes", List.of(plusOne("Avi", true))));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);
        assertThat(saved.body().get("rsvpVersion").asLong()).isEqualTo(1);
        assertThat(saved.body().get("confirmationEmailSent").asBoolean()).isFalse();
        assertThat(saved.body().get("members")).hasSize(3);
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE household_id = ?", household)).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE kind = 'RSVP_CONFIRMATION' "
                + "AND content_ref = ?", household)).isZero();
        // A recorded save doesn't open the link: OPENED is the guest's own (INV-3).
        JsonNode view = api.get(owner, path + "/invitations/" + invitation).body();
        assertThat(view.get("displayState").asString()).isEqualTo("RESPONDED");
        assertThat(view.get("firstOpenedAt").isNull()).isTrue();
        assertThat(view.get("attendingCount").asInt()).isEqualTo(2);

        // RSVP-9: the history names the member who recorded it.
        JsonNode entry = api.get(owner, submissions(invitation)).body().get("items").get(0);
        assertThat(entry.get("recordedBy").get("userId").asString()).isEqualTo(editor.id().toString());
        assertThat(entry.get("recordedBy").get("displayName").asString()).isEqualTo("Name of editor");
        assertThat(entry.get("recordedBy").get("formerMember").asBoolean()).isFalse();
        assertThat(entry.get("personalGuestId").isNull()).isTrue();
        assertThat(entry.get("tokenGeneration").asInt()).isEqualTo(1);
        assertThat(rows("SELECT recorded_by_user_id FROM invitation.rsvp_submission WHERE invitation_id = ?",
                UUID.fromString(invitation)).getFirst().get("recorded_by_user_id")).isEqualTo(editor.id().toString());
        // D-57, D-67: the VIEWER's history still has no dietary notes; the recorder is shown to them too.
        Response viewed = api.get(viewer, submissions(invitation));
        assertThat(viewed.raw().getContentAsString()).doesNotContain("No nuts").contains("Name of editor");
    }

    /** A guest's own save stays "answered by the guest" (no recordedBy); a later recorded change shows the member. */
    @Test
    void aGuestsAnswerAndARecordedChangeAreToldApart() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String invitation = invitationId(household);
        String token = token(invitation);
        String dana = memberIds(guestGet(token).body()).get("Dana");
        assertThat(guestPut(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, null))))
                .status()).isEqualTo(200);

        Response recorded = api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 1,
                "answers", List.of(answer(dana, false, null, null))));
        assertThat(recorded.status()).as(String.valueOf(recorded.body())).isEqualTo(200);

        JsonNode items = api.get(owner, submissions(invitation)).body().get("items");
        assertThat(items.get(0).get("recordedBy").get("userId").asString()).isEqualTo(owner.id().toString());
        assertThat(items.get(1).get("recordedBy").isNull()).isTrue();
        // The guest's open form is now stale, as after any other save (CONCURRENCY §5).
        Response stale = guestPut(token, Map.of("rsvpVersion", 1, "answers", List.of(answer(dana, true, null, null))));
        assertThat(stale.problem()).isEqualTo("stale-rsvp");
    }

    /** Authorization: EDITOR and OWNER only; a VIEWER gets 403 on both; another wedding's member 404. */
    @Test
    void onlyEditorsAndOwnersMayRecordAndOnlyInTheirOwnWedding() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String invitation = invitationId(household);
        String dana = memberIds(api.get(owner, rsvp(invitation)).body()).get("Dana");
        Map<String, Object> body = Map.of("rsvpVersion", 0, "answers", List.of(answer(dana, true, null, null)));

        assertThat(api.get(viewer, rsvp(invitation)).status()).isEqualTo(403);
        Response forbidden = api.putJson(viewer, rsvp(invitation), body);
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE household_id = ?", household)).isZero();

        // Tenancy (TENANCY T3): a member of another wedding, through either wedding's path.
        User stranger = api.signIn("stranger");
        UUID other = api.createWedding(stranger).id();
        assertThat(api.putJson(stranger, rsvp(invitation), body).status()).isEqualTo(404);
        assertThat(api.get(stranger, rsvp(invitation)).status()).isEqualTo(404);
        String foreign = "/api/v1/weddings/" + other + "/invitations/" + invitation + "/rsvp";
        assertThat(api.putJson(stranger, foreign, body).status()).isEqualTo(404);
        assertThat(api.get(stranger, foreign).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM invitation.rsvp_response WHERE household_id = ?", household)).isZero();
        // An unknown invitation of the right wedding.
        assertThat(api.putJson(owner, path + "/invitations/" + UUID.randomUUID() + "/rsvp", body).status())
                .isEqualTo(404);

        assertThat(api.putJson(editor, rsvp(invitation), body).status()).isEqualTo(200);
    }

    /** Optimistic concurrency: the form's rsvpVersion, else 409 stale-rsvp with the current version. */
    @Test
    void aStaleFormIsRejected() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String invitation = invitationId(household);
        String dana = memberIds(api.get(owner, rsvp(invitation)).body()).get("Dana");
        assertThat(api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, true, null, null)))).status()).isEqualTo(200);

        Response stale = api.putJson(editor, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, false, null, null))));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.problem()).isEqualTo("stale-rsvp");
        assertThat(stale.body().get("currentRsvpVersion").asLong()).isEqualTo(1);
        assertThat(rows("SELECT attending FROM invitation.rsvp_response WHERE guest_id = ?", UUID.fromString(dana))
                .getFirst().get("attending")).isEqualTo("t");
        // A replay of the first save (same version) is refused too: no Idempotency-Key needed.
        assertThat(count("SELECT count(*) FROM invitation.rsvp_submission WHERE invitation_id = ?",
                UUID.fromString(invitation))).isEqualTo(1);
    }

    /** The public submit's validation applies as is (RSVP-3, RSVP-4). */
    @Test
    void theRsvpValidationApplies() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String invitation = invitationId(household);
        String dana = memberIds(api.get(owner, rsvp(invitation)).body()).get("Dana");

        Response invalid = api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, false, fish, "x")), "plusOnes", List.of(plusOne("Avi", true))));
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.fieldErrors()).containsEntry("/answers/0/mealOptionId", "ONLY_WHEN_ATTENDING")
                .containsEntry("/answers/0/dietaryNotes", "ONLY_WHEN_ATTENDING");
        Response tooMany = api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, true, null, null)), "plusOnes", List.of(plusOne("Avi", true))));
        assertThat(tooMany.fieldErrors()).containsEntry("/plusOnes", "TOO_MANY_PLUS_ONES");
        Response missing = api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 0, "answers", List.of()));
        assertThat(missing.problem()).isEqualTo("stale-rsvp");
    }

    /** D-106: with personal links on, the couple still answers for everyone; the adults' links see it. */
    @Test
    void aHouseholdWithPersonalLinksIsRecordedWhole() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana", "Ori");
        String invitation = invitationId(household);
        assertThat(api.putJson(owner, path + "/invitations/" + invitation + "/personal-links", Map.of("enabled", true))
                .status()).isEqualTo(200);
        Response form = api.get(owner, rsvp(invitation));
        assertThat(form.body().get("scope").asString()).isEqualTo("HOUSEHOLD");
        Map<String, String> ids = memberIds(form.body());
        String danaLink = personalToken(invitation, ids.get("Dana"));
        long danaVersion = guestGet(danaLink).body().get("rsvpVersion").asLong();

        Response saved = api.putJson(editor, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(ids.get("Dana"), true, null, null), answer(ids.get("Ori"), false, null, null))));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);

        JsonNode personal = guestGet(danaLink).body();
        assertThat(personal.get("rsvpVersion").asLong()).isGreaterThan(danaVersion);
        assertThat(personal.get("members").get(0).get("answer").get("attending").asBoolean()).isTrue();
        JsonNode entry = api.get(owner, submissions(invitation)).body().get("items").get(0);
        assertThat(entry.get("personalGuestId").isNull()).isTrue();
        assertThat(entry.get("recordedBy").get("userId").asString()).isEqualTo(editor.id().toString());
    }

    /** The link's state doesn't matter (revoked here); the wedding's does (INV-7); an erased household 409. */
    @Test
    void aRevokedLinkStillTakesARecordedAnswerButOnlyWhilePlanning() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String invitation = invitationId(household);
        String dana = memberIds(api.get(owner, rsvp(invitation)).body()).get("Dana");
        assertThat(api.postJson(owner, path + "/invitations/" + invitation + "/revoke", Map.of()).status())
                .isEqualTo(200);
        assertThat(api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, true, null, null)))).status()).isEqualTo(200);

        forceStatus(wedding, "COMPLETED");
        Response completed = api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 1,
                "answers", List.of(answer(dana, false, null, null))));
        assertThat(completed.status()).isEqualTo(409);
        assertThat(completed.problem()).isEqualTo("wedding-not-planning");
        assertThat(api.get(owner, rsvp(invitation)).status()).isEqualTo(200);
        forceStatus(wedding, "ARCHIVED");
        assertThat(api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 1,
                "answers", List.of(answer(dana, false, null, null)))).problem()).isEqualTo("wedding-archived");
    }

    @Test
    void anErasedHouseholdTakesNoRecordedAnswer() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String invitation = invitationId(household);
        String dana = memberIds(api.get(owner, rsvp(invitation)).body()).get("Dana");
        Response erased = api.postJson(owner, path + "/guests/" + dana + "/erasure", Map.of());
        assertThat(erased.status()).as(String.valueOf(erased.body())).isIn(200, 204);

        Response form = api.get(owner, rsvp(invitation));
        assertThat(form.status()).isEqualTo(409);
        assertThat(form.code()).isEqualTo("ANONYMIZED");
        Response put = api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 1,
                "answers", List.of(answer(dana, false, null, null))));
        assertThat(put.status()).isEqualTo(409);
        assertThat(put.code()).isEqualTo("ANONYMIZED");
    }

    /** A member who recorded and then left shows as a former member, without a name. */
    @Test
    void aFormerMembersEntryKeepsNoName() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String invitation = invitationId(household);
        String dana = memberIds(api.get(owner, rsvp(invitation)).body()).get("Dana");
        assertThat(api.putJson(editor, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, true, null, null)))).status()).isEqualTo(200);
        assertThat(api.delete(owner, path + "/members/" + editor.id()).status()).isEqualTo(204);

        Response history = api.get(owner, submissions(invitation));
        JsonNode by = history.body().get("items").get(0).get("recordedBy");
        assertThat(by.get("userId").asString()).isEqualTo(editor.id().toString());
        assertThat(by.get("formerMember").asBoolean()).isTrue();
        assertThat(by.get("displayName").isNull()).isTrue();
        assertThat(history.raw().getContentAsString()).doesNotContain("Name of editor");
    }

    /** D-15, US-07: a recorded decline flags the seat through the same durable RsvpSubmitted consumer. */
    @Test
    void aRecordedDeclineReachesSeatingLikeAGuestsOwn() throws Exception {
        UUID household = household("The Levis", null, 0, "Dana");
        String invitation = invitationId(household);
        String dana = memberIds(api.get(owner, rsvp(invitation)).body()).get("Dana");
        assertThat(api.putJson(owner, rsvp(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana, true, null, null)))).status()).isEqualTo(200);
        UUID table = api.postJson(owner, path + "/seating/tables", Map.of("name", "Family", "capacity", 8)).id();
        Response seated = api.postJson(owner, path + "/seating/assignments", Map.of("guestId", dana, "tableId", table));
        assertThat(seated.status()).as(String.valueOf(seated.body())).isEqualTo(201);

        assertThat(api.putJson(editor, rsvp(invitation), Map.of("rsvpVersion", 1,
                "answers", List.of(answer(dana, false, null, null)))).status()).isEqualTo(200);
        Instant deadline = Instant.now().plusSeconds(10);
        while (count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND needs_attention",
                UUID.fromString(dana)) == 0) {
            assertThat(Instant.now()).as("the RsvpSubmitted consumer flagged the seat").isBefore(deadline);
            Thread.sleep(50);
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private String rsvp(String invitation) {
        return path + "/invitations/" + invitation + "/rsvp";
    }

    private String submissions(String invitation) {
        return path + "/invitations/" + invitation + "/submissions";
    }

    private UUID household(String name, String email, int allowance, String... guests) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", name);
        body.put("plusOneAllowance", allowance);
        if (email != null) {
            body.put("contactEmail", email);
        }
        body.put("guests", java.util.Arrays.stream(guests).map(g -> Map.of("firstName", g, "ageGroup", "ADULT"))
                .toList());
        Response created = api.postJson(owner, path + "/households", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private String invitationId(UUID household) throws Exception {
        return api.get(owner, path + "/invitations?householdId=" + household).body().get("items").get(0).get("id")
                .asString();
    }

    private String token(String invitation) throws Exception {
        String url = api.postJson(owner, path + "/invitations/" + invitation + "/link", Map.of()).text("url");
        return url.substring(url.indexOf('#') + 1);
    }

    private String personalToken(String invitation, String guest) throws Exception {
        String url = api.postJson(owner, path + "/invitations/" + invitation + "/personal/" + guest + "/link", Map.of())
                .text("url");
        return url.substring(url.indexOf('#') + 1);
    }

    private static Map<String, String> memberIds(JsonNode page) {
        Map<String, String> ids = new HashMap<>();
        page.get("members").forEach(m -> ids.put(m.get("firstName").asString(), m.get("guestId").asString()));
        return ids;
    }

    private Response guestGet(String token) throws Exception {
        return guest(MockMvcRequestBuilders.get("/api/v1/public/rsvp"), token);
    }

    private Response guestPut(String token, Object body) throws Exception {
        return guest(MockMvcRequestBuilders.put("/api/v1/public/rsvp").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)), token);
    }

    private Response guest(MockHttpServletRequestBuilder request, String token) throws Exception {
        String ip = "10.88." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(1, 255);
        request.header("Authorization", "Invitation " + token);
        request.with(r -> {
            r.setRemoteAddr(ip);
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

    private static Map<String, Object> plusOne(String first, boolean attending) {
        Map<String, Object> plusOne = new LinkedHashMap<>();
        plusOne.put("firstName", first);
        plusOne.put("ageGroup", "ADULT");
        plusOne.put("attending", attending);
        return plusOne;
    }
}
