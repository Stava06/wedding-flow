package com.weddingflow.guest.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.forceStatus;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
 * Households, guests, tags, bulk actions, moves, erasure and export over HTTP (API.md §B4, §B5;
 * GST-1…4, GST-7…9, PRV-3, D-19, D-27, D-38, D-42), with their database effects: the invitation
 * created with each household (INV-1, D-34), audit entries (PRV-5) and tenant isolation (US-02).
 */
class GuestEndpointIT extends AbstractPostgresIT {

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

    // ---- households (GST-1, INV-1) ------------------------------------------------------------

    @Test
    void createHouseholdWithMembersCreatesItsInvitationInTheSameTransaction() throws Exception {
        UUID tag = tag("Family");
        Response created = api.postJson(editor, path + "/households", Map.of(
                "displayName", "  The Levis ", "contactEmail", "levis@example.test", "plusOneAllowance", 2,
                "guests", List.of(
                        Map.of("firstName", "Dana", "lastName", "Levi", "tagIds", List.of(tag)),
                        Map.of("firstName", "Tom", "ageGroup", "INFANT"))));

        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        UUID id = created.id();
        assertThat(created.raw().getHeader("Location")).endsWith(path + "/households/" + id);
        assertThat(created.text("displayName")).isEqualTo("The Levis");
        assertThat(created.body().get("memberCount").asInt()).isEqualTo(2);
        assertThat(created.body().get("contactPhone").isNull()).isTrue();
        JsonNode members = created.body().get("members");
        assertThat(members).hasSize(2);
        JsonNode dana = members.get(0).get("firstName").asString().equals("Dana") ? members.get(0) : members.get(1);
        JsonNode tom = dana == members.get(0) ? members.get(1) : members.get(0);
        assertThat(dana.get("tags").get(0).get("name").asString()).isEqualTo("Family");
        assertThat(dana.get("origin").asString()).isEqualTo("MANUAL");
        assertThat(dana.get("rsvp").isNull()).isTrue();
        assertThat(tom.get("needsSeat").asBoolean()).as("infants default to no seat (D-19)").isFalse();

        List<Map<String, String>> invitations = rows("""
                SELECT octet_length(token_hash) AS hash, octet_length(token_ciphertext) AS sealed, token_kid,
                       delivery_status, rsvp_version, token_issued_at IS NOT NULL AS issued
                  FROM invitation.invitation WHERE wedding_id = ? AND household_id = ?""", wedding, id);
        assertThat(invitations).hasSize(1);
        assertThat(invitations.getFirst()).containsEntry("hash", "32").containsEntry("sealed", "60")
                .containsEntry("delivery_status", "NOT_SENT").containsEntry("rsvp_version", "0")
                .containsEntry("issued", "t");
    }

    @Test
    void createHouseholdValidatesEveryFieldAndMember() throws Exception {
        Response invalid = api.postJson(editor, path + "/households", Map.of("displayName", " ",
                "contactPhone", "050-123", "plusOneAllowance", 11,
                "guests", List.of(Map.of("firstName", "Ok"), Map.of("firstName", "Kid", "ageGroup", "CHILD",
                        "needsSeat", false))));
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.fieldErrors()).containsExactly(
                Map.entry("/displayName", "REQUIRED"),
                Map.entry("/contactPhone", "INVALID_PHONE"),
                Map.entry("/plusOneAllowance", "OUT_OF_RANGE"),
                Map.entry("/guests/1/needsSeat", "NEEDS_SEAT_REQUIRED"));

        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            many.add(Map.of("firstName", "G" + i));
        }
        assertThat(api.postJson(editor, path + "/households", Map.of("displayName", "Big", "guests", many))
                .fieldErrors()).containsExactly(Map.entry("/guests", "TOO_MANY_ITEMS"));
        assertThat(api.postJson(editor, path + "/households", Map.of("displayName", "X", "unknown", 1))
                .status()).isEqualTo(400);
        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isZero();
    }

    @Test
    void listAndSearchHouseholdsPageSortAndMatchWithoutDiacritics() throws Exception {
        household("Leví family");
        household("Cohen family");
        household("Abadi");

        Response page = api.get(viewer, path + "/households?size=2&sort=displayName,desc");
        assertThat(page.status()).isEqualTo(200);
        assertThat(page.body().get("totalItems").asLong()).isEqualTo(3);
        assertThat(page.body().get("size").asInt()).isEqualTo(2);
        assertThat(names(page, "displayName")).containsExactly("Leví family", "Cohen family");
        assertThat(names(api.get(viewer, path + "/households?page=1&size=2"), "displayName"))
                .containsExactly("Leví family");

        Response found = api.postJson(viewer, path + "/households/search", Map.of("q", "LEVI"));
        assertThat(found.status()).isEqualTo(200);
        assertThat(names(found, "displayName")).containsExactly("Leví family");
        assertThat(api.postJson(viewer, path + "/households/search", Map.of("q", "zz")).body().get("totalItems")
                .asLong()).isZero();

        assertThat(api.postJson(viewer, path + "/households/search", Map.of("q", "L")).fieldErrors())
                .containsExactly(Map.entry("/q", "TOO_SHORT"));
        assertThat(api.get(viewer, path + "/households?sort=notes").fieldErrors())
                .containsExactly(Map.entry("#/query/sort", "UNKNOWN_VALUE"));
        assertThat(api.get(viewer, path + "/households?size=101").fieldErrors())
                .containsExactly(Map.entry("#/query/size", "OUT_OF_RANGE"));
        assertThat(api.get(viewer, path + "/households?page=-1").fieldErrors())
                .containsExactly(Map.entry("#/query/page", "OUT_OF_RANGE"));
    }

    @Test
    void updateHouseholdIsAVersionedMergePatch() throws Exception {
        UUID id = household("Levis");
        Response updated = api.patchJson(editor, path + "/households/" + id,
                Map.of("notes", "Vegan\nlate", "contactEmail", "x@example.test", "version", 0));
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.text("notes")).isEqualTo("Vegan\nlate");
        assertThat(updated.text("displayName")).isEqualTo("Levis");
        assertThat(updated.version()).isEqualTo(1);

        Map<String, Object> clear = new HashMap<>();
        clear.put("contactEmail", null);
        clear.put("version", 1);
        assertThat(api.patchJson(editor, path + "/households/" + id, clear).body().get("contactEmail").isNull())
                .isTrue();

        Response stale = api.patchJson(editor, path + "/households/" + id, Map.of("notes", "x", "version", 0));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.problem()).isEqualTo("stale-version");
        assertThat(stale.body().get("currentVersion").asLong()).isEqualTo(2);
        assertThat(api.patchJson(editor, path + "/households/" + id, Map.of("notes", "x")).code())
                .isEqualTo("VERSION_REQUIRED");
    }

    @Test
    void theAllowanceCantDropBelowTheNamedPlusOnes() throws Exception {
        UUID id = household("Levis", Map.of("plusOneAllowance", 2));
        plusOne(id, "Plus");

        Response below = api.patchJson(editor, path + "/households/" + id, Map.of("plusOneAllowance", 0, "version", 0));
        assertThat(below.status()).isEqualTo(409);
        assertThat(below.problem()).isEqualTo("conflict");
        assertThat(below.code()).isEqualTo("ALLOWANCE_BELOW_PLUS_ONES");
        assertThat(api.patchJson(editor, path + "/households/" + id, Map.of("plusOneAllowance", 1, "version", 0))
                .status()).isEqualTo(200);
    }

    @Test
    void deleteHouseholdDeletesMembersTagsLinksAndInvitationAndIsAudited() throws Exception {
        UUID tag = tag("VIP");
        UUID id = household("Levis");
        UUID guest = guest(id, "Dana", Map.of("tagIds", List.of(tag)));

        assertThat(api.delete(editor, path + "/households/" + id).status()).isEqualTo(204);

        assertThat(count("SELECT count(*) FROM guest.household WHERE id = ?", id)).isZero();
        assertThat(count("SELECT count(*) FROM guest.guest WHERE id = ?", guest)).isZero();
        assertThat(count("SELECT count(*) FROM guest.guest_tag WHERE guest_id = ?", guest)).isZero();
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE household_id = ?", id)).isZero();
        assertThat(count("SELECT count(*) FROM guest.tag WHERE id = ?", tag)).isEqualTo(1);
        assertThat(auditActions(wedding)).containsExactly("HOUSEHOLD_DELETED");
        assertThat(rows("SELECT details::text AS d FROM audit.audit_entry WHERE wedding_id = ?", wedding)
                .getFirst().get("d")).contains("\"guests\": 1").doesNotContain("Levis", "Dana");
        assertThat(api.delete(editor, path + "/households/" + id).status()).isEqualTo(404);
    }

    // ---- guests (GST-2, GST-3) ----------------------------------------------------------------

    @Test
    void createAndGetGuestAndItsNeedsSeatRules() throws Exception {
        UUID id = household("Levis");
        Response created = api.postJson(editor, path + "/guests", Map.of("householdId", id, "firstName", "Dana",
                "email", "Dana@Example.test", "phone", "+972501234567"));
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.raw().getHeader("Location")).endsWith(path + "/guests/" + created.id());
        assertThat(created.text("ageGroup")).isEqualTo("ADULT");
        assertThat(created.body().get("needsSeat").asBoolean()).isTrue();
        assertThat(created.body().get("tags")).isEmpty();
        assertThat(rows("SELECT name_key, email_key, phone_key FROM guest.guest WHERE id = ?", created.id()))
                .containsExactly(Map.of("name_key", "dana", "email_key", "dana@example.test",
                        "phone_key", "972501234567"));
        assertThat(api.get(viewer, path + "/guests/" + created.id()).text("firstName")).isEqualTo("Dana");

        assertThat(api.postJson(editor, path + "/guests", Map.of("householdId", id, "firstName", "Kid",
                "ageGroup", "ADULT", "needsSeat", false)).fieldErrors())
                .containsExactly(Map.entry("/needsSeat", "NEEDS_SEAT_REQUIRED"));
        assertThat(api.postJson(editor, path + "/guests", Map.of("householdId", UUID.randomUUID(),
                "firstName", "Lost")).status()).isEqualTo(404);
        assertThat(api.postJson(editor, path + "/guests", Map.of("firstName", "Lost")).fieldErrors())
                .containsExactly(Map.entry("/householdId", "REQUIRED"));
    }

    @Test
    void updateGuestReplacesTagsAndRefusesAHouseholdChange() throws Exception {
        UUID a = tag("A");
        UUID b = tag("B");
        UUID id = household("Levis");
        UUID guest = guest(id, "Baby", Map.of("ageGroup", "INFANT", "tagIds", List.of(a)));

        Response updated = api.patchJson(editor, path + "/guests/" + guest,
                Map.of("needsSeat", true, "tagIds", List.of(b), "version", 0));
        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.body().get("needsSeat").asBoolean()).isTrue();
        assertThat(updated.body().get("tags").get(0).get("id").asString()).isEqualTo(b.toString());
        assertThat(updated.body().get("tags")).hasSize(1);
        assertThat(updated.version()).isEqualTo(1);

        Response tagsOnly = api.patchJson(editor, path + "/guests/" + guest, Map.of("tagIds", List.of(), "version", 1));
        assertThat(tagsOnly.body().get("tags")).isEmpty();
        assertThat(tagsOnly.version()).as("a tag change moves the version").isEqualTo(2);

        Response grownUp = api.patchJson(editor, path + "/guests/" + guest, Map.of("ageGroup", "ADULT", "version", 2));
        assertThat(grownUp.body().get("needsSeat").asBoolean()).isTrue();

        Response move = api.patchJson(editor, path + "/guests/" + guest,
                Map.of("householdId", household("Other"), "version", 3));
        assertThat(move.status()).isEqualTo(400);
        assertThat(move.fieldErrors()).containsEntry("/householdId", "UNKNOWN_PROPERTY");
        Map<String, Object> cleared = new HashMap<>();
        cleared.put("firstName", null);
        cleared.put("version", 3);
        assertThat(api.patchJson(editor, path + "/guests/" + guest, cleared).fieldErrors())
                .containsExactly(Map.entry("/firstName", "REQUIRED"));
    }

    @Test
    void listGuestsFiltersSortsAndSearches() throws Exception {
        UUID vip = tag("VIP");
        UUID levis = household("Levis");
        UUID cohens = household("Cohens");
        guest(levis, "Dana", Map.of("lastName", "Levi", "tagIds", List.of(vip)));
        guest(levis, "Ori", Map.of("lastName", "Levi", "ageGroup", "CHILD"));
        guest(cohens, "Avi", Map.of("lastName", "Cohen"));
        plusOne(cohens, "Plus");

        Response all = api.get(viewer, path + "/guests");
        assertThat(all.status()).isEqualTo(200);
        assertThat(names(all, "firstName")).containsExactly("Avi", "Dana", "Ori", "Plus");   // lastName, nulls last
        JsonNode first = all.body().get("items").get(0);
        assertThat(first.get("householdName").asString()).isEqualTo("Cohens");
        assertThat(first.get("rsvpStatus").asString()).isEqualTo("NO_ANSWER");
        assertThat(first.get("seating").asString()).isEqualTo("UNSEATED");
        assertThat(first.has("notes")).isFalse();
        for (String nullable : List.of("mealOptionId", "tableId", "tableName")) {
            assertThat(first.get(nullable).isNull()).as(nullable).isTrue();
        }

        assertThat(names(api.get(viewer, path + "/guests?tagId=" + vip), "firstName")).containsExactly("Dana");
        assertThat(names(api.get(viewer, path + "/guests?householdId=" + levis + "&ageGroup=CHILD"), "firstName"))
                .containsExactly("Ori");
        assertThat(names(api.get(viewer, path + "/guests?origin=PLUS_ONE"), "firstName")).containsExactly("Plus");
        assertThat(names(api.get(viewer, path + "/guests?sort=firstName,desc"), "firstName"))
                .containsExactly("Plus", "Ori", "Dana", "Avi");
        assertThat(names(api.get(viewer, path + "/guests?sort=householdName&size=1"), "householdName"))
                .containsExactly("Cohens");
        // Before slices 7.5 and 7.8 everyone is unanswered and unseated.
        assertThat(api.get(viewer, path + "/guests?rsvpStatus=NO_ANSWER&seating=UNSEATED").body().get("totalItems")
                .asLong()).isEqualTo(4);
        assertThat(api.get(viewer, path + "/guests?rsvpStatus=ATTENDING").body().get("totalItems").asLong()).isZero();
        assertThat(api.get(viewer, path + "/guests?rsvpStatus=ATTENDING&rsvpStatus=NO_ANSWER").body()
                .get("totalItems").asLong()).isEqualTo(4);
        assertThat(api.get(viewer, path + "/guests?mealOptionId=" + UUID.randomUUID()).body().get("totalItems")
                .asLong()).as("no answers yet, so no meal matches").isZero();
        assertThat(api.get(viewer, path + "/guests?ageGroup=TEEN").status()).isEqualTo(400);

        Response search = api.postJson(viewer, path + "/guests/search?householdId=" + levis, Map.of("q", "levi"));
        assertThat(search.status()).isEqualTo(200);
        assertThat(names(search, "firstName")).containsExactly("Dana", "Ori");
        assertThat(names(api.postJson(viewer, path + "/guests/search", Map.of("q", "DÁNA LE")), "firstName"))
                .containsExactly("Dana");
        assertThat(api.get(viewer, path + "/guests?q=dana").body().get("totalItems").asLong())
                .as("GET lists take no q (G-4): it is ignored, not applied").isEqualTo(4);
    }

    @Test
    void deleteGuestIsAuditedWithIdsOnly() throws Exception {
        UUID id = household("Levis");
        UUID guest = guest(id, "Dana", Map.of());

        assertThat(api.delete(editor, path + "/guests/" + guest).status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE id = ?", guest)).isZero();
        assertThat(rows("SELECT action, target_type, target_id::text AS target, details::text AS d "
                + "FROM audit.audit_entry WHERE wedding_id = ?", wedding)).singleElement().satisfies(r -> {
                    assertThat(r).containsEntry("action", "GUEST_DELETED").containsEntry("target", guest.toString());
                    assertThat(r.get("d")).contains(id.toString()).doesNotContain("Dana");
                });
        assertThat(api.delete(editor, path + "/guests/" + guest).status()).isEqualTo(404);
    }

    // ---- bulk actions (GST-4, GST-8) ----------------------------------------------------------

    @Test
    void bulkDeleteIsAllOrNothing() throws Exception {
        UUID levis = household("Levis");
        UUID cohens = household("Cohens");
        UUID a = guest(levis, "A", Map.of());
        UUID b = guest(cohens, "B", Map.of());

        Response unknown = api.postJson(editor, path + "/guests/bulk-delete",
                Map.of("guestIds", List.of(a, UUID.randomUUID())));
        assertThat(unknown.status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(api.postJson(editor, path + "/guests/bulk-delete", Map.of("guestIds", List.of(a, a)))
                .fieldErrors()).containsExactly(Map.entry("/guestIds", "DUPLICATE_VALUE"));
        assertThat(api.postJson(editor, path + "/guests/bulk-delete", Map.of("guestIds", List.of()))
                .fieldErrors()).containsExactly(Map.entry("/guestIds", "TOO_FEW_ITEMS"));

        Response deleted = api.postJson(editor, path + "/guests/bulk-delete", Map.of("guestIds", List.of(a, b)));
        assertThat(deleted.status()).isEqualTo(200);
        assertThat(deleted.body().get("deleted").asInt()).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isZero();
        assertThat(auditActions(wedding)).containsExactly("GUEST_DELETED", "GUEST_DELETED");
    }

    @Test
    void bulkTagAddsAndRemovesLinksWithoutVersions() throws Exception {
        UUID vip = tag("VIP");
        UUID family = tag("Family");
        UUID id = household("Levis");
        UUID a = guest(id, "A", Map.of("tagIds", List.of(family)));
        UUID b = guest(id, "B", Map.of());

        Response tagged = api.postJson(editor, path + "/guests/bulk-tag", Map.of("guestIds", List.of(a, b),
                "addTagIds", List.of(vip), "removeTagIds", List.of(family)));
        assertThat(tagged.status()).isEqualTo(200);
        assertThat(tagged.body().get("updatedGuests").asInt()).isEqualTo(2);
        assertThat(rows("SELECT guest_id::text AS g FROM guest.guest_tag WHERE tag_id = ? ORDER BY 1", vip))
                .hasSize(2);
        assertThat(count("SELECT count(*) FROM guest.guest_tag WHERE tag_id = ?", family)).isZero();
        assertThat(api.get(editor, path + "/guests/" + a).version()).as("link rows only (API.md §B4)").isZero();

        assertThat(api.postJson(editor, path + "/guests/bulk-tag", Map.of("guestIds", List.of(a),
                "addTagIds", List.of(vip), "removeTagIds", List.of(vip))).fieldErrors())
                .containsExactly(Map.entry("/removeTagIds", "DUPLICATE_VALUE"));
        assertThat(api.postJson(editor, path + "/guests/bulk-tag", Map.of("guestIds", List.of(a),
                "addTagIds", List.of(UUID.randomUUID()))).status()).isEqualTo(404);
        assertThat(api.postJson(editor, path + "/guests/bulk-tag", Map.of("guestIds", List.of(UUID.randomUUID()),
                "addTagIds", List.of(vip))).status()).isEqualTo(404);
    }

    @Test
    void moveGuestsBumpsBothInvitationsAndTurnsPlusOnesIntoManualGuests() throws Exception {
        UUID from = household("Levis", Map.of("plusOneAllowance", 1));
        UUID to = household("Cohens");
        UUID dana = guest(from, "Dana", Map.of());
        UUID plus = plusOne(from, "Plus");

        Response moved = api.postJson(editor, path + "/guests/move", Map.of("targetHouseholdId", to, "guests", List.of(
                Map.of("id", dana, "version", 0, "fromHouseholdId", from),
                Map.of("id", plus, "version", 0, "fromHouseholdId", from))));

        assertThat(moved.status()).as(String.valueOf(moved.body())).isEqualTo(200);
        assertThat(moved.body().get("moved")).hasSize(2);
        moved.body().get("moved").forEach(g -> {
            assertThat(g.get("householdId").asString()).isEqualTo(to.toString());
            assertThat(g.get("origin").asString()).isEqualTo("MANUAL");
            assertThat(g.get("version").asLong()).isEqualTo(1);
        });
        assertThat(rows("SELECT household_id::text AS h, rsvp_version FROM invitation.invitation "
                + "WHERE wedding_id = ? ORDER BY household_id", wedding))
                .allSatisfy(r -> assertThat(r.get("rsvp_version")).isEqualTo("1")).hasSize(2);
        assertThat(auditActions(wedding)).containsExactly("GUESTS_MOVED");
    }

    @Test
    void moveGuestsRefusesStaleItemsAndTheSourceAsTarget() throws Exception {
        UUID from = household("Levis");
        UUID to = household("Cohens");
        UUID dana = guest(from, "Dana", Map.of());
        UUID ori = guest(from, "Ori", Map.of());
        api.patchJson(editor, path + "/guests/" + ori, Map.of("lastName", "Changed", "version", 0));

        Response stale = api.postJson(editor, path + "/guests/move", Map.of("targetHouseholdId", to, "guests", List.of(
                Map.of("id", dana, "version", 0, "fromHouseholdId", from),
                Map.of("id", ori, "version", 0, "fromHouseholdId", from))));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.problem()).isEqualTo("stale-version");
        assertThat(stale.body().get("staleIds").get(0).asString()).isEqualTo(ori.toString());
        assertThat(stale.body().get("staleIds")).hasSize(1);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE household_id = ?", to)).isZero();
        assertThat(rows("SELECT rsvp_version FROM invitation.invitation WHERE wedding_id = ?", wedding))
                .allSatisfy(r -> assertThat(r.get("rsvp_version")).as("rolled back").isEqualTo("0"));

        Response wrongSource = api.postJson(editor, path + "/guests/move", Map.of("targetHouseholdId", to,
                "guests", List.of(Map.of("id", dana, "version", 0, "fromHouseholdId", to))));
        assertThat(wrongSource.fieldErrors()).containsExactly(Map.entry("/targetHouseholdId",
                "MOVE_TARGET_IS_SOURCE"));
        assertThat(api.postJson(editor, path + "/guests/move", Map.of("targetHouseholdId", to, "guests",
                List.of(Map.of("id", dana, "fromHouseholdId", from)))).code()).isEqualTo("VERSION_REQUIRED");
        assertThat(api.postJson(editor, path + "/guests/move", Map.of("targetHouseholdId", UUID.randomUUID(),
                "guests", List.of(Map.of("id", dana, "version", 0, "fromHouseholdId", from)))).status())
                .isEqualTo(404);
    }

    // ---- tags (GST-4) -------------------------------------------------------------------------

    @Test
    void tagsAreUniqueCaseInsensitivelyAndCountTheirGuests() throws Exception {
        UUID vip = tag("VIP");
        UUID id = household("Levis");
        guest(id, "Dana", Map.of("tagIds", List.of(vip)));

        Response taken = api.postJson(editor, path + "/tags", Map.of("name", " vip "));
        assertThat(taken.status()).isEqualTo(409);
        assertThat(taken.problem()).isEqualTo("name-taken");
        assertThat(api.postJson(editor, path + "/tags", Map.of("name", "x".repeat(51))).fieldErrors())
                .containsExactly(Map.entry("/name", "TOO_LONG"));

        Response list = api.get(viewer, path + "/tags");
        assertThat(list.body()).hasSize(1);
        assertThat(list.body().get(0).get("guestCount").asInt()).isEqualTo(1);

        Response renamed = api.patchJson(editor, path + "/tags/" + vip, Map.of("name", "Very important", "version", 0));
        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.version()).isEqualTo(1);
        assertThat(api.patchJson(editor, path + "/tags/" + vip, Map.of("name", "Again", "version", 0)).problem())
                .isEqualTo("stale-version");

        assertThat(api.delete(editor, path + "/tags/" + vip).status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM guest.guest_tag WHERE tag_id = ?", vip)).isZero();
        assertThat(api.delete(editor, path + "/tags/" + vip).status()).isEqualTo(404);
    }

    @Test
    void aWeddingHasAtMostTwoHundredTags() throws Exception {
        update("""
                INSERT INTO guest.tag (wedding_id, name)
                SELECT ?, 'tag ' || g FROM generate_series(1, 199) AS g""", wedding);
        assertThat(api.postJson(editor, path + "/tags", Map.of("name", "two hundred")).status()).isEqualTo(201);
        Response over = api.postJson(editor, path + "/tags", Map.of("name", "one too many"));
        assertThat(over.status()).isEqualTo(400);
        assertThat(over.fieldErrors()).containsExactly(Map.entry("", "LIMIT_REACHED"));
    }

    // ---- erasure (PRV-3) ----------------------------------------------------------------------

    @Test
    void eraseGuestAnonymizesTheGuestAndItsSoleMemberHouseholdIdempotently() throws Exception {
        UUID alone = household("Solo household", Map.of("contactEmail", "solo@example.test"));
        UUID guest = guest(alone, "Dana", Map.of("lastName", "Levi", "email", "d@example.test", "notes", "n"));

        String oldHash = tokenHash(alone);
        assertThat(resolves(oldHash)).isTrue();

        Response erased = api.postJson(editor, path + "/guests/" + guest + "/erasure", Map.of());
        assertThat(erased.status()).isEqualTo(200);
        assertThat(erased.text("firstName")).isEqualTo("Guest");
        // D-77: the anonymized household's link is revoked for good, as retention does it.
        assertThat(resolves(oldHash)).as("the old link no longer resolves").isFalse();
        assertThat(rows("SELECT (token_hash IS NULL AND token_ciphertext IS NULL AND anonymized_at IS NOT NULL)::text "
                + "AS revoked FROM invitation.invitation WHERE household_id = ?", alone))
                .containsExactly(Map.of("revoked", "true"));
        assertThat(erased.body().get("anonymized").asBoolean()).isTrue();
        for (String cleared : List.of("lastName", "email", "phone", "notes")) {
            assertThat(erased.body().get(cleared).isNull()).as(cleared).isTrue();
        }
        assertThat(rows("SELECT name_key, email_key FROM guest.guest WHERE id = ?", guest).getFirst())
                .containsEntry("name_key", "guest").containsEntry("email_key", null);
        Response household = api.get(viewer, path + "/households/" + alone);
        assertThat(household.body().get("anonymized").asBoolean()).isTrue();
        assertThat(household.body().get("contactEmail").isNull()).isTrue();
        assertThat(household.text("displayName")).isNotEqualTo("Solo household");

        assertThat(api.postJson(editor, path + "/guests/" + guest + "/erasure", Map.of()).status()).isEqualTo(200);
        assertThat(auditActions(wedding)).containsExactly("GUEST_ERASED");

        Response edit = api.patchJson(editor, path + "/guests/" + guest, Map.of("firstName", "Back", "version",
                erased.version()));
        assertThat(edit.status()).isEqualTo(409);
        assertThat(edit.code()).isEqualTo("ANONYMIZED");
        assertThat(api.patchJson(editor, path + "/households/" + alone, Map.of("notes", "x", "version",
                household.version())).code()).isEqualTo("ANONYMIZED");
    }

    @Test
    void erasingOneOfSeveralMembersLeavesTheHousehold() throws Exception {
        UUID id = household("Levis");
        UUID dana = guest(id, "Dana", Map.of());
        guest(id, "Ori", Map.of());

        String hash = tokenHash(id);
        assertThat(api.postJson(editor, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);
        Response household = api.get(viewer, path + "/households/" + id);
        assertThat(household.body().get("anonymized").asBoolean()).isFalse();
        assertThat(household.text("displayName")).isEqualTo("Levis");
        assertThat(resolves(hash)).as("the household's link still works").isTrue();
    }

    /** D-78: erasing the members one at a time anonymizes the household and revokes its link after the last. */
    @Test
    void erasingTheLastUnerasedMemberAnonymizesTheHouseholdAndRevokesItsLink() throws Exception {
        UUID id = household("Levis", Map.of("contactEmail", "levis@example.test"));
        UUID dana = guest(id, "Dana", Map.of());
        UUID ori = guest(id, "Ori", Map.of());
        String hash = tokenHash(id);

        assertThat(api.postJson(editor, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);
        assertThat(api.get(viewer, path + "/households/" + id).body().get("anonymized").asBoolean()).isFalse();
        assertThat(resolves(hash)).isTrue();

        assertThat(api.postJson(editor, path + "/guests/" + ori + "/erasure", Map.of()).status()).isEqualTo(200);
        Response household = api.get(viewer, path + "/households/" + id);
        assertThat(household.body().get("anonymized").asBoolean()).isTrue();
        assertThat(household.body().get("contactEmail").isNull()).isTrue();
        assertThat(resolves(hash)).as("the old link no longer resolves").isFalse();
    }

    /** D-80: deleting the last un-erased member anonymizes the household and revokes its link, as an erasure does. */
    @Test
    void deletingTheLastUnerasedMemberAnonymizesTheHouseholdAndRevokesItsLink() throws Exception {
        UUID id = household("Levis", Map.of("contactEmail", "levis@example.test"));
        UUID dana = guest(id, "Dana", Map.of());
        UUID ori = guest(id, "Ori", Map.of());
        String hash = tokenHash(id);
        assertThat(api.postJson(editor, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);
        assertThat(resolves(hash)).isTrue();

        assertThat(api.delete(editor, path + "/guests/" + ori).status()).isEqualTo(204);
        Response household = api.get(viewer, path + "/households/" + id);
        assertThat(household.body().get("anonymized").asBoolean()).isTrue();
        assertThat(household.body().get("contactEmail").isNull()).isTrue();
        assertThat(household.text("displayName")).isNotEqualTo("Levis");
        assertThat(resolves(hash)).as("the old link no longer resolves").isFalse();
        assertThat(rows("SELECT (token_hash IS NULL AND token_ciphertext IS NULL AND anonymized_at IS NOT NULL)::text "
                + "AS revoked FROM invitation.invitation WHERE household_id = ?", id))
                .containsExactly(Map.of("revoked", "true"));
        assertThat(count("SELECT count(*) FROM guest.guest WHERE id = ?", dana)).as("the erased member stays").isOne();
        assertThat(auditActions(wedding)).containsExactly("GUEST_ERASED", "GUEST_DELETED");
    }

    /** D-80: a deletion that leaves an un-erased member, or empties a household that never had an erased one, anonymizes nothing. */
    @Test
    void deletingAMemberWhileAnUnerasedOneRemainsLeavesTheHousehold() throws Exception {
        UUID id = household("Levis", Map.of("contactEmail", "levis@example.test"));
        UUID dana = guest(id, "Dana", Map.of());
        UUID ori = guest(id, "Ori", Map.of());
        guest(id, "Noa", Map.of());
        UUID live = household("Cohens");
        UUID only = guest(live, "Tal", Map.of());
        String hash = tokenHash(id);
        String liveHash = tokenHash(live);
        assertThat(api.postJson(editor, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);

        assertThat(api.delete(editor, path + "/guests/" + ori).status()).isEqualTo(204);
        assertThat(api.delete(editor, path + "/guests/" + only).status()).isEqualTo(204);
        Response household = api.get(viewer, path + "/households/" + id);
        assertThat(household.body().get("anonymized").asBoolean()).isFalse();
        assertThat(household.text("contactEmail")).isEqualTo("levis@example.test");
        assertThat(resolves(hash)).as("the household's link still works").isTrue();
        assertThat(api.get(viewer, path + "/households/" + live).body().get("anonymized").asBoolean()).isFalse();
        assertThat(resolves(liveHash)).as("an emptied live household keeps its link").isTrue();
    }

    /** D-80: a bulk deletion of every member of a household with an erased one (none remain) anonymizes it too. */
    @Test
    void bulkDeletingEveryMemberOfAHouseholdWithAnErasedOneAnonymizesIt() throws Exception {
        UUID id = household("Levis", Map.of("contactEmail", "levis@example.test"));
        UUID dana = guest(id, "Dana", Map.of());
        UUID ori = guest(id, "Ori", Map.of());
        UUID other = household("Cohens");
        UUID tal = guest(other, "Tal", Map.of());
        guest(other, "Gal", Map.of());
        String hash = tokenHash(id);
        String otherHash = tokenHash(other);
        assertThat(api.postJson(editor, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);

        Response deleted = api.postJson(editor, path + "/guests/bulk-delete",
                Map.of("guestIds", List.of(dana, ori, tal)));
        assertThat(deleted.status()).isEqualTo(200);
        assertThat(api.get(viewer, path + "/households/" + id).body().get("anonymized").asBoolean()).isTrue();
        assertThat(resolves(hash)).isFalse();
        assertThat(api.get(viewer, path + "/households/" + other).body().get("anonymized").asBoolean()).isFalse();
        assertThat(resolves(otherHash)).isTrue();
    }

    /** D-83: moving the last un-erased member out anonymizes the source household and revokes its link. */
    @Test
    void movingTheLastUnerasedMemberOutAnonymizesTheSourceHousehold() throws Exception {
        UUID id = household("Levis", Map.of("contactEmail", "levis@example.test"));
        UUID dana = guest(id, "Dana", Map.of());
        UUID ori = guest(id, "Ori", Map.of());
        UUID to = household("Cohens");
        String hash = tokenHash(id);
        String toHash = tokenHash(to);
        assertThat(api.postJson(editor, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);

        Response moved = api.postJson(editor, path + "/guests/move", Map.of("targetHouseholdId", to, "guests",
                List.of(Map.of("id", ori, "version", 0, "fromHouseholdId", id))));
        assertThat(moved.status()).as(String.valueOf(moved.body())).isEqualTo(200);
        Response household = api.get(viewer, path + "/households/" + id);
        assertThat(household.body().get("anonymized").asBoolean()).isTrue();
        assertThat(household.body().get("contactEmail").isNull()).isTrue();
        assertThat(resolves(hash)).as("the source's old link no longer resolves").isFalse();
        assertThat(rows("SELECT (token_hash IS NULL AND token_ciphertext IS NULL AND anonymized_at IS NOT NULL)::text "
                + "AS revoked FROM invitation.invitation WHERE household_id = ?", id))
                .containsExactly(Map.of("revoked", "true"));
        assertThat(api.get(viewer, path + "/households/" + to).body().get("anonymized").asBoolean()).isFalse();
        assertThat(resolves(toHash)).as("the target keeps its link").isTrue();
        assertThat(auditActions(wedding)).containsExactly("GUEST_ERASED", "GUESTS_MOVED");
    }

    /** D-83: a move out that leaves an un-erased member, or empties a live-only household, changes nothing. */
    @Test
    void movingOutWhileAnUnerasedMemberRemainsLeavesTheSourceHousehold() throws Exception {
        UUID id = household("Levis", Map.of("contactEmail", "levis@example.test"));
        UUID dana = guest(id, "Dana", Map.of());
        UUID ori = guest(id, "Ori", Map.of());
        guest(id, "Noa", Map.of());
        UUID live = household("Abadis");
        UUID tal = guest(live, "Tal", Map.of());
        UUID to = household("Cohens");
        String hash = tokenHash(id);
        String liveHash = tokenHash(live);
        assertThat(api.postJson(editor, path + "/guests/" + dana + "/erasure", Map.of()).status()).isEqualTo(200);

        Response moved = api.postJson(editor, path + "/guests/move", Map.of("targetHouseholdId", to, "guests", List.of(
                Map.of("id", ori, "version", 0, "fromHouseholdId", id),
                Map.of("id", tal, "version", 0, "fromHouseholdId", live))));
        assertThat(moved.status()).as(String.valueOf(moved.body())).isEqualTo(200);
        Response household = api.get(viewer, path + "/households/" + id);
        assertThat(household.body().get("anonymized").asBoolean()).isFalse();
        assertThat(household.text("contactEmail")).isEqualTo("levis@example.test");
        assertThat(resolves(hash)).as("the source's link still works").isTrue();
        assertThat(api.get(viewer, path + "/households/" + live).body().get("anonymized").asBoolean()).isFalse();
        assertThat(resolves(liveHash)).as("an emptied live household keeps its link").isTrue();
    }

    /** API.md §B4 (D-78, #39 review): an anonymized household takes no new members, by add or by move. */
    @Test
    void anAnonymizedHouseholdTakesNoNewMembers() throws Exception {
        UUID gone = household("Levis");
        UUID last = guest(gone, "Dana", Map.of());
        assertThat(api.postJson(editor, path + "/guests/" + last + "/erasure", Map.of()).status()).isEqualTo(200);

        Response added = api.postJson(editor, path + "/guests", Map.of("householdId", gone, "firstName", "Late"));
        assertThat(added.status()).isEqualTo(409);
        assertThat(added.problem()).isEqualTo("conflict");
        assertThat(added.code()).isEqualTo("ANONYMIZED");

        UUID other = household("Cohens");
        UUID ori = guest(other, "Ori", Map.of());
        Response moved = api.postJson(editor, path + "/guests/move", Map.of("targetHouseholdId", gone, "guests",
                List.of(Map.of("id", ori, "version", 0, "fromHouseholdId", other))));
        assertThat(moved.status()).isEqualTo(409);
        assertThat(moved.code()).isEqualTo("ANONYMIZED");

        assertThat(count("SELECT count(*) FROM guest.guest WHERE household_id = ?", gone)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE id = ? AND household_id = ? AND version = 0",
                ori, other)).isEqualTo(1);
    }

    // ---- review follow-ups: null and oversized tag lists, expanding names, ';' in tags ------------

    @Test
    void tagIdListsRejectNullItemsAndTooManyIds() throws Exception {
        UUID vip = tag("VIP");
        UUID id = household("Levis");
        UUID a = guest(id, "A", Map.of());
        List<UUID> withNull = new ArrayList<>(java.util.Arrays.asList(null, vip));

        Map<String, Object> create = new HashMap<>(Map.of("householdId", id, "firstName", "N"));
        create.put("tagIds", withNull);
        Response created = api.postJson(editor, path + "/guests", create);
        assertThat(created.status()).isEqualTo(400);
        assertThat(created.fieldErrors()).containsExactly(Map.entry("/tagIds/0", "REQUIRED"));

        Map<String, Object> household = new HashMap<>(Map.of("displayName", "H"));
        Map<String, Object> member = new HashMap<>(Map.of("firstName", "M"));
        member.put("tagIds", withNull);
        household.put("guests", List.of(member));
        assertThat(api.postJson(editor, path + "/households", household).fieldErrors())
                .containsExactly(Map.entry("/guests/0/tagIds/0", "REQUIRED"));

        Map<String, Object> patch = new HashMap<>(Map.of("version", 0));
        patch.put("tagIds", withNull);
        assertThat(api.patchJson(editor, path + "/guests/" + a, patch).fieldErrors())
                .containsExactly(Map.entry("/tagIds/0", "REQUIRED"));

        Map<String, Object> bulk = new HashMap<>(Map.of("guestIds", List.of(a)));
        bulk.put("addTagIds", withNull);
        bulk.put("removeTagIds", java.util.Collections.nCopies(201, UUID.randomUUID()));
        assertThat(api.postJson(editor, path + "/guests/bulk-tag", bulk).fieldErrors()).containsExactly(
                Map.entry("/addTagIds/0", "REQUIRED"), Map.entry("/removeTagIds", "TOO_MANY_ITEMS"));
        assertThat(count("SELECT count(*) FROM guest.guest_tag WHERE wedding_id = ?", wedding)).isZero();
    }

    /** U+FDFA decomposes to 18 characters under NFKD: the name key is capped, not a 23514. */
    @Test
    void namesThatExpandUnderNormalizationAreAccepted() throws Exception {
        UUID id = household("Levis");
        Response created = api.postJson(editor, path + "/guests", Map.of("householdId", id,
                "firstName", "\uFDFA".repeat(100), "lastName", "\uFDFA".repeat(100)));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        assertThat(count("SELECT char_length(name_key) FROM guest.guest WHERE id = ?", created.id()))
                .isEqualTo(1000);
    }

    /** D-73: ';' separates tags in the CSV, so tag names can't contain it. */
    @Test
    void tagNamesCantContainTheCsvSeparator() throws Exception {
        Response created = api.postJson(editor, path + "/tags", Map.of("name", "Family;Friends"));
        assertThat(created.status()).isEqualTo(400);
        assertThat(created.fieldErrors()).containsExactly(Map.entry("/name", "INVALID_CHARACTERS"));
        UUID tag = tag("Family");
        assertThat(api.patchJson(editor, path + "/tags/" + tag, Map.of("name", "a;b", "version", 0)).fieldErrors())
                .containsExactly(Map.entry("/name", "INVALID_CHARACTERS"));
        assertThat(count("SELECT count(*) FROM guest.tag WHERE wedding_id = ? AND name LIKE '%;%'", wedding)).isZero();
    }

    @Test
    void erasureAndExportWorkOnReadOnlyWeddingsWhileEditsDont() throws Exception {
        UUID id = household("Levis");
        UUID guest = guest(id, "Dana", Map.of());
        forceStatus(wedding, "ARCHIVED");

        assertThat(api.postJson(editor, path + "/guests/" + guest + "/erasure", Map.of()).status()).isEqualTo(200);
        assertThat(api.get(editor, path + "/exports/guests.csv").status()).isEqualTo(200);
        assertThat(api.get(viewer, path + "/guests").status()).isEqualTo(200);
        assertThat(api.postJson(editor, path + "/households", Map.of("displayName", "New")).problem())
                .isEqualTo("wedding-archived");
        assertThat(api.delete(editor, path + "/guests/" + guest).problem()).isEqualTo("wedding-archived");
        assertThat(api.postJson(editor, path + "/tags", Map.of("name", "T")).problem()).isEqualTo("wedding-archived");
    }

    // ---- export (GST-7, D-42) -----------------------------------------------------------------

    @Test
    void exportIsAnAuditedCsvForEditorsWithFormulasNeutralized() throws Exception {
        UUID vip = tag("VIP");
        UUID id = household("=HYPERLINK(\"x\")", Map.of("contactPhone", "+972501234567"));
        guest(id, "Dana", Map.of("lastName", "Levi", "phone", "+972521234567", "tagIds", List.of(vip)));

        Response export = api.get(editor, path + "/exports/guests.csv");
        assertThat(export.status()).isEqualTo(200);
        assertThat(export.raw().getContentType()).startsWith("text/csv");
        String today = LocalDate.now(ZoneId.of("Asia/Jerusalem")).toString();
        assertThat(export.raw().getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"guests-" + today + ".csv\"");
        String csv = new String(export.raw().getContentAsByteArray(), StandardCharsets.UTF_8);
        assertThat(csv).startsWith("\uFEFFhousehold,first_name,last_name,age_group,needs_seat,email,phone,tags,");
        assertThat(csv).contains("\"'=HYPERLINK(\"\"x\"\")\",Dana,Levi,ADULT,,,'+972521234567,VIP,,'+972501234567,0,,,,,"
                + "NO_ANSWER,,,,MANUAL");
        assertThat(auditActions(wedding)).containsExactly("GUESTS_EXPORTED");

        Response forbidden = api.get(viewer, path + "/exports/guests.csv");
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(auditActions(wedding)).containsExactly("GUESTS_EXPORTED");
    }

    // ---- tenancy (US-02) and wedding deletion (WED-6) -----------------------------------------

    @Test
    void idsOfAnotherWeddingAreNotFound() throws Exception {
        UUID otherWedding = api.createWedding(owner).id();
        String other = "/api/v1/weddings/" + otherWedding;
        UUID foreignHousehold = api.postJson(owner, other + "/households", Map.of("displayName", "Foreign")).id();
        UUID foreignGuest = api.postJson(owner, other + "/guests", Map.of("householdId", foreignHousehold,
                "firstName", "F")).id();
        UUID foreignTag = api.postJson(owner, other + "/tags", Map.of("name", "Foreign")).id();
        UUID mine = household("Mine");
        UUID myGuest = guest(mine, "Me", Map.of());

        assertThat(api.get(owner, path + "/households/" + foreignHousehold).status()).isEqualTo(404);
        assertThat(api.get(owner, path + "/guests/" + foreignGuest).status()).isEqualTo(404);
        assertThat(api.delete(owner, path + "/guests/" + foreignGuest).status()).isEqualTo(404);
        assertThat(api.postJson(owner, path + "/guests", Map.of("householdId", foreignHousehold, "firstName", "X"))
                .status()).isEqualTo(404);
        assertThat(api.postJson(owner, path + "/guests/bulk-tag", Map.of("guestIds", List.of(myGuest),
                "addTagIds", List.of(foreignTag))).status()).isEqualTo(404);
        assertThat(api.postJson(owner, path + "/guests/move", Map.of("targetHouseholdId", foreignHousehold,
                "guests", List.of(Map.of("id", myGuest, "version", 0, "fromHouseholdId", mine)))).status())
                .isEqualTo(404);
        assertThat(api.postJson(owner, path + "/guests/bulk-delete", Map.of("guestIds", List.of(foreignGuest)))
                .status()).isEqualTo(404);
        assertThat(api.get(owner, path + "/guests/not-a-uuid").status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", otherWedding)).isEqualTo(1);
    }

    @Test
    void deletingTheWeddingDeletesItsGuestRowsAndInvitations() throws Exception {
        UUID vip = tag("VIP");
        UUID id = household("Levis");
        guest(id, "Dana", Map.of("tagIds", List.of(vip)));
        String name = api.get(owner, path).text("displayName");

        assertThat(api.postJson(owner, path + "/deletion", Map.of("confirmName", name)).status()).isEqualTo(204);

        for (String table : List.of("guest.household", "guest.guest", "guest.tag", "guest.guest_tag",
                "invitation.invitation")) {
            assertThat(count("SELECT count(*) FROM " + table + " WHERE wedding_id = ?", wedding)).as(table).isZero();
        }
    }

    // ---- helpers ------------------------------------------------------------------------------

    /** The household's current token hash, hex-encoded ({@code null} once revoked). */
    private static String tokenHash(UUID household) throws Exception {
        return rows("SELECT encode(token_hash, 'hex') AS h FROM invitation.invitation WHERE household_id = ?",
                household).getFirst().get("h");
    }

    /** Whether the public lookup (the definer function the RSVP page uses) finds the link. */
    private static boolean resolves(String hexHash) throws Exception {
        return count("SELECT count(*) FROM invitation.resolve_invitation_token(decode(?, 'hex'))", hexHash) == 1;
    }

    private UUID tag(String name) throws Exception {
        Response created = api.postJson(editor, path + "/tags", Map.of("name", name));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private UUID household(String name) throws Exception {
        return household(name, Map.of());
    }

    private UUID household(String name, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(extra);
        body.put("displayName", name);
        Response created = api.postJson(editor, path + "/households", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private UUID guest(UUID household, String firstName, Map<String, Object> extra) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>(extra);
        body.put("householdId", household);
        body.put("firstName", firstName);
        Response created = api.postJson(editor, path + "/guests", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    /** A plus-one as the public RSVP (slice 7.5) will add it: origin PLUS_ONE. */
    private UUID plusOne(UUID household, String firstName) throws Exception {
        UUID id = UUID.randomUUID();
        update("""
                INSERT INTO guest.guest (id, wedding_id, household_id, first_name, age_group, needs_seat, origin, name_key)
                VALUES (?, ?, ?, ?, 'ADULT', true, 'PLUS_ONE', lower(?))""", id, wedding, household, firstName,
                firstName);
        return id;
    }

    private static List<String> names(Response page, String field) {
        List<String> names = new ArrayList<>();
        page.body().get("items").forEach(item -> names.add(item.get(field).asString()));
        return names;
    }
}
