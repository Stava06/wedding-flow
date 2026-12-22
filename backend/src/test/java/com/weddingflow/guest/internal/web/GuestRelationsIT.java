package com.weddingflow.guest.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-116 (GST-10…GST-12): a guest's side, relation and closeness; the couple's own relation types;
 * guest-to-guest links; the bulk set ("apply to the whole family"); the CSV columns. Tenancy: every
 * id of another wedding is 404 (US-02).
 */
class GuestRelationsIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;
    User owner;
    User editor;
    User viewer;
    UUID wedding;
    String path;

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
    }

    // ---- relation types -------------------------------------------------------------------------

    @Test
    void relationTypesAreCreatedListedRenamedAndRecategorized() throws Exception {
        Response army = api.postJson(editor, path + "/relation-types", Map.of("name", " Army ", "category", "FRIENDS"));
        assertThat(army.status()).as(String.valueOf(army.body())).isEqualTo(201);
        assertThat(army.raw().getHeader("Location")).endsWith(path + "/relation-types/" + army.id());
        assertThat(army.text("name")).isEqualTo("Army");
        assertThat(army.text("category")).isEqualTo("FRIENDS");
        Response neighbours = api.postJson(editor, path + "/relation-types", Map.of("name", "Neighbours"));
        assertThat(neighbours.text("category")).as("default category").isEqualTo("OTHER");

        UUID household = household("The Levis", Map.of("firstName", "Dana", "relationTypeId", army.id()));
        JsonNode list = api.get(viewer, path + "/relation-types").body();
        assertThat(list).hasSize(2);
        assertThat(list.get(0).get("name").asString()).isEqualTo("Army");
        assertThat(list.get(0).get("guestCount").asInt()).isEqualTo(1);

        Response renamed = api.patchJson(editor, path + "/relation-types/" + army.id(),
                Map.of("name", "Navy", "category", "WORK", "version", 0));
        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.text("name")).isEqualTo("Navy");
        JsonNode dana = member(household, "Dana");
        assertThat(dana.get("relationTypeName").asString()).isEqualTo("Navy");
        assertThat(dana.get("relation").asString()).as("the effective relation is the type's category")
                .isEqualTo("WORK");

        assertThat(api.patchJson(editor, path + "/relation-types/" + army.id(), Map.of("name", "x", "version", 0))
                .code()).isEqualTo("STALE_VERSION");
        assertThat(api.postJson(editor, path + "/relation-types", Map.of("name", "navy")).problem())
                .isEqualTo("name-taken");
        assertThat(api.postJson(editor, path + "/relation-types", Map.of("name", "Family")).problem())
                .as("a built-in relation's name").isEqualTo("name-taken");
        assertThat(api.postJson(editor, path + "/relation-types", Map.of("name", "a;b")).fieldErrors())
                .containsExactly(Map.entry("/name", "INVALID_CHARACTERS"));
        assertThat(api.postJson(viewer, path + "/relation-types", Map.of("name", "Viewers")).status())
                .isEqualTo(403);
    }

    @Test
    void deletingARelationTypeKeepsItsCategoryOnItsGuests() throws Exception {
        UUID army = api.postJson(editor, path + "/relation-types", Map.of("name", "Army", "category", "FRIENDS")).id();
        UUID household = household("The Levis", Map.of("firstName", "Dana", "relationTypeId", army));
        long before = member(household, "Dana").get("version").asLong();

        assertThat(api.delete(editor, path + "/relation-types/" + army).status()).isEqualTo(204);

        JsonNode dana = member(household, "Dana");
        assertThat(dana.get("relation").asString()).isEqualTo("FRIENDS");
        assertThat(dana.get("relationTypeId").isNull()).isTrue();
        assertThat(dana.get("version").asLong()).isGreaterThan(before);
        assertThat(rows("SELECT relation FROM guest.guest WHERE wedding_id = ?", wedding))
                .containsExactly(Map.of("relation", "FRIENDS"));
        assertThat(api.delete(editor, path + "/relation-types/" + army).status()).isEqualTo(404);
    }

    // ---- guest fields ---------------------------------------------------------------------------

    @Test
    void guestsCarrySideRelationAndClosenessAndASoloGuestMayBeBoth() throws Exception {
        Response solo = api.postJson(editor, path + "/households", Map.of("guests", List.of(Map.of(
                "firstName", "Avi", "side", "BOTH", "relation", "FRIENDS", "closeness", "EXTENDED"))));
        assertThat(solo.status()).as(String.valueOf(solo.body())).isEqualTo(201);
        JsonNode avi = solo.body().get("members").get(0);
        assertThat(avi.get("side").asString()).isEqualTo("BOTH");
        assertThat(avi.get("relation").asString()).isEqualTo("FRIENDS");
        assertThat(avi.get("closeness").asString()).isEqualTo("EXTENDED");
        assertThat(avi.get("relationTypeId").isNull()).isTrue();

        UUID army = api.postJson(editor, path + "/relation-types", Map.of("name", "Army", "category", "FRIENDS")).id();
        UUID id = UUID.fromString(avi.get("id").asString());
        Response typed = api.patchJson(editor, path + "/guests/" + id,
                Map.of("relationTypeId", army, "version", avi.get("version").asLong()));
        assertThat(typed.status()).isEqualTo(200);
        assertThat(typed.text("relationTypeName")).isEqualTo("Army");
        assertThat(rows("SELECT relation, relation_type_id::text AS t FROM guest.guest WHERE id = ?", id))
                .as("a relation type replaces the built-in relation")
                .containsExactly(mapOf("relation", null, "t", army.toString()));

        Map<String, Object> clear = new HashMap<>();
        clear.put("side", null);
        clear.put("relation", "FAMILY");
        clear.put("version", typed.version());
        Response family = api.patchJson(editor, path + "/guests/" + id, clear);
        assertThat(family.body().get("side").isNull()).isTrue();
        assertThat(family.text("relation")).isEqualTo("FAMILY");
        assertThat(family.body().get("relationTypeId").isNull()).isTrue();
        assertThat(family.text("closeness")).as("absent = unchanged").isEqualTo("EXTENDED");

        Response both = api.patchJson(editor, path + "/guests/" + id, Map.of("relation", "WORK",
                "relationTypeId", army, "version", family.version()));
        assertThat(both.fieldErrors()).containsExactly(Map.entry("/relationTypeId", "MUTUALLY_EXCLUSIVE"));
        assertThat(api.postJson(editor, path + "/households", Map.of("guests", List.of(Map.of("firstName", "X",
                "relation", "WORK", "relationTypeId", army)))).fieldErrors())
                .containsExactly(Map.entry("/guests/0/relationTypeId", "MUTUALLY_EXCLUSIVE"));
        assertThat(api.patchJson(editor, path + "/guests/" + id, Map.of("side", "UNCLE",
                "version", family.version())).status()).isEqualTo(400);
    }

    @Test
    void theGuestListFiltersBySideAndRelation() throws Exception {
        UUID army = api.postJson(editor, path + "/relation-types", Map.of("name", "Army", "category", "FRIENDS")).id();
        household("Bride's family", Map.of("firstName", "Dana", "side", "BRIDE", "relation", "FAMILY"));
        household("Groom's army", Map.of("firstName", "Avi", "side", "GROOM", "relationTypeId", army));
        household("Unknown", Map.of("firstName", "Noa"));

        assertThat(firstNames(path + "/guests?side=BRIDE")).containsExactly("Dana");
        assertThat(firstNames(path + "/guests?side=NONE")).containsExactly("Noa");
        assertThat(firstNames(path + "/guests?relation=FRIENDS")).as("a type counts by its category")
                .containsExactly("Avi");
        assertThat(firstNames(path + "/guests?relation=FAMILY&relation=NONE&sort=firstName"))
                .containsExactly("Dana", "Noa");
        assertThat(firstNames(path + "/guests?relationTypeId=" + army)).containsExactly("Avi");
        JsonNode avi = api.get(viewer, path + "/guests?side=GROOM").body().get("items").get(0);
        assertThat(avi.get("relationTypeName").asString()).isEqualTo("Army");
        assertThat(api.get(viewer, path + "/guests?side=UNCLE").status()).isEqualTo(400);
    }

    @Test
    void anotherWeddingsRelationTypeIsNotFound() throws Exception {
        User stranger = api.signIn("stranger");
        UUID theirs = api.createWedding(stranger).id();
        UUID foreignType = api.postJson(stranger, "/api/v1/weddings/" + theirs + "/relation-types",
                Map.of("name", "Theirs")).id();

        assertThat(api.postJson(editor, path + "/households", Map.of("guests", List.of(Map.of("firstName", "Dana",
                "relationTypeId", foreignType)))).status()).isEqualTo(404);
        assertThat(api.patchJson(editor, path + "/relation-types/" + foreignType,
                Map.of("name", "Mine", "version", 0)).status()).isEqualTo(404);
        assertThat(api.delete(editor, path + "/relation-types/" + foreignType).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isZero();
    }

    // ---- bulk set -------------------------------------------------------------------------------

    @Test
    void applyToTheWholeFamilySetsOnlyThePartsSentAndMovesOnlyChangedVersions() throws Exception {
        UUID household = household("The Levis", Map.of("firstName", "Dana", "side", "BRIDE", "relation", "FAMILY",
                "closeness", "IMMEDIATE"), Map.of("firstName", "Tom", "closeness", "EXTENDED"),
                Map.of("firstName", "Ron", "side", "BRIDE", "relation", "FAMILY", "closeness", "EXTENDED"));
        List<UUID> ids = List.of(memberId(household, "Dana"), memberId(household, "Tom"),
                memberId(household, "Ron"));
        long ronVersion = member(household, "Ron").get("version").asLong();

        Response applied = api.postJson(editor, path + "/guests/bulk-relations", Map.of("guestIds", ids,
                "side", "BRIDE", "relation", "FAMILY"));
        assertThat(applied.status()).as(String.valueOf(applied.body())).isEqualTo(200);
        assertThat(applied.body().get("guests")).hasSize(3);
        assertThat(rows("SELECT first_name, side, relation, closeness FROM guest.guest WHERE wedding_id = ? "
                + "ORDER BY first_name", wedding)).containsExactly(
                Map.of("first_name", "Dana", "side", "BRIDE", "relation", "FAMILY", "closeness", "IMMEDIATE"),
                Map.of("first_name", "Ron", "side", "BRIDE", "relation", "FAMILY", "closeness", "EXTENDED"),
                Map.of("first_name", "Tom", "side", "BRIDE", "relation", "FAMILY", "closeness", "EXTENDED"));
        assertThat(member(household, "Ron").get("version").asLong()).as("Ron already had these values")
                .isEqualTo(ronVersion);

        Map<String, Object> clear = new HashMap<>();
        clear.put("guestIds", ids);
        clear.put("closeness", null);
        assertThat(api.postJson(editor, path + "/guests/bulk-relations", clear).status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ? AND closeness IS NULL", wedding))
                .isEqualTo(3);

        assertThat(api.postJson(editor, path + "/guests/bulk-relations", Map.of("guestIds", ids)).fieldErrors())
                .as("nothing to set").containsExactly(Map.entry("", "REQUIRED"));
        assertThat(api.postJson(editor, path + "/guests/bulk-relations", Map.of("guestIds", List.of(ids.get(0),
                UUID.randomUUID()), "side", "GROOM")).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ? AND side = 'GROOM'", wedding))
                .as("all or nothing").isZero();

        assertThat(api.postJson(owner, path + "/guests/" + ids.get(1) + "/erasure", Map.of()).status())
                .isEqualTo(200);
        assertThat(api.postJson(editor, path + "/guests/bulk-relations", Map.of("guestIds", ids, "side", "GROOM"))
                .code()).isEqualTo("ANONYMIZED");
        assertThat(api.postJson(viewer, path + "/guests/bulk-relations", Map.of("guestIds", ids, "side", "GROOM"))
                .status()).isEqualTo(403);
    }

    // ---- links ----------------------------------------------------------------------------------

    @Test
    void linksAreSymmetricUniquePerPairAndListedForEitherGuest() throws Exception {
        UUID dana = memberId(household("The Levis", Map.of("firstName", "Dana", "lastName", "Levi")), "Dana");
        UUID avi = memberId(household("The Cohens", Map.of("firstName", "Avi", "lastName", "Cohen")), "Avi");
        UUID noa = memberId(household("Noa", Map.of("firstName", "Noa")), "Noa");

        Response link = api.postJson(editor, path + "/guest-links", Map.of("guestAId", dana, "guestBId", avi,
                "label", "Cousins"));
        assertThat(link.status()).as(String.valueOf(link.body())).isEqualTo(201);
        assertThat(link.raw().getHeader("Location")).endsWith(path + "/guest-links/" + link.id());
        assertThat(link.text("label")).isEqualTo("Cousins");

        Response reversed = api.postJson(editor, path + "/guest-links", Map.of("guestAId", avi, "guestBId", dana));
        assertThat(reversed.status()).isEqualTo(409);
        assertThat(reversed.code()).isEqualTo("LINK_EXISTS");
        assertThat(api.postJson(editor, path + "/guest-links", Map.of("guestAId", dana, "guestBId", dana))
                .fieldErrors()).containsExactly(Map.entry("/guestBId", "DUPLICATE_VALUE"));
        assertThat(api.postJson(editor, path + "/guest-links", Map.of("guestAId", noa, "guestBId", dana,
                "label", "x".repeat(51))).fieldErrors()).containsExactly(Map.entry("/label", "TOO_LONG"));

        for (UUID side : List.of(dana, avi)) {
            JsonNode links = api.get(viewer, path + "/guest-links?guestId=" + side).body();
            assertThat(links).hasSize(1);
            assertThat(List.of(links.get(0).get("a").get("name").asString(), links.get(0).get("b").get("name")
                    .asString())).containsExactlyInAnyOrder("Dana Levi", "Avi Cohen");
        }
        assertThat(api.get(viewer, path + "/guest-links?guestId=" + noa).body()).isEmpty();
        assertThat(api.get(viewer, path + "/guest-links").body()).hasSize(1);

        Response relabelled = api.patchJson(editor, path + "/guest-links/" + link.id(),
                Map.of("label", "Best friends", "version", 0));
        assertThat(relabelled.text("label")).isEqualTo("Best friends");
        assertThat(api.patchJson(editor, path + "/guest-links/" + link.id(), Map.of("label", "x", "version", 0))
                .code()).isEqualTo("STALE_VERSION");
        assertThat(api.delete(viewer, path + "/guest-links/" + link.id()).status()).isEqualTo(403);
        assertThat(api.delete(editor, path + "/guest-links/" + link.id()).status()).isEqualTo(204);
        assertThat(api.delete(editor, path + "/guest-links/" + link.id()).status()).isEqualTo(404);
    }

    @Test
    void aGuestOfAnotherWeddingCanNotBeLinked() throws Exception {
        User stranger = api.signIn("stranger");
        UUID theirs = api.createWedding(stranger).id();
        UUID foreign = UUID.fromString(api.postJson(stranger, "/api/v1/weddings/" + theirs + "/households",
                Map.of("guests", List.of(Map.of("firstName", "Eve")))).body().get("members").get(0).get("id")
                .asString());
        UUID dana = memberId(household("The Levis", Map.of("firstName", "Dana")), "Dana");

        assertThat(api.postJson(editor, path + "/guest-links", Map.of("guestAId", dana, "guestBId", foreign))
                .status()).isEqualTo(404);
        UUID theirOther = UUID.fromString(api.postJson(stranger, "/api/v1/weddings/" + theirs + "/households",
                Map.of("guests", List.of(Map.of("firstName", "Mallory")))).body().get("members").get(0).get("id")
                .asString());
        UUID theirLink = api.postJson(stranger, "/api/v1/weddings/" + theirs + "/guest-links",
                Map.of("guestAId", foreign, "guestBId", theirOther)).id();
        assertThat(api.get(editor, path + "/guest-links?guestId=" + foreign).body()).isEmpty();
        assertThat(api.patchJson(editor, path + "/guest-links/" + theirLink, Map.of("label", "x", "version", 0))
                .status()).isEqualTo(404);
        assertThat(api.delete(editor, path + "/guest-links/" + theirLink).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.guest_link WHERE wedding_id = ?", theirs)).isEqualTo(1);
    }

    @Test
    void linksGoWithADeletedGuestAndWithAnErasure() throws Exception {
        UUID dana = memberId(household("The Levis", Map.of("firstName", "Dana")), "Dana");
        UUID avi = memberId(household("The Cohens", Map.of("firstName", "Avi")), "Avi");
        UUID noa = memberId(household("Noa", Map.of("firstName", "Noa")), "Noa");
        link(dana, avi);
        link(avi, noa);
        link(dana, noa);

        assertThat(api.delete(editor, path + "/guests/" + avi).status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM guest.guest_link WHERE wedding_id = ?", wedding)).isEqualTo(1);

        assertThat(api.postJson(owner, path + "/guests/" + noa + "/erasure", Map.of()).status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM guest.guest_link WHERE wedding_id = ?", wedding)).isZero();
    }

    // ---- CSV ------------------------------------------------------------------------------------

    @Test
    void theCsvColumnsRoundTripAndCreateMissingRelationTypes() throws Exception {
        String csv = "household,first_name,side,relation,closeness\n"
                + "The Levis,Dana,bride,family,immediate\n"
                + "The Levis,Tom,BRIDE,Army,\n"
                + ",Avi,BOTH,,\n";
        Response preview = api.upload(owner, path + "/imports", csv.getBytes(StandardCharsets.UTF_8));
        assertThat(preview.status()).as(String.valueOf(preview.body())).isEqualTo(201);
        assertThat(preview.body().get("validCount").asInt()).isEqualTo(3);
        assertThat(api.postJson(owner, path + "/imports/" + preview.id() + "/commit", Map.of("version", 0),
                Map.of("Idempotency-Key", "relations-" + wedding)).status()).isEqualTo(200);

        assertThat(rows("SELECT name, category FROM guest.relation_type WHERE wedding_id = ?", wedding))
                .containsExactly(Map.of("name", "Army", "category", "OTHER"));
        assertThat(rows("SELECT g.first_name, g.side, g.relation, t.name AS type, g.closeness FROM guest.guest g "
                + "LEFT JOIN guest.relation_type t ON t.id = g.relation_type_id WHERE g.wedding_id = ? "
                + "ORDER BY g.first_name", wedding)).containsExactly(
                mapOf("first_name", "Avi", "side", "BOTH", "relation", null, "type", null, "closeness", null),
                mapOf("first_name", "Dana", "side", "BRIDE", "relation", "FAMILY", "type", null,
                        "closeness", "IMMEDIATE"),
                mapOf("first_name", "Tom", "side", "BRIDE", "relation", null, "type", "Army", "closeness", null));

        String export = api.get(owner, path + "/exports/guests.csv").raw().getContentAsString(StandardCharsets.UTF_8);
        assertThat(export).contains(",side,relation,closeness,");
        assertThat(export).contains("Dana,,ADULT,,,,,,,0,,BRIDE,FAMILY,IMMEDIATE,");
        assertThat(export).contains("Tom,,ADULT,,,,,,,0,,BRIDE,Army,,");

        Response bad = api.upload(owner, path + "/imports",
                "first_name,side,closeness\nDana,UNCLE,CLOSE\n".getBytes(StandardCharsets.UTF_8));
        JsonNode errors = api.get(owner, path + "/imports/" + bad.id() + "/rows").body().get("items").get(0)
                .get("errors");
        assertThat(errors.toString()).contains("\"column\":\"side\"", "\"column\":\"closeness\"", "UNKNOWN_VALUE");
    }

    // ---- helpers --------------------------------------------------------------------------------

    @SafeVarargs
    private UUID household(String name, Map<String, Object>... guests) throws Exception {
        Response created = api.postJson(editor, path + "/households", Map.of("displayName", name,
                "guests", List.of(guests)));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    /** The household's member of this first name. */
    private JsonNode member(UUID household, String firstName) throws Exception {
        for (JsonNode m : api.get(editor, path + "/households/" + household).body().get("members")) {
            if (m.get("firstName").asString().equals(firstName)) {
                return m;
            }
        }
        throw new AssertionError("no member " + firstName);
    }

    private UUID memberId(UUID household, String firstName) throws Exception {
        return UUID.fromString(member(household, firstName).get("id").asString());
    }

    private void link(UUID a, UUID b) throws Exception {
        assertThat(api.postJson(editor, path + "/guest-links", Map.of("guestAId", a, "guestBId", b)).status())
                .isEqualTo(201);
    }

    private List<String> firstNames(String url) throws Exception {
        Response list = api.get(viewer, url);
        assertThat(list.status()).as(String.valueOf(list.body())).isEqualTo(200);
        List<String> names = new java.util.ArrayList<>();
        list.body().get("items").forEach(i -> names.add(i.get("firstName").asString()));
        return names;
    }

    private static Map<String, String> mapOf(String... kv) {
        Map<String, String> out = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            out.put(kv[i], kv[i + 1]);
        }
        return out;
    }
}
