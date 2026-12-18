package com.weddingflow.guest.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.forceStatus;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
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
 * The authorization matrix of THREAT_MODEL §5 for every slice 7.3 operation (API.md §B0, §B4,
 * §B5): a non-member gets 404 without learning whether the wedding exists, a role below the
 * operation's gets 403 {@code ROLE}, and a write ({@code W}) on an archived or cancelled wedding
 * gets 409 {@code wedding-archived}, while reads, erasure ({@code D}) and export pass (D-37).
 * Every refused call leaves the data unchanged.
 */
class GuestAuthorizationIT extends AbstractPostgresIT {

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
    UUID household;
    UUID other;
    UUID guest;
    UUID tag;
    UUID batch;

    static final byte[] CSV = "household,first_name\nThe Mizrahis,Avi\n".getBytes(StandardCharsets.UTF_8);

    enum Role { VIEWER, EDITOR }

    enum Intent { READ, WRITE, DELETE }

    record Operation(String id, Role minRole, Intent intent, Call call) {
    }

    @FunctionalInterface
    interface Call {
        Response as(User user) throws Exception;
    }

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
        tag = api.postJson(owner, path + "/tags", Map.of("name", "VIP")).id();
        household = api.postJson(owner, path + "/households", Map.of("displayName", "Levis")).id();
        other = api.postJson(owner, path + "/households", Map.of("displayName", "Cohens")).id();
        guest = api.postJson(owner, path + "/guests", Map.of("householdId", household, "firstName", "Dana")).id();
        batch = api.upload(owner, path + "/imports", CSV).id();
    }

    private List<Operation> operations() {
        return List.of(
                new Operation("listHouseholds", Role.VIEWER, Intent.READ, u -> api.get(u, path + "/households")),
                new Operation("searchHouseholds", Role.VIEWER, Intent.READ,
                        u -> api.postJson(u, path + "/households/search", Map.of("q", "levi"))),
                new Operation("getHousehold", Role.VIEWER, Intent.READ,
                        u -> api.get(u, path + "/households/" + household)),
                new Operation("createHousehold", Role.EDITOR, Intent.WRITE,
                        u -> api.postJson(u, path + "/households", Map.of("displayName", "New"))),
                new Operation("updateHousehold", Role.EDITOR, Intent.WRITE,
                        u -> api.patchJson(u, path + "/households/" + household, Map.of("notes", "x", "version", 0))),
                new Operation("deleteHousehold", Role.EDITOR, Intent.WRITE,
                        u -> api.delete(u, path + "/households/" + other)),
                new Operation("listGuests", Role.VIEWER, Intent.READ, u -> api.get(u, path + "/guests")),
                new Operation("searchGuests", Role.VIEWER, Intent.READ,
                        u -> api.postJson(u, path + "/guests/search", Map.of("q", "dana"))),
                new Operation("getGuest", Role.VIEWER, Intent.READ, u -> api.get(u, path + "/guests/" + guest)),
                new Operation("createGuest", Role.EDITOR, Intent.WRITE,
                        u -> api.postJson(u, path + "/guests", Map.of("householdId", household, "firstName", "N"))),
                new Operation("updateGuest", Role.EDITOR, Intent.WRITE,
                        u -> api.patchJson(u, path + "/guests/" + guest, Map.of("notes", "x", "version", 0))),
                new Operation("deleteGuest", Role.EDITOR, Intent.WRITE, u -> api.delete(u, path + "/guests/" + guest)),
                new Operation("bulkTagGuests", Role.EDITOR, Intent.WRITE,
                        u -> api.postJson(u, path + "/guests/bulk-tag",
                                Map.of("guestIds", List.of(guest), "addTagIds", List.of(tag)))),
                new Operation("bulkDeleteGuests", Role.EDITOR, Intent.WRITE,
                        u -> api.postJson(u, path + "/guests/bulk-delete", Map.of("guestIds", List.of(guest)))),
                new Operation("moveGuests", Role.EDITOR, Intent.WRITE,
                        u -> api.postJson(u, path + "/guests/move", Map.of("targetHouseholdId", other, "guests",
                                List.of(Map.of("id", guest, "version", 0, "fromHouseholdId", household))))),
                new Operation("listTags", Role.VIEWER, Intent.READ, u -> api.get(u, path + "/tags")),
                new Operation("createTag", Role.EDITOR, Intent.WRITE,
                        u -> api.postJson(u, path + "/tags", Map.of("name", "New"))),
                new Operation("updateTag", Role.EDITOR, Intent.WRITE,
                        u -> api.patchJson(u, path + "/tags/" + tag, Map.of("name", "Renamed", "version", 0))),
                new Operation("deleteTag", Role.EDITOR, Intent.WRITE, u -> api.delete(u, path + "/tags/" + tag)),
                new Operation("eraseGuest", Role.EDITOR, Intent.DELETE,
                        u -> api.postJson(u, path + "/guests/" + guest + "/erasure", Map.of())),
                new Operation("exportGuests", Role.EDITOR, Intent.READ,
                        u -> api.get(u, path + "/exports/guests.csv")),
                new Operation("createImport", Role.EDITOR, Intent.WRITE, u -> api.upload(u, path + "/imports", CSV)),
                new Operation("getImport", Role.EDITOR, Intent.READ, u -> api.get(u, path + "/imports/" + batch)),
                new Operation("listImportRows", Role.EDITOR, Intent.READ,
                        u -> api.get(u, path + "/imports/" + batch + "/rows")),
                new Operation("commitImport", Role.EDITOR, Intent.WRITE,
                        u -> api.postJson(u, path + "/imports/" + batch + "/commit", Map.of("version", 0),
                                Map.of("Idempotency-Key", UUID.randomUUID().toString()))),
                new Operation("cancelImport", Role.EDITOR, Intent.WRITE,
                        u -> api.delete(u, path + "/imports/" + batch)));
    }

    @Test
    void nonMembersGetNotFoundOnEveryOperation() throws Exception {
        Response missingWedding = api.get(stranger, "/api/v1/weddings/" + UUID.randomUUID() + "/guests");
        for (Operation op : operations()) {
            Response response = op.call().as(stranger);
            assertThat(response.status()).as(op.id()).isEqualTo(404);
            assertThat(response.problemShape()).as(op.id() + " reveals nothing").isEqualTo(missingWedding.problemShape());
        }
        assertUnchanged();
    }

    @Test
    void viewersGetForbiddenOnEveryEditorOperation() throws Exception {
        for (Operation op : operations()) {
            if (op.minRole() == Role.EDITOR) {
                Response response = op.call().as(viewer);
                assertThat(response.status()).as(op.id()).isEqualTo(403);
                assertThat(response.code()).as(op.id()).isEqualTo("ROLE");
            }
        }
        assertUnchanged();
    }

    @Test
    void viewersCanReadEveryReadOperation() throws Exception {
        for (Operation op : operations()) {
            if (op.minRole() == Role.VIEWER) {
                assertThat(op.call().as(viewer).status()).as(op.id()).isEqualTo(200);
            }
        }
    }

    @Test
    void writesAreRefusedOnArchivedAndCancelledWeddings() throws Exception {
        for (String status : List.of("ARCHIVED", "CANCELLED")) {
            forceStatus(wedding, status);
            for (Operation op : operations()) {
                if (op.intent() == Intent.WRITE) {
                    Response response = op.call().as(editor);
                    assertThat(response.status()).as(status + " " + op.id()).isEqualTo(409);
                    assertThat(response.problem()).as(status + " " + op.id()).isEqualTo("wedding-archived");
                } else if (op.intent() == Intent.READ) {
                    assertThat(op.call().as(editor).status()).as(status + " " + op.id()).isEqualTo(200);
                }
            }
            assertUnchanged();
        }
    }

    private void assertUnchanged() throws Exception {
        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ? AND version = 0", wedding))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM guest.tag WHERE wedding_id = ? AND version = 0", wedding))
                .isEqualTo(1);
        assertThat(count("SELECT count(*) FROM guest.guest_tag WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM guest.guest WHERE household_id = ?", household)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM guest.import_batch WHERE wedding_id = ? AND status = 'PREVIEWED' "
                + "AND version = 0", wedding)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM platform.idempotency_key WHERE wedding_id = ?", wedding)).isZero();
    }
}
