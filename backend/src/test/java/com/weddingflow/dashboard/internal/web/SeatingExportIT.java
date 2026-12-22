package com.weddingflow.dashboard.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.forceStatus;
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
 * SEAT-10: the seating chart for the caterer ({@code GET …/exports/seating.csv}, API.md §B5): the
 * table section's head and meal counts, the guest section, the formula guard, who may download it
 * (EDITOR+, like the guest export, D-42: it carries dietary notes, D-57) and that another wedding's
 * data never shows. Answers and seats are written directly; the file is read only through the
 * endpoint.
 */
class SeatingExportIT extends AbstractPostgresIT {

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
    void tablesInNumberOrderWithHeadAndMealCountsThenOneRowPerSeatedGuest() throws Exception {
        UUID fish = meal("Fish");
        UUID special = meal("@Chef's special");                     // a formula-looking meal name
        UUID beef = meal("Beef");
        UUID vegan = meal("Vegan");
        meal("Pasta");                                              // active, nobody chose it: a column of zeros
        Map<String, UUID> g = new HashMap<>();
        UUID levis = household("The Levis", g, Map.of("firstName", "Dana"),
                Map.of("firstName", "Ori", "ageGroup", "CHILD"),
                Map.of("firstName", "Tom", "ageGroup", "INFANT", "needsSeat", false));
        UUID cohens = household("The Cohens", g, Map.of("firstName", "Avi", "lastName", "Cohen"),
                Map.of("firstName", "Noa", "lastName", "Cohen"));
        answer(wedding, levis, g.get("Dana"), true, fish, "No nuts");
        answer(wedding, levis, g.get("Ori"), true, beef, null);
        answer(wedding, levis, g.get("Tom"), true, null, null);
        answer(wedding, cohens, g.get("Avi"), true, special, "=1+2");   // a formula in the notes
        answer(wedding, cohens, g.get("Noa"), true, vegan, "Vegan");
        // Retired after they were chosen: Beef keeps its column (a seated guest has it), Vegan doesn't
        // (only Noa, who isn't seated, has it).
        assertThat(api.delete(owner, path + "/meal-options/" + beef).status()).isEqualTo(204);
        assertThat(api.delete(owner, path + "/meal-options/" + vegan).status()).isEqualTo(204);

        UUID head = table("Head table", 10);
        seat(head, g.get("Tom"), false);                            // an infant on a lap (D-19)
        seat(head, g.get("Dana"), true);
        seat(head, g.get("Ori"), true);
        seat(table("-Garden", 8), g.get("Avi"), true);
        assertThat(api.postJson(owner, path + "/seating/tables", Map.of("capacity", 12)).status()).isEqualTo(201);

        Response response = api.get(owner, path + "/exports/seating.csv");
        assertThat(response.status()).isEqualTo(200);
        assertThat(response.raw().getContentType()).startsWith("text/csv");
        assertThat(response.raw().getHeader("Content-Disposition")).matches("attachment; filename=\"seating-\\d{4}-\\d{2}-\\d{2}\\.csv\"");
        String csv = new String(response.raw().getContentAsByteArray(), StandardCharsets.UTF_8);

        assertThat(csv).isEqualTo("\uFEFF"
                + "table_number,table_name,capacity,seats_taken,adults,children,infants_with_seat,infants_on_lap,"
                // The wedding's meal order (sort order, then name), the retired Beef included.
                + "meal: @Chef's special,meal: Beef,meal: Fish,meal: Pasta,no_meal\r\n"
                + "1,Head table,10,2,1,1,0,1,0,1,1,0,1\r\n"
                + "2,'-Garden,8,1,1,0,0,0,1,0,0,0,0\r\n"
                + "3,Table 3,12,0,0,0,0,0,0,0,0,0,0\r\n"
                + "\r\n"
                + "table_number,table_name,guest_name,age_group,takes_seat,meal,dietary_notes\r\n"
                + "1,Head table,Dana,ADULT,true,Fish,No nuts\r\n"
                + "1,Head table,Ori,CHILD,true,Beef,\r\n"
                + "1,Head table,Tom,INFANT,false,,\r\n"
                + "2,'-Garden,Avi Cohen,ADULT,true,'@Chef's special,'=1+2\r\n");
        assertThat(auditActions(wedding)).contains("SEATING_EXPORTED");
        assertThat(rows("SELECT details::text AS d FROM audit.audit_entry WHERE wedding_id = ? AND action = ?",
                wedding, "SEATING_EXPORTED").getFirst().get("d")).contains("\"tables\": 3", "\"guests\": 4");
    }

    @Test
    void editorsAndOwnersMayExportViewersAndStrangersMayNot() throws Exception {
        User editor = api.signIn("editor");
        User viewer = api.signIn("viewer");
        User stranger = api.signIn("stranger");
        addMember(wedding, editor, "EDITOR");
        addMember(wedding, viewer, "VIEWER");

        assertThat(api.get(editor, path + "/exports/seating.csv").status()).isEqualTo(200);
        Response refused = api.get(viewer, path + "/exports/seating.csv");
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.code()).isEqualTo("ROLE");
        Response hidden = api.get(stranger, path + "/exports/seating.csv");
        Response missing = api.get(stranger, "/api/v1/weddings/" + UUID.randomUUID() + "/exports/seating.csv");
        assertThat(hidden.status()).isEqualTo(404);
        assertThat(hidden.problemShape()).isEqualTo(missing.problemShape());
        // Only the editor's export was audited.
        assertThat(auditActions(wedding).stream().filter("SEATING_EXPORTED"::equals)).hasSize(1);

        // A read: allowed on an archived wedding too (D-37).
        forceStatus(wedding, "ARCHIVED");
        assertThat(api.get(editor, path + "/exports/seating.csv").status()).isEqualTo(200);
    }

    @Test
    void anotherWeddingsTablesGuestsAndMealsNeverShow() throws Exception {
        Map<String, UUID> g = new HashMap<>();
        household("The Levis", g, Map.of("firstName", "Dana"));
        seat(table("Ours", 8), g.get("Dana"), true);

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
        seat(otherTable.id(), zed, true, other);

        // The other wedding's id in our path is refused, not answered with our data or theirs.
        assertThat(api.get(owner, otherPath + "/exports/seating.csv").status()).isEqualTo(404);

        String csv = new String(api.get(owner, path + "/exports/seating.csv").raw().getContentAsByteArray(),
                StandardCharsets.UTF_8);
        assertThat(csv).contains("1,Ours,8,1,1,0,0,0,1\r\n", "1,Ours,Dana,ADULT,true,,\r\n");
        assertThat(csv).doesNotContain("Secret", "Zed", "Strangers");
    }

    private UUID meal(String name) throws Exception {
        Response created = api.postJson(owner, path + "/meal-options", Map.of("name", name));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    /** One household; records each guest's id by first name. */
    @SafeVarargs
    private UUID household(String name, Map<String, UUID> ids, Map<String, Object>... members) throws Exception {
        Response created = api.postJson(owner, path + "/households",
                Map.of("displayName", name, "guests", List.of(members)));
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

    private UUID table(String name, int capacity) throws Exception {
        Response created = api.postJson(owner, path + "/seating/tables", Map.of("name", name, "capacity", capacity));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private void seat(UUID table, UUID guest, boolean takesSeat) throws Exception {
        seat(table, guest, takesSeat, owner);
    }

    private static void seat(UUID table, UUID guest, boolean takesSeat, User by) throws Exception {
        update("""
                INSERT INTO seating.seat_assignment (wedding_id, plan_id, table_id, guest_id, takes_seat,
                                                     assigned_by_user_id)
                SELECT t.wedding_id, t.plan_id, t.id, ?, ?, ? FROM seating.seating_table t WHERE t.id = ?
                """, guest, takesSeat, by.id(), table);
    }
}
