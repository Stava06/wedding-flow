package com.weddingflow.wedding.internal.web;

import static com.weddingflow.wedding.internal.web.WeddingApi.addMember;
import static com.weddingflow.wedding.internal.web.WeddingApi.auditActions;
import static com.weddingflow.wedding.internal.web.WeddingApi.count;
import static com.weddingflow.wedding.internal.web.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.wedding.internal.web.WeddingApi.Response;
import com.weddingflow.wedding.internal.web.WeddingApi.User;

/**
 * Members (API.md §B2; IAM-5, D-47, CONC §12) and meal options (§B3, WED-5) over HTTP, with
 * cross-wedding ids (US-02) and the real audit rows (PRV-5).
 */
class MembershipEndpointIT extends AbstractPostgresIT {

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

    // ---- members -----------------------------------------------------------------------------

    @Test
    void everyMemberListsMembersWithNamesAndEmails() throws Exception {
        Response list = api.get(viewer, path + "/members");
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.body()).hasSize(3);
        JsonNode ownerRow = member(list, owner);
        assertThat(ownerRow.get("role").asString()).isEqualTo("OWNER");
        assertThat(ownerRow.get("email").asString()).isEqualTo(owner.email());
        assertThat(ownerRow.get("displayName").asString()).isEqualTo("Name of owner");
        assertThat(ownerRow.get("version").asLong()).isZero();
        assertThat(ownerRow.get("joinedAt").isNull()).isFalse();
    }

    @Test
    void anOwnerChangesRolesWithAuditAndVersion() throws Exception {
        Response promoted = api.patchJson(owner, path + "/members/" + editor.id(), Map.of("role", "OWNER", "version", 0));
        assertThat(promoted.status()).isEqualTo(200);
        assertThat(promoted.text("role")).isEqualTo("OWNER");
        assertThat(promoted.version()).isEqualTo(1);
        assertThat(api.patchJson(owner, path + "/members/" + editor.id(), Map.of("role", "VIEWER", "version", 0))
                .problem()).isEqualTo("stale-version");
        assertThat(auditActions(wedding)).containsExactly("MEMBER_ROLE_CHANGED");
        assertThat(rows("SELECT actor_user_id, target_type, target_id FROM audit.audit_entry WHERE wedding_id = ?",
                wedding).getFirst()).containsExactlyInAnyOrderEntriesOf(Map.of("actor_user_id", owner.id().toString(),
                "target_type", "WEDDING_MEMBER", "target_id", editor.id().toString()));
        // Audit holds ids only: no email address or name (PRV-5).
        assertThat(rows("SELECT details::text AS d FROM audit.audit_entry WHERE wedding_id = ?", wedding)
                .getFirst().get("d")).doesNotContain(editor.email(), "Name of");
    }

    @Test
    void onlyOwnersChangeRolesAndTheVersionAndRoleAreRequired() throws Exception {
        Response forbidden = api.patchJson(editor, path + "/members/" + viewer.id(), Map.of("role", "EDITOR", "version", 0));
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(forbidden.text("requiredRole")).isEqualTo("OWNER");
        assertThat(api.patchJson(owner, path + "/members/" + viewer.id(), Map.of("version", 0)).fieldErrors())
                .containsExactly(Map.entry("/role", "REQUIRED"));
        assertThat(api.patchJson(owner, path + "/members/" + viewer.id(), Map.of("role", "ADMIN", "version", 0))
                .fieldErrors()).containsExactly(Map.entry("/role", "UNKNOWN_VALUE"));
    }

    @Test
    void theLastOwnerCannotBeDemotedOrLeaveAPlanningWedding() throws Exception {
        Response demote = api.patchJson(owner, path + "/members/" + owner.id(), Map.of("role", "EDITOR", "version", 0));
        assertThat(demote.status()).isEqualTo(409);
        assertThat(demote.problem()).isEqualTo("last-owner");
        assertThat(demote.text("weddingId")).isEqualTo(wedding.toString());
        assertThat(demote.text("weddingName")).isEqualTo("Dana & Noa");
        assertThat(api.delete(owner, path + "/members/" + owner.id()).problem()).isEqualTo("last-owner");

        // With a second owner the first may leave.
        api.patchJson(owner, path + "/members/" + editor.id(), Map.of("role", "OWNER", "version", 0));
        assertThat(api.delete(owner, path + "/members/" + owner.id()).status()).isEqualTo(204);
        assertThat(api.get(owner, path).status()).isEqualTo(404);
    }

    @Test
    void ownersRemoveAnyoneAndEveryMemberMayLeave() throws Exception {
        assertThat(api.delete(editor, path + "/members/" + viewer.id()).status()).isEqualTo(403);
        assertThat(api.delete(viewer, path + "/members/" + viewer.id()).status()).isEqualTo(204);
        assertThat(api.delete(owner, path + "/members/" + editor.id()).status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ?", wedding)).isEqualTo(1);
        assertThat(auditActions(wedding)).containsExactly("MEMBER_REMOVED", "MEMBER_REMOVED");
        assertThat(rows("SELECT actor_user_id FROM audit.audit_entry WHERE wedding_id = ? AND target_id = ?",
                wedding, viewer.id()).getFirst().get("actor_user_id")).as("leaving is audited as the leaver")
                .isEqualTo(viewer.id().toString());
        assertThat(api.delete(owner, path + "/members/" + editor.id()).status()).as("already gone").isEqualTo(404);
    }

    /** US-02: ids from another wedding are 404, never acted on. */
    @Test
    void membersOfAnotherWeddingAreNotFound() throws Exception {
        User otherOwner = api.signIn("other");
        UUID other = api.createWedding(otherOwner).id();
        User otherViewer = api.signIn("other-viewer");
        addMember(other, otherViewer, "VIEWER");

        assertThat(api.patchJson(owner, path + "/members/" + otherViewer.id(), Map.of("role", "EDITOR", "version", 0))
                .status()).isEqualTo(404);
        assertThat(api.delete(owner, path + "/members/" + otherViewer.id()).status()).isEqualTo(404);
        assertThat(api.delete(owner, "/api/v1/weddings/" + other + "/members/" + otherViewer.id()).status())
                .isEqualTo(404);
        assertThat(rows("SELECT role FROM wedding.wedding_member WHERE wedding_id = ? AND user_id = ?", other,
                otherViewer.id()).getFirst().get("role")).isEqualTo("VIEWER");
    }

    // ---- meal options (WED-5) ----------------------------------------------------------------

    @Test
    void editorsManageMealOptionsAndViewersReadThem() throws Exception {
        Response fish = api.postJson(editor, path + "/meal-options", Map.of("name", " Fish ", "sortOrder", 2));
        assertThat(fish.status()).isEqualTo(201);
        assertThat(fish.raw().getHeader("Location")).endsWith("/meal-options/" + fish.id());
        assertThat(fish.text("name")).isEqualTo("Fish");
        assertThat(fish.body().get("retired").asBoolean()).isFalse();
        api.postJson(editor, path + "/meal-options", Map.of("name", "Beef"));
        api.postJson(editor, path + "/meal-options", Map.of("name", "Vegan", "sortOrder", 2));

        assertThat(api.postJson(viewer, path + "/meal-options", Map.of("name", "x")).status()).isEqualTo(403);
        Response list = api.get(viewer, path + "/meal-options");
        assertThat(list.body().findValuesAsString("name")).containsExactly("Beef", "Fish", "Vegan");

        Response renamed = api.patchJson(editor, path + "/meal-options/" + fish.id(), Map.of("name", "Salmon", "version", 0));
        assertThat(renamed.text("name")).isEqualTo("Salmon");
        assertThat(renamed.version()).isEqualTo(1);
        assertThat(api.patchJson(editor, path + "/meal-options/" + fish.id(), Map.of("sortOrder", 1, "version", 0))
                .problem()).isEqualTo("stale-version");

        assertThat(api.delete(editor, path + "/meal-options/" + fish.id()).status()).isEqualTo(204);
        assertThat(api.delete(editor, path + "/meal-options/" + fish.id()).status()).as("idempotent").isEqualTo(204);
        assertThat(api.get(viewer, path + "/meal-options").body().findValuesAsString("name"))
                .containsExactly("Beef", "Vegan");
        assertThat(api.get(viewer, path + "/meal-options?includeRetired=true").body().findValuesAsString("name"))
                .containsExactly("Beef", "Salmon", "Vegan");
        assertThat(api.get(viewer, path + "/meal-options?includeRetired=maybe").fieldErrors())
                .containsExactly(Map.entry("#/query/includeRetired", "INVALID_FORMAT"));
    }

    @Test
    void activeNamesAreUniqueCaseInsensitivelyAndARetiredNameIsFree() throws Exception {
        Response fish = api.postJson(editor, path + "/meal-options", Map.of("name", "Fish"));
        Response taken = api.postJson(editor, path + "/meal-options", Map.of("name", "FISH"));
        assertThat(taken.status()).isEqualTo(409);
        assertThat(taken.problem()).isEqualTo("name-taken");
        assertThat(taken.text("field")).isEqualTo("name");
        api.delete(editor, path + "/meal-options/" + fish.id());
        assertThat(api.postJson(editor, path + "/meal-options", Map.of("name", "fish")).status()).isEqualTo(201);
    }

    @Test
    void mealOptionValidationAndTheTwentyOptionCap() throws Exception {
        assertThat(api.postJson(editor, path + "/meal-options", Map.of("name", " ")).fieldErrors())
                .containsExactly(Map.entry("/name", "REQUIRED"));
        assertThat(api.postJson(editor, path + "/meal-options", Map.of("name", "x".repeat(101))).fieldErrors())
                .containsExactly(Map.entry("/name", "TOO_LONG"));
        assertThat(api.postJson(editor, path + "/meal-options", Map.of("name", "a\tb")).fieldErrors())
                .containsExactly(Map.entry("/name", "INVALID_CHARACTERS"));
        assertThat(api.postJson(editor, path + "/meal-options", Map.of("name", "x", "sortOrder", 1001)).fieldErrors())
                .containsExactly(Map.entry("/sortOrder", "OUT_OF_RANGE"));

        for (int i = 0; i < 20; i++) {
            assertThat(api.postJson(editor, path + "/meal-options", Map.of("name", "Dish " + i)).status()).isEqualTo(201);
        }
        Response capped = api.postJson(editor, path + "/meal-options", Map.of("name", "One too many"));
        assertThat(capped.status()).isEqualTo(400);
        assertThat(capped.fieldErrors()).containsExactly(Map.entry("", "LIMIT_REACHED"));
    }

    @Test
    void mealOptionsOfAnotherWeddingAreNotFound() throws Exception {
        User otherOwner = api.signIn("other");
        UUID other = api.createWedding(otherOwner).id();
        Response foreign = api.postJson(otherOwner, "/api/v1/weddings/" + other + "/meal-options", Map.of("name", "Fish"));

        assertThat(api.patchJson(owner, path + "/meal-options/" + foreign.id(), Map.of("name", "Mine", "version", 0))
                .status()).isEqualTo(404);
        assertThat(api.delete(owner, path + "/meal-options/" + foreign.id()).status()).isEqualTo(404);
        assertThat(api.get(otherOwner, "/api/v1/weddings/" + other + "/meal-options").body()
                .findValuesAsString("name")).containsExactly("Fish");
    }

    // ---- getMe lists the weddings (API.md §B1) ------------------------------------------------

    @Test
    void getMeListsTheCallersWeddingsWithRoleAndWorkspace() throws Exception {
        UUID own = api.createWedding(editor, Map.of("displayName", "Editor's own",
                "eventDate", java.time.LocalDate.now().plusYears(2).toString())).id();
        JsonNode weddings = api.get(editor, "/api/v1/users/me").body().get("weddings");
        assertThat(weddings).hasSize(2);
        assertThat(weddings.get(0).get("id").asString()).as("sorted by eventDate").isEqualTo(wedding.toString());
        assertThat(weddings.get(0).get("role").asString()).isEqualTo("EDITOR");
        assertThat(weddings.get(0).get("inMyWorkspace").asBoolean()).isFalse();
        assertThat(weddings.get(0).get("status").asString()).isEqualTo("PLANNING");
        assertThat(weddings.get(1).get("id").asString()).isEqualTo(own.toString());
        assertThat(weddings.get(1).get("role").asString()).isEqualTo("OWNER");
        assertThat(weddings.get(1).get("inMyWorkspace").asBoolean()).isTrue();
        assertThat(api.get(api.signIn("nobody"), "/api/v1/users/me").body().get("weddings")).isEmpty();
    }

    private static JsonNode member(Response list, User user) {
        for (JsonNode m : list.body()) {
            if (m.get("userId").asString().equals(user.id().toString())) {
                return m;
            }
        }
        throw new AssertionError("no member " + user.id());
    }
}
