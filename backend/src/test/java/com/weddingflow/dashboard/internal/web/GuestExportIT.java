package com.weddingflow.dashboard.internal.web;

import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * GST-7: the guest-list export's read-only RSVP and seating columns ({@code rsvp_status},
 * {@code meal}, {@code dietary_notes}, {@code table}) filled from {@code RsvpQueries.answersForExport},
 * the wedding's meal options and {@code SeatingQueries.tableNames}. Answers and seats are written
 * directly (their own endpoints are covered by slices 7.5 and 7.8); the file is read only through
 * the endpoint.
 */
class GuestExportIT extends AbstractPostgresIT {

    private static final String HEADER = "household,first_name,last_name,age_group,needs_seat,email,phone,tags,"
            + "household_email,household_phone,plus_one_allowance,notes,side,relation,closeness,rsvp_status,meal,"
            + "dietary_notes,table,origin,"
            + "guest_plus_one_allowance,brought_by";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;
    User owner;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        wedding = api.createWedding(owner).id();
        path = "/api/v1/weddings/" + wedding;
    }

    @Test
    void attendingDeclinedAndUnansweredGuestsGetTheirColumns() throws Exception {
        UUID fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
        UUID beef = api.postJson(owner, path + "/meal-options", Map.of("name", "Beef")).id();
        Map<String, UUID> g = new HashMap<>();
        UUID levis = household("The Levis", g, "Dana", "Ori", "Maya");
        household("The Cohens", g, "Avi");

        answer(wedding, levis, g.get("Dana"), true, fish, "No nuts");
        answer(wedding, levis, g.get("Ori"), false, null, null);
        answer(wedding, levis, g.get("Maya"), true, beef, "=1+2");   // a formula in the notes
        // Retired after it was chosen: the answer keeps its name (WED-5).
        assertThat(api.delete(owner, path + "/meal-options/" + beef).status()).isEqualTo(204);
        UUID head = table("Head table");
        seat(head, g.get("Dana"));
        seat(table("-Garden"), g.get("Avi"));                          // a formula-looking table name
        // D-97/D-98: the column is "Table <number> · <effective name>"; an automatic name follows the household.
        UUID auto = api.postJson(owner, path + "/seating/tables", Map.of("capacity", 8)).id();
        seat(auto, g.get("Maya"));

        List<String> lines = export();
        assertThat(lines.getFirst()).isEqualTo("\uFEFF" + HEADER);   // the BOM stays (D-72)
        assertThat(lines.subList(1, lines.size())).containsExactly(
                "The Cohens,Avi,,ADULT,,,,,,,0,,,,,NO_ANSWER,,,Table 2 · -Garden,MANUAL,0,",
                "The Levis,Dana,,ADULT,,,,,,,0,,,,,ATTENDING,Fish,No nuts,Table 1 · Head table,MANUAL,0,",
                "The Levis,Maya,,ADULT,,,,,,,0,,,,,ATTENDING,Beef,'=1+2,Table 3 · The Levis,MANUAL,0,",
                "The Levis,Ori,,ADULT,,,,,,,0,,,,,DECLINED,,,,MANUAL,0,");
    }

    /** PRV-3: an erased guest keeps attendance and meal (aggregates) but not the notes or the name. */
    @Test
    void anErasedGuestKeepsTheAnswerButNotTheNotes() throws Exception {
        UUID fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
        Map<String, UUID> g = new HashMap<>();
        UUID levis = household("The Levis", g, "Dana", "Ori");
        answer(wedding, levis, g.get("Dana"), true, fish, "Allergic to sesame");
        seat(table("Window"), g.get("Dana"));

        assertThat(api.postJson(owner, path + "/guests/" + g.get("Dana") + "/erasure", Map.of()).status())
                .isEqualTo(200);

        List<String> lines = export();
        assertThat(String.join("\n", lines)).doesNotContain("sesame", "Dana");
        assertThat(lines).contains("The Levis,Guest,,ADULT,,,,,,,0,,,,,ATTENDING,Fish,,Table 1 · Window,MANUAL,0,");
    }

    @Test
    void anotherWeddingsAnswersAndSeatsNeverShow() throws Exception {
        Map<String, UUID> g = new HashMap<>();
        household("The Levis", g, "Dana");

        User other = api.signIn("other");
        UUID otherWedding = api.createWedding(other).id();
        String otherPath = "/api/v1/weddings/" + otherWedding;
        UUID otherMeal = api.postJson(other, otherPath + "/meal-options", Map.of("name", "Secret meal")).id();
        Response stranger = api.postJson(other, otherPath + "/households",
                Map.of("displayName", "Strangers", "guests", List.of(Map.of("firstName", "Zed"))));
        assertThat(stranger.status()).isEqualTo(201);
        UUID zed = UUID.fromString(rows("SELECT id FROM guest.guest WHERE household_id = ?", stranger.id())
                .getFirst().get("id"));
        answer(otherWedding, stranger.id(), zed, true, otherMeal, "Secret notes");
        Response otherTable = api.postJson(other, otherPath + "/seating/tables",
                Map.of("name", "Secret table", "capacity", 8));
        assertThat(otherTable.status()).isEqualTo(201);
        seat(otherTable.id(), zed, other);

        List<String> lines = export();
        assertThat(lines).hasSize(2);
        assertThat(lines.get(1)).isEqualTo("The Levis,Dana,,ADULT,,,,,,,0,,,,,NO_ANSWER,,,,MANUAL,0,");
        assertThat(String.join("\n", lines)).doesNotContain("Secret", "Zed", "Strangers");
    }

    private List<String> export() throws Exception {
        Response response = api.get(owner, path + "/exports/guests.csv");
        assertThat(response.status()).isEqualTo(200);
        String csv = new String(response.raw().getContentAsByteArray(), StandardCharsets.UTF_8);
        return List.of(csv.split("\r\n"));
    }

    /** One household of adults; records each guest's id by first name. */
    private UUID household(String name, Map<String, UUID> ids, String... firstNames) throws Exception {
        List<Map<String, Object>> members = java.util.Arrays.stream(firstNames)
                .map(n -> Map.<String, Object>of("firstName", n)).toList();
        Response created = api.postJson(owner, path + "/households", Map.of("displayName", name, "guests", members));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        for (Map<String, String> row : rows("SELECT id, first_name FROM guest.guest WHERE household_id = ?",
                created.id())) {
            ids.put(row.get("first_name"), UUID.fromString(row.get("id")));
        }
        return created.id();
    }

    private static void answer(UUID wedding, UUID household, UUID guest, boolean attending, UUID meal, String notes)
            throws Exception {
        update("""
                INSERT INTO invitation.rsvp_response (wedding_id, guest_id, household_id, attending, meal_option_id,
                                                      dietary_notes, submission_id)
                VALUES (?, ?, ?, ?, ?, ?, uuidv7())
                """, wedding, guest, household, attending, meal, notes);
    }

    private UUID table(String name) throws Exception {
        Response created = api.postJson(owner, path + "/seating/tables", Map.of("name", name, "capacity", 8));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private void seat(UUID table, UUID guest) throws Exception {
        seat(table, guest, owner);
    }

    private static void seat(UUID table, UUID guest, User by) throws Exception {
        update("""
                INSERT INTO seating.seat_assignment (wedding_id, plan_id, table_id, guest_id, takes_seat,
                                                     assigned_by_user_id)
                SELECT t.wedding_id, t.plan_id, t.id, ?, true, ? FROM seating.seating_table t WHERE t.id = ?
                """, guest, by.id(), table);
    }
}
