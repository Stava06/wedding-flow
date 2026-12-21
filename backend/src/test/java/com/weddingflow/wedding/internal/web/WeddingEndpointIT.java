package com.weddingflow.wedding.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.forceStatus;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Weddings over HTTP (API.md §B0, §B3; WED-1…4, WED-6, D-23, D-28, D-37): the authorization
 * matrix (non-member 404 without revealing existence, role 403, read-only 409), validation codes
 * (PROBLEM_TYPES §5), optimistic versions, cancellation, deletion and their audit entries.
 */
class WeddingEndpointIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;
    User owner;
    User editor;
    User viewer;
    User stranger;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        editor = api.signIn("editor");
        viewer = api.signIn("viewer");
        stranger = api.signIn("stranger");
        wedding = api.createWedding(owner).id();
        addMember(wedding, editor, "EDITOR");
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding;
    }

    // ---- create and read (WED-1, WED-7) -------------------------------------------------------

    @Test
    void createReturnsTheWeddingWithLocationAndMakesTheCallerOwner() throws Exception {
        Response created = api.postJson(owner, "/api/v1/weddings", WeddingApi.weddingBody(Map.of(
                "displayName", "  Cafe\u0301 Wedding ", "partner2Name", "  ", "rsvpDeadline",
                LocalDate.now().plusMonths(5).toString(), "expectedGuestCount", 150, "locale", "he")));

        assertThat(created.status()).isEqualTo(201);
        UUID id = created.id();
        assertThat(created.raw().getHeader("Location")).endsWith("/api/v1/weddings/" + id);
        assertThat(created.text("displayName")).isEqualTo("Caf\u00e9 Wedding");
        assertThat(created.body().get("partner2Name").isNull()).isTrue();
        assertThat(created.text("startTime")).isEqualTo("19:30");
        assertThat(created.text("status")).isEqualTo("PLANNING");
        assertThat(created.text("myRole")).isEqualTo("OWNER");
        assertThat(created.text("locale")).isEqualTo("he");
        assertThat(created.version()).isZero();
        for (String nullable : List.of("completedAt", "archivedAt", "cancelledAt", "venueAddress", "invitationMessage")) {
            assertThat(created.body().has(nullable) && created.body().get(nullable).isNull()).as(nullable).isTrue();
        }

        assertThat(rows("SELECT user_id, role FROM wedding.wedding_member WHERE wedding_id = ?", id))
                .containsExactly(Map.of("user_id", owner.id().toString(), "role", "OWNER"));
        assertThat(count("""
                SELECT count(*) FROM wedding.wedding w JOIN identity.workspace ws ON ws.id = w.workspace_id
                 WHERE w.id = ? AND ws.personal_for_user_id = ?
                """, id, owner.id())).isEqualTo(1);
        assertThat(auditActions(id)).as("creating a wedding writes no audit entry").isEmpty();
    }

    @Test
    void everyMemberReadsTheWeddingWithTheirOwnRole() throws Exception {
        assertThat(api.get(owner, path).text("myRole")).isEqualTo("OWNER");
        assertThat(api.get(editor, path).text("myRole")).isEqualTo("EDITOR");
        assertThat(api.get(viewer, path).text("myRole")).isEqualTo("VIEWER");
    }

    /** IAM-5, US-02: a stranger can't tell a real wedding from a random id. */
    @Test
    void aNonMemberGetsTheSameNotFoundAsForAnUnknownId() throws Exception {
        Response real = api.get(stranger, path);
        Response unknown = api.get(stranger, "/api/v1/weddings/" + UUID.randomUUID());
        assertThat(real.status()).isEqualTo(404);
        assertThat(real.problem()).isEqualTo("not-found");
        assertThat(real.problemShape()).isEqualTo(unknown.problemShape());

        // The same for every wedding-scoped route and method.
        Map<String, Object> patchBody = Map.of("displayName", "x", "version", 0);
        assertThat(api.patchJson(stranger, path, patchBody).problemShape()).isEqualTo(
                api.patchJson(stranger, "/api/v1/weddings/" + UUID.randomUUID(), patchBody).problemShape());
        assertThat(api.postJson(stranger, path + "/cancellation", Map.of("version", 0)).status()).isEqualTo(404);
        assertThat(api.postJson(stranger, path + "/deletion", Map.of("confirmName", "Dana & Noa")).status())
                .isEqualTo(404);
        assertThat(api.get(stranger, path + "/members").status()).isEqualTo(404);
        assertThat(api.get(stranger, path + "/meal-options").status()).isEqualTo(404);
        assertThat(api.get(stranger, path + "/member-invites").status()).isEqualTo(404);
        assertThat(api.get(owner, path).status()).as("the wedding is still there").isEqualTo(200);
    }

    @Test
    void anonymousCallsAre401() throws Exception {
        assertThat(api.get(null, path).status()).isEqualTo(401);
        assertThat(api.perform(null, api.unsafe(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/v1/weddings")).contentType(MediaType.APPLICATION_JSON)
                .content(api.write(WeddingApi.weddingBody(Map.of())))).status()).isEqualTo(401);
    }

    // ---- validation (API.md §A4, PROBLEM_TYPES §5) -------------------------------------------

    @Test
    void createValidationReportsClosedFieldCodes() throws Exception {
        Map<String, Object> body = new HashMap<>(WeddingApi.weddingBody(Map.of()));
        body.remove("partner1Name");
        body.put("displayName", "x".repeat(201));
        body.put("timeZone", "+02:00");
        body.put("currency", "XYZ");
        body.put("expectedGuestCount", 9999);
        body.put("eventDate", LocalDate.now().minusDays(2).toString());
        Response invalid = api.postJson(owner, "/api/v1/weddings", body);
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.problem()).isEqualTo("validation-failed");
        assertThat(invalid.fieldErrors()).containsAllEntriesOf(Map.of(
                "/displayName", "TOO_LONG", "/partner1Name", "REQUIRED", "/timeZone", "INVALID_TIME_ZONE",
                "/currency", "INVALID_CURRENCY", "/expectedGuestCount", "OUT_OF_RANGE"));

        Response past = api.postJson(owner, "/api/v1/weddings", WeddingApi.weddingBody(Map.of(
                "eventDate", LocalDate.now().minusDays(2).toString())));
        assertThat(past.fieldErrors()).containsExactly(Map.entry("/eventDate", "DATE_IN_PAST"));

        Response deadline = api.postJson(owner, "/api/v1/weddings", WeddingApi.weddingBody(Map.of(
                "rsvpDeadline", LocalDate.now().plusYears(2).toString())));
        assertThat(deadline.fieldErrors()).containsExactly(Map.entry("/rsvpDeadline", "DEADLINE_AFTER_EVENT"));
    }

    @Test
    void unreadableBodiesAndUnknownPropertiesAreFieldErrors() throws Exception {
        assertThat(api.postJson(owner, "/api/v1/weddings", WeddingApi.weddingBody(Map.of("status", "ARCHIVED")))
                .fieldErrors()).containsExactly(Map.entry("/status", "UNKNOWN_PROPERTY"));
        assertThat(api.postJson(owner, "/api/v1/weddings", WeddingApi.weddingBody(Map.of("eventDate", "June 1st")))
                .fieldErrors()).containsExactly(Map.entry("/eventDate", "INVALID_FORMAT"));
        assertThat(api.postJson(owner, "/api/v1/weddings", "{not json").fieldErrors())
                .containsExactly(Map.entry("", "MALFORMED_BODY"));
        assertThat(api.patchJson(owner, path, Map.of("locale", "fr", "version", 0)).fieldErrors())
                .containsExactly(Map.entry("/locale", "UNKNOWN_VALUE"));
    }

    @Test
    void patchNeedsTheMergePatchMediaTypeAndAVersion() throws Exception {
        Response wrongType = api.perform(owner, api.unsafe(patch(path)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":0}"));
        assertThat(wrongType.status()).isEqualTo(415);
        Response noVersion = api.patchJson(owner, path, Map.of("displayName", "New"));
        assertThat(noVersion.status()).isEqualTo(400);
        assertThat(noVersion.code()).isEqualTo("VERSION_REQUIRED");
        assertThat(noVersion.fieldErrors()).containsExactly(Map.entry("/version", "VERSION_REQUIRED"));
    }

    // ---- update (WED-2, CONC §10) --------------------------------------------------------------

    @Test
    void anEditorPatchesAbsentKeepsNullClearsAndTheVersionMoves() throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", "Renamed");
        body.put("partner2Name", null);
        body.put("version", 0);
        Response updated = api.patchJson(editor, path, body);

        assertThat(updated.status()).isEqualTo(200);
        assertThat(updated.text("displayName")).isEqualTo("Renamed");
        assertThat(updated.body().get("partner2Name").isNull()).isTrue();
        assertThat(updated.text("venueName")).isEqualTo("Garden");
        assertThat(updated.text("myRole")).isEqualTo("EDITOR");
        assertThat(updated.version()).isEqualTo(1);

        // A no-op patch doesn't bump the version.
        assertThat(api.patchJson(editor, path, Map.of("displayName", "Renamed", "version", 1)).version()).isEqualTo(1);
    }

    /** D-85: the couple's contact email is set on create, changed and cleared by patch, and validated. */
    @Test
    void theContactEmailIsSetChangedClearedAndValidated() throws Exception {
        Response created = api.postJson(owner, "/api/v1/weddings", WeddingApi.weddingBody(Map.of(
                "contactEmail", "  Dana.Noa@Example.test ")));
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.text("contactEmail")).isEqualTo("Dana.Noa@Example.test");   // trimmed, case kept
        assertThat(rows("SELECT contact_email FROM wedding.wedding WHERE id = ?", created.id()))
                .containsExactly(Map.of("contact_email", "Dana.Noa@Example.test"));

        assertThat(api.get(viewer, path).body().get("contactEmail").isNull()).isTrue();   // not set yet
        Response set = api.patchJson(editor, path, Map.of("contactEmail", "couple@example.test", "version", 0));
        assertThat(set.status()).isEqualTo(200);
        assertThat(set.text("contactEmail")).isEqualTo("couple@example.test");
        assertThat(set.version()).isEqualTo(1);
        assertThat(api.get(viewer, path).text("contactEmail")).isEqualTo("couple@example.test");

        Map<String, Object> clear = new HashMap<>();
        clear.put("contactEmail", null);
        clear.put("version", 1);
        Response cleared = api.patchJson(editor, path, clear);
        assertThat(cleared.body().get("contactEmail").isNull()).isTrue();
        assertThat(cleared.version()).isEqualTo(2);
        Map<String, Object> blank = new HashMap<>(Map.of("contactEmail", "   ", "version", 2));
        assertThat(api.patchJson(editor, path, blank).version()).isEqualTo(2);   // blank = cleared = no change

        for (String invalid : List.of("couple", "couple@localhost", "a b@example.test", "<x>@example.test",
                "x@example.test, y@example.test", "a..b@example.test", "x(y)@example.test", "dana@דוגמה.test",
                "x".repeat(310) + "@example.test")) {
            Response refused = api.patchJson(editor, path, Map.of("contactEmail", invalid, "version", 2));
            assertThat(refused.status()).as(invalid).isEqualTo(400);
            assertThat(refused.fieldErrors()).as(invalid).containsExactly(Map.entry("/contactEmail", "INVALID_EMAIL"));
        }
        assertThat(api.postJson(owner, "/api/v1/weddings", WeddingApi.weddingBody(Map.of("contactEmail", "nope")))
                .fieldErrors()).containsExactly(Map.entry("/contactEmail", "INVALID_EMAIL"));
        assertThat(api.patchJson(viewer, path, Map.of("contactEmail", "v@example.test", "version", 2)).status())
                .isEqualTo(403);
    }

    @Test
    void aStaleVersionIs409WithTheCurrentVersion() throws Exception {
        assertThat(api.patchJson(owner, path, Map.of("displayName", "First", "version", 0)).status()).isEqualTo(200);
        Response stale = api.patchJson(editor, path, Map.of("displayName", "Second", "version", 0));
        assertThat(stale.status()).isEqualTo(409);
        assertThat(stale.problem()).isEqualTo("stale-version");
        assertThat(stale.body().get("currentVersion").asLong()).isEqualTo(1);
        assertThat(api.get(owner, path).text("displayName")).isEqualTo("First");
    }

    @Test
    void aViewerMayNotEdit() throws Exception {
        Response forbidden = api.patchJson(viewer, path, Map.of("displayName", "x", "version", 0));
        assertThat(forbidden.status()).isEqualTo(403);
        assertThat(forbidden.problem()).isEqualTo("forbidden");
        assertThat(forbidden.code()).isEqualTo("ROLE");
        assertThat(forbidden.text("requiredRole")).isEqualTo("EDITOR");
    }

    // ---- cancellation (WED-3, D-23, D-37) ------------------------------------------------------

    @Test
    void onlyAnOwnerCancelsAndTheWeddingBecomesReadOnly() throws Exception {
        assertThat(api.postJson(editor, path + "/cancellation", Map.of("version", 0)).status()).isEqualTo(403);
        assertThat(api.postJson(owner, path + "/cancellation", Map.of()).code()).isEqualTo("VERSION_REQUIRED");
        assertThat(api.postJson(owner, path + "/cancellation", Map.of("version", 7)).problem())
                .isEqualTo("stale-version");

        Response cancelled = api.postJson(owner, path + "/cancellation", Map.of("version", 0));
        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(cancelled.text("status")).isEqualTo("CANCELLED");
        assertThat(cancelled.body().get("cancelledAt").isNull()).isFalse();
        assertThat(auditActions(wedding)).containsExactly("WEDDING_CANCELLED");
        assertThat(rows("SELECT actor_user_id, target_type, details::text AS details FROM audit.audit_entry "
                + "WHERE wedding_id = ?", wedding).getFirst())
                .containsEntry("actor_user_id", owner.id().toString())
                .containsEntry("target_type", "WEDDING");

        // A second cancel is a write on a read-only wedding.
        Response again = api.postJson(owner, path + "/cancellation", Map.of("version", cancelled.version()));
        assertThat(again.status()).isEqualTo(409);
        assertThat(again.problem()).isEqualTo("wedding-archived");
        assertThat(again.text("weddingStatus")).isEqualTo("CANCELLED");
    }

    @Test
    void aCompletedWeddingCannotBeCancelled() throws Exception {
        forceStatus(wedding, "COMPLETED");
        Response refused = api.postJson(owner, path + "/cancellation", Map.of("version", 1));
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.problem()).isEqualTo("wedding-not-planning");
        assertThat(refused.text("weddingStatus")).isEqualTo("COMPLETED");
    }

    /** D-37, D-47, API.md §B0: on read-only weddings READ, DELETE and MEMBERSHIP pass, WRITE is 409. */
    @ParameterizedTest
    @ValueSource(strings = {"ARCHIVED", "CANCELLED"})
    void readOnlyWeddingsRefuseWritesButAllowReadsMembershipAndDeletion(String status) throws Exception {
        UUID invite = UUID.fromString(api.postJson(owner, path + "/member-invites",
                Map.of("email", "late@example.test", "role", "EDITOR")).text("id"));
        forceStatus(wedding, status);

        assertThat(api.get(viewer, path).status()).isEqualTo(200);
        assertThat(api.get(viewer, path + "/members").status()).isEqualTo(200);
        assertThat(api.get(viewer, path + "/meal-options").status()).isEqualTo(200);
        assertThat(api.get(owner, path + "/member-invites").status()).isEqualTo(200);

        List<Response> writes = new ArrayList<>(List.of(
                api.patchJson(owner, path, Map.of("displayName", "x", "version", 1)),
                api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")),
                api.postJson(owner, path + "/member-invites", Map.of("email", "new@example.test", "role", "EDITOR")),
                api.delete(owner, path + "/member-invites/" + invite)));
        for (Response write : writes) {
            assertThat(write.status()).isEqualTo(409);
            assertThat(write.problem()).isEqualTo("wedding-archived");
            assertThat(write.text("weddingStatus")).isEqualTo(status);
        }
        // A role check still comes first: a viewer gets 403, not 409.
        assertThat(api.patchJson(viewer, path, Map.of("displayName", "x", "version", 1)).status()).isEqualTo(403);

        // MEMBERSHIP (D-47): role changes and leaving still work, including the last owner leaving;
        // demoting the last owner is still refused (CONC §12).
        Response demoteLast = api.patchJson(owner, path + "/members/" + owner.id(),
                Map.of("role", "EDITOR", "version", memberVersion(owner)));
        assertThat(demoteLast.status()).isEqualTo(409);
        assertThat(demoteLast.problem()).isEqualTo("last-owner");
        long editorVersion = memberVersion(editor);
        assertThat(api.patchJson(owner, path + "/members/" + editor.id(),
                Map.of("role", "VIEWER", "version", editorVersion)).status()).isEqualTo(200);
        assertThat(api.delete(viewer, path + "/members/" + viewer.id()).status()).isEqualTo(204);
        assertThat(api.delete(owner, path + "/members/" + owner.id()).status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND role = 'OWNER'",
                wedding)).isZero();
        // The remaining member still reads it; nobody can promote anyone now.
        assertThat(api.get(editor, path).status()).isEqualTo(200);
        assertThat(api.patchJson(editor, path + "/members/" + editor.id(),
                Map.of("role", "OWNER", "version", memberVersion(editor))).status()).isEqualTo(403);
    }

    /**
     * CONC §12 test list: demoting the last OWNER is refused on every status, including the
     * read-only ones where leaving is allowed (D-47); promoting someone still works there.
     */
    @ParameterizedTest
    @ValueSource(strings = {"COMPLETED", "ARCHIVED", "CANCELLED"})
    void theLastOwnerCannotBeDemotedOnAnEndedWeddingButPromotionWorks(String status) throws Exception {
        forceStatus(wedding, status);
        Response demote = api.patchJson(owner, path + "/members/" + owner.id(),
                Map.of("role", "VIEWER", "version", memberVersion(owner)));
        assertThat(demote.status()).isEqualTo(409);
        assertThat(demote.problem()).isEqualTo("last-owner");
        assertThat(demote.text("weddingId")).isEqualTo(wedding.toString());

        Response promote = api.patchJson(owner, path + "/members/" + editor.id(),
                Map.of("role", "OWNER", "version", memberVersion(editor)));
        assertThat(promote.status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND role = 'OWNER'",
                wedding)).isEqualTo(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PLANNING", "COMPLETED", "ARCHIVED", "CANCELLED"})
    void deletionWorksOnEveryStatus(String status) throws Exception {
        if (!status.equals("PLANNING")) {
            forceStatus(wedding, status);
        }
        assertThat(api.postJson(owner, path + "/deletion", Map.of("confirmName", " Dana & Noa ")).status())
                .isEqualTo(204);
        assertThat(api.get(owner, path).status()).isEqualTo(404);
    }

    // ---- deletion (WED-6, D-28) ----------------------------------------------------------------

    @Test
    void deletionNeedsTheOwnerAndTheExactNameThenRemovesEverythingButTheAudit() throws Exception {
        api.postJson(owner, path + "/meal-options", Map.of("name", "Fish"));
        UUID invite = UUID.fromString(api.postJson(owner, path + "/member-invites",
                Map.of("email", "partner@example.test", "role", "OWNER")).text("id"));
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE wedding_id = ?", wedding)).isEqualTo(1);

        assertThat(api.postJson(editor, path + "/deletion", Map.of("confirmName", "Dana & Noa")).status())
                .isEqualTo(403);
        Response mismatch = api.postJson(owner, path + "/deletion", Map.of("confirmName", "dana & noa"));
        assertThat(mismatch.status()).isEqualTo(400);
        assertThat(mismatch.code()).isEqualTo("CONFIRMATION_MISMATCH");
        assertThat(mismatch.fieldErrors()).containsExactly(Map.entry("/confirmName", "CONFIRMATION_MISMATCH"));
        assertThat(api.postJson(owner, path + "/deletion", Map.of()).fieldErrors())
                .containsExactly(Map.entry("/confirmName", "REQUIRED"));

        assertThat(api.postJson(owner, path + "/deletion", Map.of("confirmName", "Dana & Noa")).status())
                .isEqualTo(204);

        for (String table : List.of("wedding.wedding WHERE id = ?", "wedding.wedding_member WHERE wedding_id = ?",
                "wedding.meal_option WHERE wedding_id = ?", "wedding.member_invite WHERE wedding_id = ?",
                // D-28: OutboundEmails.cancelAll deletes the wedding's queue rows (and their attempts).
                "notification.email_message WHERE wedding_id = ?",
                "notification.email_attempt WHERE wedding_id = ?")) {
            assertThat(count("SELECT count(*) FROM " + table, wedding)).as(table).isZero();
        }
        assertThat(auditActions(wedding)).containsExactly("INVITE_CREATED", "WEDDING_DELETED");
        assertThat(rows("SELECT target_id FROM audit.audit_entry WHERE wedding_id = ? AND action = 'INVITE_CREATED'",
                wedding).getFirst().get("target_id")).isEqualTo(invite.toString());
        assertThat(api.get(editor, path).status()).isEqualTo(404);
    }

    private long memberVersion(User member) throws Exception {
        Response members = api.get(owner, path + "/members");
        if (members.status() != 200) {
            members = api.get(member, path + "/members");
        }
        for (var m : members.body()) {
            if (m.get("userId").asString().equals(member.id().toString())) {
                return m.get("version").asLong();
            }
        }
        throw new AssertionError("not a member: " + member.id());
    }
}
