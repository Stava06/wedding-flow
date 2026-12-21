package com.weddingflow.guest.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-112, "Add guest": one person added directly, as a household of one named after them, created
 * with its guest and invitation in one {@code createHousehold} transaction; the household's name
 * follows the guest's name until the couple names it or adds someone; the guest list says how many
 * members each guest's household has, so the web can drop household wording for one person.
 */
class SoloGuestIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;
    User owner;
    User editor;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        editor = api.signIn("editor");
        wedding = api.createWedding(owner).id();
        addMember(wedding, editor, "EDITOR");
        path = "/api/v1/weddings/" + wedding;
    }

    @Test
    void addGuestCreatesAHouseholdNamedAfterThePersonWithItsGuestAndInvitationAtOnce() throws Exception {
        Response created = api.postJson(editor, path + "/households", Map.of("contactEmail", "dana@example.test",
                "plusOneAllowance", 1, "guests", List.of(Map.of("firstName", " Dana ", "lastName", "Levi",
                        "email", "dana@example.test"))));

        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        assertThat(created.text("displayName")).isEqualTo("Dana Levi");
        assertThat(created.body().get("memberCount").asInt()).isEqualTo(1);
        assertThat(created.body().get("plusOneAllowance").asInt()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ? AND household_id = ?",
                wedding, created.id())).isEqualTo(1);

        Response firstNameOnly = api.postJson(editor, path + "/households", Map.of("displayName", "  ",
                "guests", List.of(Map.of("firstName", "Ron"))));
        assertThat(firstNameOnly.text("displayName")).isEqualTo("Ron");

        JsonNode list = api.get(editor, path + "/guests?sort=firstName,asc").body().get("items");
        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("householdName").asString()).isEqualTo("Dana Levi");
        assertThat(list.get(0).get("householdMemberCount").asInt()).isEqualTo(1);
    }

    @Test
    void aFailedAddGuestLeavesNoHouseholdGuestOrInvitationBehind() throws Exception {
        Response invalid = api.postJson(editor, path + "/households", Map.of("guests",
                List.of(Map.of("firstName", "Dana", "email", "not-an-email"))));
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.fieldErrors()).containsExactly(Map.entry("/guests/0/email", "INVALID_EMAIL"));

        Response unknownTag = api.postJson(editor, path + "/households", Map.of("guests",
                List.of(Map.of("firstName", "Dana", "tagIds", List.of(UUID.randomUUID())))));
        assertThat(unknownTag.status()).isEqualTo(404);

        Response twoWithoutName = api.postJson(editor, path + "/households", Map.of("guests",
                List.of(Map.of("firstName", "Dana"), Map.of("firstName", "Ron"))));
        assertThat(twoWithoutName.fieldErrors()).as("only one person is named automatically")
                .containsExactly(Map.entry("/displayName", "REQUIRED"));

        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isZero();
    }

    @Test
    void anotherWeddingsAddGuestIsNotFound() throws Exception {
        User stranger = api.signIn("stranger");
        UUID theirs = api.createWedding(stranger).id();

        Response foreign = api.postJson(owner, "/api/v1/weddings/" + theirs + "/households",
                Map.of("guests", List.of(Map.of("firstName", "Dana"))));

        assertThat(foreign.status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", theirs)).isZero();
    }

    @Test
    void theNameFollowsTheGuestUntilTheCoupleNamesItOrAddsSomeone() throws Exception {
        UUID household = solo("Dana", "Levi");
        UUID dana = onlyMember(household);

        rename(dana, Map.of("firstName", "Danielle"));
        assertThat(name(household)).isEqualTo("Danielle Levi");
        rename(dana, Map.of("lastName", "Cohen"));
        assertThat(name(household)).isEqualTo("Danielle Cohen");
        rename(dana, Map.of("email", "danielle@example.test"));
        assertThat(name(household)).as("only a name change renames").isEqualTo("Danielle Cohen");

        // A second member: an ordinary household, the name stays.
        Response ron = api.postJson(editor, path + "/guests", Map.of("householdId", household, "firstName", "Ron"));
        assertThat(ron.status()).isEqualTo(201);
        rename(dana, Map.of("firstName", "Dana"));
        assertThat(name(household)).isEqualTo("Danielle Cohen");

        // Back to one member whose automatic name still matches: it follows again (derived, not stored).
        assertThat(api.delete(editor, path + "/guests/" + ron.id()).status()).isEqualTo(204);
        rename(dana, Map.of("firstName", "Danielle"));
        assertThat(name(household)).as("'Danielle Cohen' wasn't Dana Cohen's automatic name")
                .isEqualTo("Danielle Cohen");
        rename(dana, Map.of("firstName", "Dana"));
        assertThat(name(household)).isEqualTo("Dana Cohen");

        // The couple names it: the name stays theirs.
        long version = api.get(editor, path + "/households/" + household).version();
        assertThat(api.patchJson(editor, path + "/households/" + household,
                Map.of("displayName", "Dana and family", "version", version)).status()).isEqualTo(200);
        rename(dana, Map.of("firstName", "Dina"));
        assertThat(name(household)).isEqualTo("Dana and family");
    }

    @Test
    void aFollowedNameMovesTheHouseholdVersionSoAnOpenHouseholdFormSeesTheChange() throws Exception {
        UUID household = solo("Noa", null);
        long before = api.get(editor, path + "/households/" + household).version();

        rename(onlyMember(household), Map.of("lastName", "Mizrahi"));

        Response after = api.get(editor, path + "/households/" + household);
        assertThat(after.text("displayName")).isEqualTo("Noa Mizrahi");
        assertThat(after.version()).isGreaterThan(before);
        assertThat(api.patchJson(editor, path + "/households/" + household,
                Map.of("notes", "x", "version", before)).code()).isEqualTo("STALE_VERSION");
    }

    // ---- helpers ------------------------------------------------------------------------------

    private UUID solo(String first, String last) throws Exception {
        Map<String, Object> guest = last == null ? Map.of("firstName", first)
                : Map.of("firstName", first, "lastName", last);
        Response created = api.postJson(editor, path + "/households", Map.of("guests", List.of(guest)));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private UUID onlyMember(UUID household) throws Exception {
        return UUID.fromString(api.get(editor, path + "/households/" + household).body().get("members").get(0)
                .get("id").asString());
    }

    private void rename(UUID guest, Map<String, Object> changes) throws Exception {
        long version = api.get(editor, path + "/guests/" + guest).version();
        Map<String, Object> body = new java.util.HashMap<>(changes);
        body.put("version", version);
        Response updated = api.patchJson(editor, path + "/guests/" + guest, body);
        assertThat(updated.status()).as(String.valueOf(updated.body())).isEqualTo(200);
    }

    private String name(UUID household) throws Exception {
        return rows("SELECT display_name FROM guest.household WHERE wedding_id = ? AND id = ?", wedding, household)
                .getFirst().get("display_name");
    }
}
