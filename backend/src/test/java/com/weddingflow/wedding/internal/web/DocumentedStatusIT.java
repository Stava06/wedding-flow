package com.weddingflow.wedding.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * The contract's success statuses are the real ones (API.md §B): every operation in the generated
 * document is called once on its happy path, and the status it returns must be the only 2xx the
 * document lists for it; a documented 201 must also come with a {@code Location} header. springdoc
 * derives the status from annotations, not from what a {@code ResponseEntity} returns, so without
 * this a create could be documented as 200 while answering 201. A new operation fails the test
 * until it is added here.
 */
class DocumentedStatusIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    List<EmailContentProvider> providers;

    @Autowired
    TenantContext tenant;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    ScriptedAttendance attendance;

    @Test
    void everyOperationReturnsItsDocumentedSuccessStatus() throws Exception {
        WeddingApi api = new WeddingApi(mvc, json);
        User owner = api.signIn("owner");
        User bob = api.signIn("bob");
        User partner = api.signIn("partner");
        Map<String, Response> actual = new LinkedHashMap<>();

        actual.put("getMe", api.get(owner, "/api/v1/users/me"));
        Response wedding = api.createWedding(owner);
        actual.put("createWedding", wedding);
        UUID id = wedding.id();
        String path = "/api/v1/weddings/" + id;
        actual.put("getWedding", api.get(owner, path));
        actual.put("updateWedding", api.patchJson(owner, path, Map.of("displayName", "Renamed", "version", 0)));

        addMember(id, bob, "EDITOR");
        actual.put("listMembers", api.get(owner, path + "/members"));
        actual.put("updateMemberRole", api.patchJson(owner, path + "/members/" + bob.id(),
                Map.of("role", "VIEWER", "version", 0)));
        actual.put("removeMember", api.delete(owner, path + "/members/" + bob.id()));

        Response option = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish"));
        actual.put("createMealOption", option);
        actual.put("listMealOptions", api.get(owner, path + "/meal-options"));
        actual.put("updateMealOption", api.patchJson(owner, path + "/meal-options/" + option.id(),
                Map.of("name", "Salmon", "version", 0)));
        actual.put("retireMealOption", api.delete(owner, path + "/meal-options/" + option.id()));

        Response invite = api.postJson(owner, path + "/member-invites",
                Map.of("email", partner.email(), "role", "EDITOR"));
        actual.put("createMemberInvite", invite);
        actual.put("listMemberInvites", api.get(owner, path + "/member-invites"));
        actual.put("acceptMemberInvite", api.postJson(partner, "/api/v1/member-invites/acceptance",
                Map.of("token", token(id, invite.id()))));
        Response another = api.postJson(owner, path + "/member-invites",
                Map.of("email", "later@example.test", "role", "EDITOR"));
        actual.put("revokeMemberInvite", api.delete(owner, path + "/member-invites/" + another.id()));

        // Slice 7.3: households, guests, tags, export (API.md §B4, §B5).
        Response tag = api.postJson(owner, path + "/tags", Map.of("name", "Family"));
        actual.put("createTag", tag);
        actual.put("listTags", api.get(owner, path + "/tags"));
        actual.put("updateTag", api.patchJson(owner, path + "/tags/" + tag.id(), Map.of("name", "Kin", "version", 0)));
        Response household = api.postJson(owner, path + "/households", Map.of("displayName", "The Levis",
                "guests", List.of(Map.of("firstName", "Dana", "tagIds", List.of(tag.id())))));
        actual.put("createHousehold", household);
        Response other = api.postJson(owner, path + "/households", Map.of("displayName", "The Cohens"));
        actual.put("listHouseholds", api.get(owner, path + "/households"));
        actual.put("searchHouseholds", api.postJson(owner, path + "/households/search", Map.of("q", "levi")));
        actual.put("getHousehold", api.get(owner, path + "/households/" + household.id()));
        actual.put("updateHousehold", api.patchJson(owner, path + "/households/" + household.id(),
                Map.of("plusOneAllowance", 1, "version", 0)));
        Response guest = api.postJson(owner, path + "/guests", Map.of("householdId", household.id(),
                "firstName", "Noa"));
        actual.put("createGuest", guest);
        actual.put("listGuests", api.get(owner, path + "/guests"));
        actual.put("searchGuests", api.postJson(owner, path + "/guests/search", Map.of("q", "noa")));
        actual.put("getGuest", api.get(owner, path + "/guests/" + guest.id()));
        actual.put("updateGuest", api.patchJson(owner, path + "/guests/" + guest.id(),
                Map.of("lastName", "Levi", "version", 0)));
        actual.put("bulkTagGuests", api.postJson(owner, path + "/guests/bulk-tag",
                Map.of("guestIds", List.of(guest.id()), "addTagIds", List.of(tag.id()))));
        // D-119: solo guests from contacts, under an Idempotency-Key.
        actual.put("bulkCreateSoloGuests", api.postJson(owner, path + "/guests/bulk-create",
                Map.of("guests", List.of(Map.of("firstName", "Maya", "tagIds", List.of(tag.id())))),
                Map.of("Idempotency-Key", "documented-status-contacts")));
        // D-116: relation types, guest links, the bulk set of relations.
        Response type = api.postJson(owner, path + "/relation-types", Map.of("name", "Army", "category", "FRIENDS"));
        actual.put("createRelationType", type);
        actual.put("listRelationTypes", api.get(owner, path + "/relation-types"));
        actual.put("updateRelationType", api.patchJson(owner, path + "/relation-types/" + type.id(),
                Map.of("name", "Navy", "version", 0)));
        UUID dana = null;
        for (JsonNode m : api.get(owner, path + "/households/" + household.id()).body().get("members")) {
            if (m.get("firstName").asString().equals("Dana")) {
                dana = UUID.fromString(m.get("id").asString());
            }
        }
        actual.put("bulkSetGuestRelations", api.postJson(owner, path + "/guests/bulk-relations",
                Map.of("guestIds", List.of(dana), "side", "BRIDE", "relationTypeId", type.id())));
        Response guestLink = api.postJson(owner, path + "/guest-links", Map.of("guestAId", dana,
                "guestBId", guest.id(), "label", "Cousins"));
        actual.put("createGuestLink", guestLink);
        actual.put("listGuestLinks", api.get(owner, path + "/guest-links?guestId=" + dana));
        actual.put("updateGuestLink", api.patchJson(owner, path + "/guest-links/" + guestLink.id(),
                Map.of("label", "Best friends", "version", 0)));
        actual.put("deleteGuestLink", api.delete(owner, path + "/guest-links/" + guestLink.id()));
        actual.put("deleteRelationType", api.delete(owner, path + "/relation-types/" + type.id()));
        actual.put("moveGuests", api.postJson(owner, path + "/guests/move", Map.of("targetHouseholdId", other.id(),
                "guests", List.of(Map.of("id", guest.id(), "version", 1, "fromHouseholdId", household.id())))));
        actual.put("eraseGuest", api.postJson(owner, path + "/guests/" + guest.id() + "/erasure", Map.of()));
        actual.put("exportGuests", api.get(owner, path + "/exports/guests.csv"));
        actual.put("deleteGuest", api.delete(owner, path + "/guests/" + guest.id()));
        // The erasure anonymized "The Cohens" (its only member, D-78), which now takes no new members.
        Response doomed = api.postJson(owner, path + "/guests", Map.of("householdId", household.id(),
                "firstName", "Ari"));
        actual.put("bulkDeleteGuests", api.postJson(owner, path + "/guests/bulk-delete",
                Map.of("guestIds", List.of(doomed.id()))));
        actual.put("deleteTag", api.delete(owner, path + "/tags/" + tag.id()));
        actual.put("deleteHousehold", api.delete(owner, path + "/households/" + household.id()));

        // Slice 7.3: CSV import (API.md §B5).
        byte[] csv = "household,first_name,tags\nThe Mizrahis,Avi,Friends\n".getBytes(StandardCharsets.UTF_8);
        Response upload = api.upload(owner, path + "/imports", csv);
        actual.put("createImport", upload);
        actual.put("getImport", api.get(owner, path + "/imports/" + upload.id()));
        actual.put("listImportRows", api.get(owner, path + "/imports/" + upload.id() + "/rows"));
        actual.put("commitImport", api.postJson(owner, path + "/imports/" + upload.id() + "/commit",
                Map.of("version", 0), Map.of("Idempotency-Key", "documented-status-1")));
        Response discarded = api.upload(owner, path + "/imports", csv);
        actual.put("cancelImport", api.delete(owner, path + "/imports/" + discarded.id()));

        // Slice 7.4: invitations (API.md §B6).
        api.postJson(owner, path + "/households", Map.of("displayName", "The Peretz",
                "contactEmail", "peretz@example.test"));   // no members: an empty answer set is a valid save
        String invitations = path + "/invitations";
        Response invitationList = api.get(owner, invitations);
        actual.put("listInvitations", invitationList);
        Response invitationSearch = api.postJson(owner, invitations + "/search", Map.of("q", "peretz"));
        actual.put("searchInvitations", invitationSearch);
        String invitation = invitationSearch.body().get("items").get(0).get("id").asString();
        actual.put("getInvitation", api.get(owner, invitations + "/" + invitation));
        actual.put("sendInvitations", api.postJson(owner, invitations + "/send",
                Map.of("invitationIds", List.of(invitation)), Map.of("Idempotency-Key", "documented-status-2")));
        Response link = api.postJson(owner, invitations + "/" + invitation + "/link", Map.of());
        actual.put("revealInvitationLink", link);

        // Slice 7.5: the public RSVP (API.md §B7) and the history (§B6).
        String guestToken = link.text("url").substring(link.text("url").indexOf('#') + 1);
        Response rsvpPage = publicRsvp(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/api/v1/public/rsvp"), guestToken);
        actual.put("getPublicRsvp", rsvpPage);
        actual.put("submitPublicRsvp", publicRsvp(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put("/api/v1/public/rsvp").contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("rsvpVersion", 0, "answers", List.of()))), guestToken));
        actual.put("listRsvpSubmissions", api.get(owner, invitations + "/" + invitation + "/submissions"));
        // D-125: the couple records the household's answer.
        Response recordForm = api.get(owner, invitations + "/" + invitation + "/rsvp");
        actual.put("getRecordedRsvp", recordForm);
        actual.put("recordRsvp", api.putJson(owner, invitations + "/" + invitation + "/rsvp",
                Map.of("rsvpVersion", recordForm.body().get("rsvpVersion").asLong(), "answers", List.of())));
        actual.put("regenerateInvitationLink",
                api.postJson(owner, invitations + "/" + invitation + "/regenerate", Map.of()));
        actual.put("revokeInvitationLink", api.postJson(owner, invitations + "/" + invitation + "/revoke", Map.of()));

        // D-106: personal links (API.md §B6).
        Response gabays = api.postJson(owner, path + "/households", Map.of("displayName", "The Gabays",
                "guests", List.of(Map.of("firstName", "Yael", "plusOneAllowance", 1))));
        String gabaysInvitation = api.postJson(owner, invitations + "/search", Map.of("q", "gabay"))
                .body().get("items").get(0).get("id").asString();
        String yael = gabays.body().get("members").get(0).get("id").asString();
        String personalPath = invitations + "/" + gabaysInvitation + "/personal/" + yael;
        actual.put("setPersonalLinks", api.putJson(owner, invitations + "/" + gabaysInvitation + "/personal-links",
                Map.of("enabled", true)));
        actual.put("revealPersonalInvitationLink", api.postJson(owner, personalPath + "/link", Map.of()));
        actual.put("regeneratePersonalInvitationLink", api.postJson(owner, personalPath + "/regenerate", Map.of()));
        actual.put("revokePersonalInvitationLink", api.postJson(owner, personalPath + "/revoke", Map.of()));

        // Slice 7.8: seating (API.md §B9). Answers are scripted until invitation exposes RsvpQueries.
        String seating = path + "/seating";
        Response seatingTable = api.postJson(owner, seating + "/tables", Map.of("name", "Family", "capacity", 8));
        actual.put("createTable", seatingTable);
        Response otherTable = api.postJson(owner, seating + "/tables", Map.of("name", "Friends", "capacity", 8));
        actual.put("updateTable", api.patchJson(owner, seating + "/tables/" + seatingTable.id(),
                Map.of("name", "Kin", "rotation", 90, "version", 0)));
        Response seated = api.postJson(owner, path + "/households", Map.of("displayName", "The Azoulays",
                "guests", List.of(Map.of("firstName", "Tal"))));
        UUID seatedGuest = UUID.fromString(seated.body().get("members").get(0).get("id").asString());
        attendance.answer(seatedGuest, RsvpStatus.ATTENDING);
        actual.put("assignSeat", api.postJson(owner, seating + "/assignments",
                Map.of("guestId", seatedGuest, "tableId", seatingTable.id())));
        actual.put("moveSeat", api.perform(owner, api.unsafe(MockMvcRequestBuilders.put(
                        seating + "/assignments/" + seatedGuest).contentType("application/json")
                .content(api.write(Map.of("tableId", otherTable.id(), "fromTableId", seatingTable.id()))))));
        // D-123: the household is already at that table, so nothing moves (200, moved: []).
        actual.put("seatHousehold", api.postJson(owner, seating + "/households/" + seated.id() + "/seat",
                Map.of("tableId", otherTable.id())));
        actual.put("getSeatingPlan", api.get(owner, seating));
        // Seating v2 (D-95…D-99).
        actual.put("updateSeatingPlan", api.patchJson(owner, seating,
                Map.of("defaultTableCapacity", 12, "version", api.get(owner, seating).body().get("planVersion").asLong())));
        actual.put("getTableSuggestion", api.get(owner, seating + "/suggestion"));
        Response inventory = api.postJson(owner, seating + "/tables/bulk-create",
                Map.of("rows", List.of(Map.of("count", 2, "capacity", 10))));
        actual.put("createTables", inventory);
        actual.put("deleteEmptyTables", api.postJson(owner, seating + "/tables/bulk-delete",
                Map.of("tableIds", List.of(inventory.body().get("tables").get(0).get("id").asString()))));
        Response groupHousehold = api.postJson(owner, path + "/households", Map.of("displayName", "The Bitons",
                "guests", List.of(Map.of("firstName", "Rina"))));
        UUID groupGuest = UUID.fromString(groupHousehold.body().get("members").get(0).get("id").asString());
        attendance.answer(groupGuest, RsvpStatus.ATTENDING);
        actual.put("createTablesFromHouseholds", api.postJson(owner, seating + "/tables/from-households",
                Map.of("householdIds", List.of(groupHousehold.id()))));
        UUID groupTag = api.postJson(owner, path + "/tags", Map.of("name", "Seating tag")).id();
        Response tagHousehold = api.postJson(owner, path + "/households", Map.of("displayName", "The Ohanas",
                "guests", List.of(Map.of("firstName", "Lia"))));
        UUID tagGuest = UUID.fromString(tagHousehold.body().get("members").get(0).get("id").asString());
        attendance.answer(tagGuest, RsvpStatus.ATTENDING);
        assertThat(api.postJson(owner, path + "/guests/bulk-tag", Map.of("guestIds", List.of(tagGuest),
                "addTagIds", List.of(groupTag))).status()).isLessThan(300);
        actual.put("createTablesFromTag", api.postJson(owner, seating + "/tables/from-tag", Map.of("tagId", groupTag)));
        actual.put("renumberTables", api.postJson(owner, seating + "/tables/renumber", Map.of()));
        Response venueItem = api.postJson(owner, seating + "/venue-items", Map.of("kind", "STAGE"));
        actual.put("createVenueItem", venueItem);
        actual.put("updateVenueItem", api.patchJson(owner, seating + "/venue-items/" + venueItem.id(),
                Map.of("posX", 200, "rotation", 45, "version", 0)));
        actual.put("deleteVenueItem", api.delete(owner, seating + "/venue-items/" + venueItem.id()));
        actual.put("listSeatingAttention", api.get(owner, seating + "/attention"));
        // AI seating suggestion (D-101…D-104), with the fake advisor of TestBeans.
        actual.put("getSeatingPreferences", api.get(owner, seating + "/preferences"));
        actual.put("updateSeatingPreferences", api.patchJson(owner, seating + "/preferences",
                Map.of("instructions", "Family near the stage.",
                        "version", api.get(owner, seating + "/preferences").body().get("version").asLong())));
        Response rule = api.postJson(owner, seating + "/rules", Map.of("kind", "APART",
                "a", Map.of("type", "GUEST", "id", seatedGuest), "b", Map.of("type", "TAG", "id", groupTag)));
        actual.put("createSeatingRule", rule);
        actual.put("deleteSeatingRule", api.delete(owner, seating + "/rules/" + rule.id()));
        Response pin = api.postJson(owner, seating + "/pins", Map.of("subject",
                Map.of("type", "GUEST", "id", seatedGuest), "tableId", otherTable.id()));
        actual.put("createSeatingPin", pin);
        actual.put("deleteSeatingPin", api.delete(owner, seating + "/pins/" + pin.id()));
        Response waiting = api.postJson(owner, path + "/households", Map.of("displayName", "The Peretzes",
                "guests", List.of(Map.of("firstName", "Noa"))));
        attendance.answer(UUID.fromString(waiting.body().get("members").get(0).get("id").asString()),
                RsvpStatus.ATTENDING);
        Response suggestion = api.postJson(owner, seating + "/suggestions", Map.of("mode", "FILL_EMPTY"));
        actual.put("createSeatingSuggestion", suggestion);
        actual.put("getSeatingSuggestion", awaitSuggestion(api, owner, seating + "/suggestions/" + suggestion.id()));
        actual.put("listSeatingSuggestions", api.get(owner, seating + "/suggestions"));
        actual.put("applySeatingSuggestion",
                api.postJson(owner, seating + "/suggestions/" + suggestion.id() + "/apply", Map.of()));
        actual.put("discardSeatingSuggestion", api.delete(owner, seating + "/suggestions/" + suggestion.id()));
        // Slice 7.7: the dashboard (API.md §B8), while tables, seats and invitations exist.
        actual.put("getDashboard", api.get(owner, path + "/dashboard"));
        actual.put("unassignSeat", api.delete(owner, seating + "/assignments/" + seatedGuest));
        actual.put("deleteTable", api.delete(owner, seating + "/tables/" + seatingTable.id()));
        // D-110: the resets and their undo.
        actual.put("resetSeatingByTag", api.postJson(owner, seating + "/reset-by-tag", Map.of("tagId", groupTag)));
        Response reset = api.postJson(owner, seating + "/reset", Map.of("deleteTables", true));
        actual.put("resetSeating", reset);
        actual.put("restoreSeating", api.postJson(owner, seating + "/restore", Map.of(
                "tables", reset.body().get("deletedTables"), "assignments", reset.body().get("unseated"))));

        actual.put("cancelWedding", api.postJson(owner, path + "/cancellation",
                Map.of("version", api.get(owner, path).version())));
        actual.put("deleteWedding", api.postJson(owner, path + "/deletion", Map.of("confirmName", "Renamed")));

        Map<String, Documented> documented = documented(api, owner);
        assertThat(actual.keySet()).as("operations exercised here vs the contract")
                .containsExactlyInAnyOrderElementsOf(documented.keySet());
        documented.forEach((operationId, doc) -> {
            Response response = actual.get(operationId);
            assertThat(doc.successStatuses()).as(operationId + ": documented 2xx")
                    .containsExactly(String.valueOf(response.status()));
            if (doc.successStatuses().contains("201")) {
                assertThat(doc.createdHasLocation()).as(operationId + ": documented Location header").isTrue();
                assertThat(response.raw().getHeader("Location")).as(operationId + ": Location header")
                        .isNotBlank();
            }
        });
    }

    /** Polls a seating suggestion until its run finished (the fake advisor answers at once). */
    private static Response awaitSuggestion(WeddingApi api, User user, String url) throws Exception {
        for (int i = 0; i < 200; i++) {
            Response r = api.get(user, url);
            String status = r.body().get("status").asString();
            if (!status.equals("PENDING") && !status.equals("RUNNING")) {
                assertThat(status).as(r.body().toString()).isEqualTo("READY");
                return r;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("suggestion still running: " + url);
    }

    record Documented(Set<String> successStatuses, boolean createdHasLocation) {
    }

    private Map<String, Documented> documented(WeddingApi api, User user) throws Exception {
        JsonNode spec = api.get(user, "/v3/api-docs").body();
        Map<String, Documented> operations = new TreeMap<>();
        for (JsonNode pathItem : spec.get("paths")) {
            for (JsonNode operation : pathItem) {
                if (!operation.has("operationId")) {
                    continue;
                }
                Set<String> success = new TreeSet<>();
                operation.get("responses").propertyNames().forEach(code -> {
                    if (code.startsWith("2")) {
                        success.add(code);
                    }
                });
                JsonNode created = operation.get("responses").get("201");
                operations.put(operation.get("operationId").asString(), new Documented(success,
                        created != null && created.has("headers") && created.get("headers").has("Location")));
            }
        }
        assertThat(operations).isNotEmpty();
        return operations;
    }

    /** The invite's token, from the email it would send (as {@code MemberInviteEndpointIT} does). */
    private String token(UUID wedding, UUID invite) {
        EmailContentProvider provider = providers.stream().filter(p -> p.kinds().contains(EmailKind.MEMBER_INVITE))
                .findFirst().orElseThrow();
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        RenderOutcome outcome = tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> provider.render(
                new RenderRequest(WeddingId.of(wedding), EmailKind.MEMBER_INVITE, invite, OptionalLong.empty(),
                        Locale.ENGLISH))));
        String text = ((RenderOutcome.Render) outcome).text();
        int at = text.indexOf("/invite#") + "/invite#".length();
        return text.substring(at, at + 43);
    }

    /** A public RSVP request with the guest's token (D-22), from its own client address. */
    private Response publicRsvp(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                                String token) throws Exception {
        org.springframework.mock.web.MockHttpServletResponse response = mvc.perform(request
                .header("Authorization", "Invitation " + token)
                .with(r -> {
                    r.setRemoteAddr("10.250.0.1");
                    return r;
                })).andReturn().getResponse();
        String content = response.getContentAsString();
        return new Response(response.getStatus(), content.isEmpty() ? null : json.readTree(content), response);
    }
}
