package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.count;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.app.SeatingAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Seating reads the stored RSVP answers through {@code invitation}'s {@code RsvpQueries} (LLD
 * §3.4, §6.5): a guest who answered "attending" on the public RSVP page can be seated, a guest who
 * declined or didn't answer can't (SEAT-7), and a later decline flags the seat through the durable
 * {@code RsvpSubmitted} consumer (D-15, US-07). No answer is scripted: the test double falls
 * through to the production adapter for every guest here.
 */
class SeatingRsvpIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    List<SeatingAttendance> adapters;

    @Test
    void aGuestWhoAnsweredAttendingCanBeSeatedEndToEnd() throws Exception {
        assertThat(adapters).extracting(a -> a.getClass().getSimpleName()).contains("RsvpAttendance")
                .doesNotContain("NoAnswersYet");

        WeddingApi api = new WeddingApi(mvc, json);
        User owner = api.signIn("owner");
        UUID wedding = api.createWedding(owner).id();
        String path = "/api/v1/weddings/" + wedding;
        UUID levis = api.postJson(owner, path + "/households", Map.of("displayName", "The Levis",
                "guests", List.of(Map.of("firstName", "Dana"), Map.of("firstName", "Ori")))).id();
        UUID quiet = api.postJson(owner, path + "/households", Map.of("displayName", "The Quiet Ones",
                "guests", List.of(Map.of("firstName", "Ruth")))).id();
        UUID ruth = guestIds(api, owner, path, quiet).get("Ruth");

        String invitation = api.get(owner, path + "/invitations?householdId=" + levis).body().get("items").get(0)
                .get("id").asString();
        String url = api.postJson(owner, path + "/invitations/" + invitation + "/link", Map.of()).text("url");
        String token = url.substring(url.indexOf('#') + 1);
        String ip = "10.77." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(1, 255);

        Map<String, String> members = new HashMap<>();
        rsvp(token, ip, MockMvcRequestBuilders.get("/api/v1/public/rsvp")).body().get("members")
                .forEach(m -> members.put(m.get("firstName").asString(), m.get("guestId").asString()));
        Response saved = rsvp(token, ip, put(Map.of("rsvpVersion", 0, "answers", List.of(
                Map.of("guestId", members.get("Dana"), "attending", true),
                Map.of("guestId", members.get("Ori"), "attending", false)))));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);

        UUID table = api.postJson(owner, path + "/seating/tables", Map.of("name", "Family", "capacity", 8)).id();
        Response seated = api.postJson(owner, path + "/seating/assignments",
                Map.of("guestId", members.get("Dana"), "tableId", table));
        assertThat(seated.status()).as(String.valueOf(seated.body())).isEqualTo(201);
        assertThat(api.postJson(owner, path + "/seating/assignments", Map.of("guestId", members.get("Ori"),
                "tableId", table)).problem()).isEqualTo("guest-not-attending");
        assertThat(api.postJson(owner, path + "/seating/assignments", Map.of("guestId", ruth, "tableId", table))
                .problem()).isEqualTo("guest-not-attending");

        // The plan shows the stored answers (attending guests are placeable, the declined one isn't listed).
        Map<String, String> statuses = new HashMap<>();
        api.get(owner, path + "/seating").body().get("guests")
                .forEach(g -> statuses.put(g.get("guestId").asString(), g.get("rsvpStatus").asString()));
        assertThat(statuses).containsExactly(Map.entry(members.get("Dana"), "ATTENDING"));

        // D-15: Dana changes her answer to "not attending"; the durable consumer flags her seat.
        assertThat(rsvp(token, ip, put(Map.of("rsvpVersion", 1, "answers", List.of(
                Map.of("guestId", members.get("Dana"), "attending", false),
                Map.of("guestId", members.get("Ori"), "attending", false))))).status()).isEqualTo(200);
        UUID dana = UUID.fromString(members.get("Dana"));
        Instant deadline = Instant.now().plusSeconds(10);
        while (count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND needs_attention", dana) == 0) {
            assertThat(Instant.now()).as("the RsvpSubmitted consumer flagged the seat").isBefore(deadline);
            Thread.sleep(50);
        }
        JsonNode attention = api.get(owner, path + "/seating/attention").body();
        assertThat(attention).hasSize(1);
        assertThat(attention.get(0).get("guestId").asString()).isEqualTo(dana.toString());
    }

    private static Map<String, UUID> guestIds(WeddingApi api, User owner, String path, UUID household) throws Exception {
        Map<String, UUID> ids = new HashMap<>();
        api.get(owner, path + "/households/" + household).body().get("members")
                .forEach(m -> ids.put(m.get("firstName").asString(), UUID.fromString(m.get("id").asString())));
        return ids;
    }

    private MockHttpServletRequestBuilder put(Object body) {
        return MockMvcRequestBuilders.put("/api/v1/public/rsvp").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body));
    }

    private Response rsvp(String token, String ip, MockHttpServletRequestBuilder request) throws Exception {
        request.header("Authorization", "Invitation " + token);
        request.with(r -> {
            r.setRemoteAddr(ip);
            return r;
        });
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString();
        return new Response(response.getStatus(), content.isEmpty() ? null : json.readTree(content), response);
    }
}
