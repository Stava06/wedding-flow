package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.invitation.RsvpSubmitted;
import com.weddingflow.seating.internal.app.AttentionReconciler;
import com.weddingflow.seating.internal.app.RsvpStatus;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.shared.GuestId;
import com.weddingflow.shared.HouseholdId;
import com.weddingflow.shared.InvitationId;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Slice 7.8 (API.md §B9; SEAT-1…9): tables, assignments, moves, the D-15 flag, the reactions to
 * guest and wedding events (LLD §4.2), the guest-list facet, roles and wedding isolation.
 */
class SeatingEndpointIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    @Autowired
    AttentionReconciler reconciler;

    @Autowired
    TenantContext tenant;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    ApplicationEventPublisher events;

    WeddingApi api;
    User alice;
    User viewer;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        viewer = api.signIn("vera");
        wedding = api.createWedding(alice).id();
        addMember(wedding, viewer, "VIEWER");
        path = "/api/v1/weddings/" + wedding + "/seating";
    }

    // ---- tables ---------------------------------------------------------------------------------

    @Test
    void theFirstTableCreatesThePlanAndTablesAreNumberedWhileNamesMayRepeat() throws Exception {
        assertThat(api.get(viewer, path).body().get("planId").isNull()).isTrue();

        Response created = table("Family", 10);
        assertThat(created.status()).isEqualTo(201);
        assertThat(created.raw().getHeader("Location")).endsWith("/seating/tables/" + created.id());
        assertThat(created.body().get("shape").asString()).isEqualTo("ROUND");
        assertThat(created.body().get("seatsTaken").asInt()).isZero();
        assertThat(created.body().get("assignments")).isEmpty();
        table("Friends", 8);
        assertThat(count("SELECT count(*) FROM seating.seating_plan WHERE wedding_id = ?", wedding)).isEqualTo(1);

        // D-97: numbers are the identity, names are labels (D-46's unique index is gone).
        Response duplicate = table("  FAMILY ", 4);
        assertThat(duplicate.status()).isEqualTo(201);
        assertThat(duplicate.body().get("number").asInt()).isEqualTo(3);

        JsonNode plan = api.get(viewer, path).body();
        assertThat(plan.get("planId").asString()).isNotBlank();
        assertThat(plan.get("tables")).extracting(t -> t.get("name").asString())
                .containsExactly("Family", "Friends", "FAMILY");
        assertThat(plan.get("tables")).extracting(t -> t.get("number").asInt()).containsExactly(1, 2, 3);
        assertThat(plan.get("tables")).extracting(t -> t.get("nameSource").asString()).containsOnly("CUSTOM");
    }

    @Test
    void tableInputIsValidated() throws Exception {
        Response invalid = api.postJson(alice, path + "/tables", Map.of("name", " ", "capacity", 31,
                "posX", 100_001));
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.fieldErrors()).containsEntry("/name", "REQUIRED").containsEntry("/capacity", "OUT_OF_RANGE")
                .containsEntry("/posX", "OUT_OF_RANGE");
        Response noCapacity = api.postJson(alice, path + "/tables", Map.of("name", "A"));
        assertThat(noCapacity.fieldErrors()).containsEntry("/capacity", "REQUIRED");
        Response longName = api.postJson(alice, path + "/tables", Map.of("name", "x".repeat(51), "capacity", 5));
        assertThat(longName.fieldErrors()).containsEntry("/name", "TOO_LONG");
    }

    @Test
    void updateTableIsVersionedAndCapacityCannotDropBelowTheSeated() throws Exception {
        UUID t = table("Family", 3).id();
        List<UUID> guests = attendingGuests("Levis", 2);
        guests.forEach(g -> assign(g, t, 201));

        Response renamed = api.patchJson(alice, path + "/tables/" + t, Map.of("name", "Kin", "shape", "RECT",
                "posX", 40, "version", 0));
        assertThat(renamed.status()).isEqualTo(200);
        assertThat(renamed.body().get("version").asLong()).isEqualTo(1);
        assertThat(renamed.body().get("seatsTaken").asInt()).isEqualTo(2);
        assertThat(renamed.body().get("assignments")).hasSize(2);

        Response stale = api.patchJson(alice, path + "/tables/" + t, Map.of("name", "Old", "version", 0));
        assertThat(stale.problem()).isEqualTo("stale-version");

        Response below = api.patchJson(alice, path + "/tables/" + t, Map.of("capacity", 1, "version", 1));
        assertThat(below.status()).isEqualTo(409);
        assertThat(below.problem()).isEqualTo("capacity-below-assigned");
        assertThat(below.body().get("seatsTaken").asInt()).isEqualTo(2);

        Response exact = api.patchJson(alice, path + "/tables/" + t, Map.of("capacity", 2, "version", 1));
        assertThat(exact.status()).isEqualTo(200);
        assertThat(exact.body().get("capacity").asInt()).isEqualTo(2);

        Response cleared = api.patchJson(alice, path + "/tables/" + t, Map.of("name", "", "version", 2));
        assertThat(cleared.fieldErrors()).containsEntry("/name", "REQUIRED");
        Response noVersion = api.patchJson(alice, path + "/tables/" + t, Map.of("name", "X"));
        assertThat(noVersion.fieldErrors()).containsEntry("/version", "VERSION_REQUIRED");
    }

    @Test
    void deletingATableUnseatsItsGuests() throws Exception {
        UUID t = table("Family", 5).id();
        UUID g = attendingGuests("Levis", 1).getFirst();
        assign(g, t, 201);

        assertThat(api.delete(alice, path + "/tables/" + t).status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", g)).isZero();
        assertThat(api.delete(alice, path + "/tables/" + t).problem()).isEqualTo("not-found");
        JsonNode guest = api.get(alice, path).body().get("guests").get(0);
        assertThat(guest.get("tableId").isNull()).isTrue();
    }

    // ---- assignments ----------------------------------------------------------------------------

    @Test
    void onlyAttendingGuestsCanBeSeatedAndOnlyOnce() throws Exception {
        UUID t = table("Family", 5).id();
        UUID other = table("Friends", 5).id();
        List<UUID> guests = guests("Levis", 3);
        attendance.answer(guests.get(1), RsvpStatus.DECLINED);
        attendance.answer(guests.get(2), RsvpStatus.ATTENDING);

        Response noAnswer = api.postJson(alice, path + "/assignments", Map.of("guestId", guests.get(0), "tableId", t));
        assertThat(noAnswer.problem()).isEqualTo("guest-not-attending");
        assertThat(noAnswer.body().get("guestId").asString()).isEqualTo(guests.get(0).toString());
        assertThat(api.postJson(alice, path + "/assignments", Map.of("guestId", guests.get(1), "tableId", t))
                .problem()).isEqualTo("guest-not-attending");

        Response seated = assign(guests.get(2), t, 201);
        assertThat(seated.raw().getHeader("Location")).endsWith("/seating/assignments/" + guests.get(2));
        assertThat(seated.body().get("takesSeat").asBoolean()).isTrue();
        assertThat(seated.body().get("needsAttention").asBoolean()).isFalse();
        assertThat(seated.body().get("attentionReason").isNull()).isTrue();

        Response again = assign(guests.get(2), other, 409);
        assertThat(again.problem()).isEqualTo("guest-already-seated");

        assertThat(api.postJson(alice, path + "/assignments", Map.of("guestId", UUID.randomUUID(), "tableId", t))
                .problem()).isEqualTo("not-found");
        assertThat(api.postJson(alice, path + "/assignments", Map.of("guestId", guests.get(2))).fieldErrors())
                .containsEntry("/tableId", "REQUIRED");
    }

    @Test
    void capacityCountsSeatTakingGuestsOnly() throws Exception {
        UUID t = table("Small", 2).id();
        List<UUID> adults = attendingGuests("Levis", 3);
        assign(adults.get(0), t, 201);
        assign(adults.get(1), t, 201);

        Response full = assign(adults.get(2), t, 409);
        assertThat(full.problem()).isEqualTo("capacity-exceeded");
        assertThat(full.body().get("capacity").asInt()).isEqualTo(2);
        assertThat(full.body().get("seatsTaken").asInt()).isEqualTo(2);
        assertThat(full.body().get("tableId").asString()).isEqualTo(t.toString());

        UUID infant = infant("Levis-baby", false);
        Response lap = assign(infant, t, 201);                     // D-19: an infant on a lap takes no seat
        assertThat(lap.body().get("takesSeat").asBoolean()).isFalse();
        UUID seatedInfant = infant("Cohen-baby", true);
        assertThat(assign(seatedInfant, t, 409).problem()).isEqualTo("capacity-exceeded");
    }

    @Test
    void movesNeedTheCurrentTableAndRoomAtTheDestination() throws Exception {
        UUID t1 = table("One", 5).id();
        UUID t2 = table("Two", 1).id();
        UUID t3 = table("Three", 5).id();
        List<UUID> g = attendingGuests("Levis", 2);
        assign(g.get(0), t1, 201);
        assign(g.get(1), t2, 201);

        Response full = move(g.get(0), t2, t1);
        assertThat(full.problem()).isEqualTo("capacity-exceeded");

        Response moved = move(g.get(0), t3, t1);
        assertThat(moved.status()).isEqualTo(200);
        assertThat(moved.body().get("tableId").asString()).isEqualTo(t3.toString());

        Response stale = move(g.get(0), t2, t1);
        assertThat(stale.problem()).isEqualTo("seat-changed");
        assertThat(stale.body().get("guestId").asString()).isEqualTo(g.get(0).toString());

        Response same = move(g.get(0), t3, t3);
        assertThat(same.fieldErrors()).containsEntry("/tableId", "MOVE_TARGET_IS_SOURCE");

        attendance.answer(g.get(0), RsvpStatus.DECLINED);
        assertThat(move(g.get(0), t1, t3).problem()).isEqualTo("guest-not-attending");
    }

    @Test
    void unassignIsIdempotent() throws Exception {
        UUID t = table("Family", 5).id();
        UUID g = attendingGuests("Levis", 1).getFirst();
        assign(g, t, 201);

        assertThat(api.delete(alice, path + "/assignments/" + g).status()).isEqualTo(204);
        assertThat(api.delete(alice, path + "/assignments/" + g).status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", g)).isZero();
    }

    // ---- reads, D-15 flag and the guest list ----------------------------------------------------

    @Test
    void thePlanShowsAttendingOrSeatedGuestsWithTheirTable() throws Exception {
        UUID t = table("Family", 5).id();
        List<UUID> g = guests("Levis", 4);
        attendance.attending(List.of(g.get(0), g.get(1)));
        attendance.answer(g.get(3), RsvpStatus.DECLINED);
        guests("Strangers", 1);   // no answer, and no one in the household attends
        assign(g.get(0), t, 201);

        JsonNode plan = api.get(viewer, path).body();
        // D-100: the household's member without an answer is shown too (not placeable); the declined one isn't.
        assertThat(plan.get("guests")).extracting(x -> x.get("guestId").asString())
                .containsExactlyInAnyOrder(g.get(0).toString(), g.get(1).toString(), g.get(2).toString());
        assertThat(find(plan.get("guests"), g.get(2)).get("rsvpStatus").asString()).isEqualTo("NO_ANSWER");
        JsonNode seated = find(plan.get("guests"), g.get(0));
        assertThat(seated.get("tableId").asString()).isEqualTo(t.toString());
        assertThat(seated.get("householdName").asString()).isEqualTo("Levis");
        assertThat(seated.get("rsvpStatus").asString()).isEqualTo("ATTENDING");
        assertThat(seated.get("ageGroup").asString()).isEqualTo("ADULT");
        assertThat(find(plan.get("guests"), g.get(1)).get("tableId").isNull()).isTrue();
        assertThat(plan.get("tables").get(0).get("assignments").get(0).get("guestId").asString())
                .isEqualTo(g.get(0).toString());
    }

    @Test
    void aSeatedGuestWhoDeclinesIsFlaggedUntilConfirmingAgain() throws Exception {
        UUID t = table("Family", 5).id();
        List<UUID> g = attendingGuests("Levis", 2);
        assign(g.get(0), t, 201);
        UUID household = householdOf(g.get(0));

        attendance.answer(g.get(0), RsvpStatus.DECLINED);
        attendance.answer(g.get(1), RsvpStatus.DECLINED);                // unseated: nothing to flag
        assertThat(reconcile(household, g)).isEqualTo(1);
        assertThat(reconcile(household, g)).as("a duplicate delivery changes nothing").isZero();

        JsonNode items = api.get(viewer, path + "/attention").body();
        assertThat(items).hasSize(1);
        assertThat(items.get(0).get("guestId").asString()).isEqualTo(g.get(0).toString());
        assertThat(items.get(0).get("reason").asString()).isEqualTo("DECLINED");
        assertThat(items.get(0).get("tableName").asString()).isEqualTo("Family");
        assertThat(items.get(0).get("tableNameSource").asString()).as("#78: the SPA localizes by source")
                .isEqualTo("CUSTOM");
        assertThat(items.get(0).get("tableNameGroups")).isEmpty();
        assertThat(items.get(0).get("guestName").get("firstName").asString()).isEqualTo("Guest0");
        JsonNode seat = api.get(viewer, path).body().get("tables").get(0).get("assignments").get(0);
        assertThat(seat.get("needsAttention").asBoolean()).isTrue();
        assertThat(seat.get("attentionSince").asString()).isNotBlank();
        assertThat(api.get(viewer, path).body().get("tables").get(0).get("seatsTaken").asInt())
                .as("a flagged seat still counts (D-15)").isEqualTo(1);
        assertThat(guestList("NEEDS_ATTENTION")).containsExactly(g.get(0).toString());

        attendance.answer(g.get(0), RsvpStatus.ATTENDING);
        assertThat(reconcile(household, g)).isEqualTo(1);
        assertThat(api.get(viewer, path + "/attention").body()).isEmpty();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND table_id = ?", g.get(0),
                t)).as("re-confirming changes nothing else").isEqualTo(1);
    }

    /** US-07 through the durable consumer: an RsvpSubmitted after commit flags the declined seat. */
    @Test
    void theRsvpSubmittedConsumerFlagsADeclinedSeat() throws Exception {
        UUID t = table("Family", 5).id();
        UUID g = attendingGuests("Levis", 1).getFirst();
        assign(g, t, 201);
        attendance.answer(g, RsvpStatus.DECLINED);

        TransactionTemplate tx = new TransactionTemplate(transactions);
        tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> {
            events.publishEvent(new RsvpSubmitted(WeddingId.of(wedding), InvitationId.of(UUID.randomUUID()),
                    HouseholdId.of(householdOfUnchecked(g)), UUID.randomUUID(), Set.of(GuestId.of(g)),
                    Instant.now()));
            return null;
        }));

        Instant deadline = Instant.now().plusSeconds(10);
        while (count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND needs_attention", g) == 0) {
            assertThat(Instant.now()).as("the consumer flagged the seat").isBefore(deadline);
            Thread.sleep(50);
        }
    }

    @Test
    void theGuestListShowsTheSeatingFacet() throws Exception {
        UUID t = table("Family", 5).id();
        List<UUID> g = attendingGuests("Levis", 2);
        assign(g.get(0), t, 201);

        assertThat(guestList("SEATED")).containsExactly(g.get(0).toString());
        assertThat(guestList("UNSEATED")).containsExactly(g.get(1).toString());
        JsonNode item = find(api.get(viewer, "/api/v1/weddings/" + wedding + "/guests").body().get("items"), g.get(0));
        assertThat(item.get("seating").asString()).isEqualTo("SEATED");
        assertThat(item.get("tableId").asString()).isEqualTo(t.toString());
        assertThat(item.get("tableName").asString()).isEqualTo("Family");
        assertThat(item.get("tableNumber").asInt()).isEqualTo(1);
    }

    // ---- guest and wedding events (LLD §4.2) ----------------------------------------------------

    @Test
    void deletingASeatedGuestOrHouseholdRemovesTheSeat() throws Exception {
        UUID t = table("Family", 5).id();
        List<UUID> levis = attendingGuests("Levis", 2);
        List<UUID> cohens = attendingGuests("Cohens", 1);
        levis.forEach(g -> assign(g, t, 201));
        assign(cohens.getFirst(), t, 201);

        assertThat(api.delete(alice, "/api/v1/weddings/" + wedding + "/guests/" + levis.get(0)).status())
                .isEqualTo(204);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ?", levis.get(0))).isZero();

        assertThat(api.delete(alice, "/api/v1/weddings/" + wedding + "/households/" + householdOf(cohens.getFirst()))
                .status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isEqualTo(1);
    }

    @Test
    void anInfantsSeatRequirementFollowsTheGuestAndRespectsCapacity() throws Exception {
        UUID t = table("Small", 1).id();
        UUID adult = attendingGuests("Levis", 1).getFirst();
        UUID infant = infant("Levis-baby", false);
        assign(adult, t, 201);
        assign(infant, t, 201);
        String guestPath = "/api/v1/weddings/" + wedding + "/guests/" + infant;

        Response refused = api.patchJson(alice, guestPath, Map.of("needsSeat", true, "version", 0));
        assertThat(refused.problem()).isEqualTo("capacity-exceeded");
        assertThat(api.get(alice, guestPath).body().get("needsSeat").asBoolean()).as("rolled back").isFalse();

        api.delete(alice, path + "/assignments/" + adult);
        Response accepted = api.patchJson(alice, guestPath, Map.of("needsSeat", true, "version", 0));
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(rows("SELECT takes_seat::text AS v FROM seating.seat_assignment WHERE guest_id = ?", infant)
                .getFirst()).containsEntry("v", "true");
        assertThat(api.patchJson(alice, guestPath, Map.of("needsSeat", false, "version", 1)).status()).isEqualTo(200);
        assertThat(rows("SELECT takes_seat::text AS v FROM seating.seat_assignment WHERE guest_id = ?", infant)
                .getFirst()).containsEntry("v", "false");
    }

    @Test
    void movingASeatedGuestToAnotherHouseholdKeepsTheSeat() throws Exception {
        UUID t = table("Family", 5).id();
        UUID g = attendingGuests("Levis", 1).getFirst();
        assign(g, t, 201);
        UUID from = householdOf(g);
        UUID target = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", "Cohens")).id();

        Response moved = api.postJson(alice, "/api/v1/weddings/" + wedding + "/guests/move", Map.of(
                "targetHouseholdId", target, "guests", List.of(Map.of("id", g, "version", 0, "fromHouseholdId", from))));
        assertThat(moved.status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE guest_id = ? AND table_id = ?", g, t))
                .isEqualTo(1);
    }

    @Test
    void deletingTheWeddingDeletesThePlan() throws Exception {
        UUID t = table("Family", 5).id();
        assign(attendingGuests("Levis", 1).getFirst(), t, 201);
        String name = api.get(alice, "/api/v1/weddings/" + wedding).text("displayName");

        assertThat(api.postJson(alice, "/api/v1/weddings/" + wedding + "/deletion", Map.of("confirmName", name))
                .status()).isEqualTo(204);
        assertThat(count("SELECT count(*) FROM seating.seating_plan WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM seating.seating_table WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isZero();
    }

    // ---- roles and isolation --------------------------------------------------------------------

    @Test
    void viewersReadButCannotEdit() throws Exception {
        UUID t = table("Family", 5).id();
        assertThat(api.get(viewer, path).status()).isEqualTo(200);
        assertThat(api.postJson(viewer, path + "/tables", Map.of("name", "X", "capacity", 2)).problem())
                .isEqualTo("forbidden");
        assertThat(api.delete(viewer, path + "/tables/" + t).problem()).isEqualTo("forbidden");
        assertThat(api.delete(viewer, path + "/assignments/" + UUID.randomUUID()).problem()).isEqualTo("forbidden");
    }

    @Test
    void anotherWeddingsTableOrGuestIsNotFoundAndTheDatabaseRefusesTheMix() throws Exception {
        UUID ours = table("Ours", 5).id();
        UUID guest = attendingGuests("Levis", 1).getFirst();
        User bob = api.signIn("bob");
        UUID other = api.createWedding(bob).id();
        String otherPath = "/api/v1/weddings/" + other + "/seating";
        UUID theirs = api.postJson(bob, otherPath + "/tables", Map.of("name", "Theirs", "capacity", 5)).id();

        assertThat(assign(guest, theirs, 404).problem()).isEqualTo("not-found");
        assertThat(api.postJson(bob, otherPath + "/assignments", Map.of("guestId", guest, "tableId", theirs))
                .problem()).isEqualTo("not-found");
        assertThat(api.get(bob, path).problem()).isEqualTo("not-found");
        assertThat(api.patchJson(alice, otherPath.replace(other.toString(), wedding.toString()) + "/tables/" + theirs,
                Map.of("name", "Mine", "version", 0)).problem()).isEqualTo("not-found");

        // SEAT-6: the composite FKs reject an assignment mixing weddings, even from SQL.
        UUID theirPlan = UUID.fromString(rows("SELECT plan_id::text AS p FROM seating.seating_table WHERE id = ?",
                theirs).getFirst().get("p"));
        assertThatThrownBy(() -> update("""
                INSERT INTO seating.seat_assignment (wedding_id, plan_id, table_id, guest_id, takes_seat,
                                                     assigned_by_user_id)
                VALUES (?, ?, ?, ?, true, ?)""", other, theirPlan, theirs, guest, bob.id()))
                .isInstanceOf(SQLException.class).hasMessageContaining("fk_seat_assignment_guest");
        assertThatThrownBy(() -> update("""
                INSERT INTO seating.seat_assignment (wedding_id, plan_id, table_id, guest_id, takes_seat,
                                                     assigned_by_user_id)
                VALUES (?, ?, ?, ?, true, ?)""", wedding, theirPlan, theirs, guest, alice.id()))
                .isInstanceOf(SQLException.class).hasMessageContaining("fk_seat_assignment_table");
        assertThat(ours).isNotNull();
    }

    // ---- helpers --------------------------------------------------------------------------------

    private Response table(String name, int capacity) throws Exception {
        return api.postJson(alice, path + "/tables", Map.of("name", name, "capacity", capacity));
    }

    private Response assign(UUID guest, UUID table, int expectedStatus) {
        try {
            Response r = api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
            assertThat(r.status()).as(r.body().toString()).isEqualTo(expectedStatus);
            return r;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Response move(UUID guest, UUID to, UUID from) throws Exception {
        return api.perform(alice, api.unsafe(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .put(path + "/assignments/" + guest)
                .contentType("application/json")
                .content(api.write(Map.of("tableId", to, "fromTableId", from)))));
    }

    /** A household with {@code n} adults named Guest0…; returns their ids. */
    private List<UUID> guests(String household, int n) throws Exception {
        List<Map<String, Object>> members = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            members.add(Map.of("firstName", "Guest" + i));
        }
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", household, "guests", members));
        assertThat(created.status()).isEqualTo(201);
        List<UUID> ids = new ArrayList<>();
        created.body().get("members").forEach(m -> ids.add(UUID.fromString(m.get("id").asString())));
        return ids;
    }

    private List<UUID> attendingGuests(String household, int n) throws Exception {
        List<UUID> ids = guests(household, n);
        attendance.attending(ids);
        return ids;
    }

    private UUID infant(String household, boolean needsSeat) throws Exception {
        Map<String, Object> guest = new HashMap<>(Map.of("firstName", "Baby", "ageGroup", "INFANT",
                "needsSeat", needsSeat));
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", household, "guests", List.of(guest)));
        UUID id = UUID.fromString(created.body().get("members").get(0).get("id").asString());
        attendance.answer(id, RsvpStatus.ATTENDING);
        return id;
    }

    private UUID householdOf(UUID guest) throws SQLException {
        return UUID.fromString(rows("SELECT household_id::text AS h FROM guest.guest WHERE id = ?", guest)
                .getFirst().get("h"));
    }

    private UUID householdOfUnchecked(UUID guest) {
        try {
            return householdOf(guest);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private int reconcile(UUID household, List<UUID> guests) {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        return tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> reconciler.reconcile(
                WeddingId.of(wedding), HouseholdId.of(household), guests.stream().map(GuestId::of).toList())));
    }

    private List<String> guestList(String seating) throws Exception {
        List<String> ids = new ArrayList<>();
        api.get(viewer, "/api/v1/weddings/" + wedding + "/guests?seating=" + seating).body().get("items")
                .forEach(i -> ids.add(i.get("id").asString()));
        return ids;
    }

    private static JsonNode find(JsonNode items, UUID id) {
        for (JsonNode item : items) {
            String key = item.has("guestId") ? "guestId" : "id";
            if (item.get(key).asString().equals(id.toString())) {
                return item;
            }
        }
        throw new AssertionError("not found: " + id);
    }
}
