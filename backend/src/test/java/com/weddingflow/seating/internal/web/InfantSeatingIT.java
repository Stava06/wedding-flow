package com.weddingflow.seating.internal.web;

import static com.weddingflow.support.WeddingApi.count;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-111 (PRD SEAT-18): an infant sits with its family. An infant is seated or moved only to a
 * table where a non-infant member of its household sits; when the last of them leaves the table
 * (moved or unseated) the household's infants there go along; an infants-only household is exempt;
 * group tables leave out infants whose family isn't seated with them. Also the owner's second
 * report (2026-12-21): a table's {@code seatsTaken} always equals its seat-taking guests as the plan
 * shows them (D-19), on every path that seats, moves or changes an infant.
 */
class InfantSeatingIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    WeddingApi api;
    User alice;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        wedding = api.createWedding(alice).id();
        path = "/api/v1/weddings/" + wedding + "/seating";
    }

    // ---- seating an infant ------------------------------------------------------------------------

    @Test
    void anInfantAloneIsRefusedAndWithAParentIsSeated() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);

        Response alone = assign(cohens.get("Baby"), t1);
        assertThat(alone.status()).isEqualTo(409);
        assertThat(alone.problem()).isEqualTo("infant-without-family");
        assertThat(alone.body().get("guestId").asString()).isEqualTo(cohens.get("Baby").toString());
        assertThat(alone.body().get("householdId").asString()).isEqualTo(householdOf(cohens.get("Dana")).toString());
        assertThat(alone.body().get("tableId").asString()).isEqualTo(t1.toString());
        assertThat(count("SELECT count(*) FROM seating.seat_assignment WHERE wedding_id = ?", wedding)).isZero();

        assertThat(assign(cohens.get("Dana"), t1).status()).isEqualTo(201);
        Response withParent = assign(cohens.get("Baby"), t1);
        assertThat(withParent.status()).isEqualTo(201);
        assertThat(withParent.body().get("takesSeat").asBoolean()).isFalse();

        // Splitting the infant from the family (the owner's first report) is refused too.
        Response split = move(cohens.get("Baby"), t2, t1);
        assertThat(split.problem()).isEqualTo("infant-without-family");
        assertThat(tableOf(cohens.get("Baby"))).isEqualTo(t1);
        assertInvariant();
    }

    @Test
    void anInfantMayMoveToAnotherTableWhereFamilySits() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Avi"), infant("Baby", false));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Avi"), t2);
        assign(cohens.get("Baby"), t1);

        assertThat(move(cohens.get("Baby"), t2, t1).status()).isEqualTo(200);
        assertThat(tableOf(cohens.get("Baby"))).isEqualTo(t2);
        assertInvariant();
    }

    @Test
    void aHouseholdOfOnlyInfantsIsExempt() throws Exception {
        Map<String, UUID> twins = household("Twins", infant("Ella", false), infant("Noa", true));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);

        assertThat(assign(twins.get("Ella"), t1).status()).isEqualTo(201);
        assertThat(assign(twins.get("Noa"), t2).status()).isEqualTo(201);
        assertThat(move(twins.get("Ella"), t2, t1).status()).isEqualTo(200);
        assertInvariant();
    }

    // ---- the family leaves: infants go along --------------------------------------------------------

    @Test
    void movingTheLastParentTakesTheInfantsAlong() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Avi"), infant("Baby", false),
                infant("Tiny", true));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Avi"), t1);
        assign(cohens.get("Baby"), t1);
        assign(cohens.get("Tiny"), t1);

        assertThat(move(cohens.get("Avi"), t2, t1).status()).isEqualTo(200);
        assertThat(tableOf(cohens.get("Baby"))).as("Dana is still there").isEqualTo(t1);

        assertThat(move(cohens.get("Dana"), t2, t1).status()).isEqualTo(200);
        assertThat(tableOf(cohens.get("Baby"))).isEqualTo(t2);
        assertThat(tableOf(cohens.get("Tiny"))).isEqualTo(t2);
        assertThat(seatsTaken(t1)).isZero();
        assertThat(seatsTaken(t2)).as("Dana, Avi and Tiny; Baby takes no seat").isEqualTo(3);
        assertInvariant();
    }

    @Test
    void aMoveWhoseInfantsDoNotFitIsRefusedAsAWhole() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Tiny", true));
        UUID t1 = table("One", 10);
        UUID small = table("Small", 1);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Tiny"), t1);

        Response full = move(cohens.get("Dana"), small, t1);
        assertThat(full.problem()).isEqualTo("capacity-exceeded");
        assertThat(full.body().get("tableId").asString()).isEqualTo(small.toString());
        assertThat(tableOf(cohens.get("Dana"))).isEqualTo(t1);
        assertThat(tableOf(cohens.get("Tiny"))).isEqualTo(t1);

        // A seatless infant always fits (D-19): the same move with Baby on a lap succeeds.
        Map<String, UUID> levis = household("The Levis", adult("Ori"), infant("Baby", false));
        UUID other = table("Other", 1);
        assign(levis.get("Ori"), t1);
        assign(levis.get("Baby"), t1);
        assertThat(move(levis.get("Ori"), other, t1).status()).isEqualTo(200);
        assertThat(tableOf(levis.get("Baby"))).isEqualTo(other);
        assertInvariant();
    }

    @Test
    void unseatingTheLastParentUnseatsTheInfants() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Avi"), infant("Baby", false));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Avi"), t1);
        assign(cohens.get("Baby"), t1);

        assertThat(api.delete(alice, path + "/assignments/" + cohens.get("Avi")).status()).isEqualTo(204);
        assertThat(tableOf(cohens.get("Baby"))).as("Dana is still there").isEqualTo(t1);
        assertThat(api.delete(alice, path + "/assignments/" + cohens.get("Dana")).status()).isEqualTo(204);
        assertThat(tableOf(cohens.get("Baby"))).isNull();
        // Unseating an infant on its own is always fine.
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);
        assertThat(api.delete(alice, path + "/assignments/" + cohens.get("Baby")).status()).isEqualTo(204);
        assertThat(tableOf(cohens.get("Dana"))).isEqualTo(t1);
    }

    @Test
    void anotherWeddingsInfantOrTableIsNotFound() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        User bob = api.signIn("bob");
        UUID other = api.createWedding(bob).id();
        String otherPath = "/api/v1/weddings/" + other + "/seating";
        UUID theirs = api.postJson(bob, otherPath + "/tables", Map.of("name", "Theirs", "capacity", 5)).id();

        assertThat(api.postJson(bob, otherPath + "/assignments", Map.of("guestId", cohens.get("Baby"),
                "tableId", theirs)).problem()).isEqualTo("not-found");
        assertThat(assign(cohens.get("Baby"), theirs).problem()).isEqualTo("not-found");
        assertThat(api.delete(bob, otherPath + "/assignments/" + cohens.get("Dana")).status()).isEqualTo(204);
        assertThat(tableOf(cohens.get("Dana"))).as("bob's unassign touches only his wedding").isEqualTo(t1);
    }

    // ---- group tables (D-96) ----------------------------------------------------------------------------

    @Test
    void groupTablesKeepInfantsWithTheirFamily() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        Map<String, UUID> levis = household("The Levis", adult("Ori"), infant("Tiny", false));
        UUID tag = api.postJson(alice, "/api/v1/weddings/" + wedding + "/tags", Map.of("name", "School")).id();
        tagGuest(cohens.get("Dana"), tag);
        tagGuest(cohens.get("Baby"), tag);
        tagGuest(levis.get("Tiny"), tag);                  // Tiny's family isn't in the group

        Response group = api.postJson(alice, path + "/tables/from-tag", Map.of("tagId", tag));
        assertThat(group.status()).as(String.valueOf(group.body())).isBetween(200, 201);
        assertThat(group.body().get("skippedInfantsWithoutFamily").asInt()).isEqualTo(1);
        List<String> seated = new ArrayList<>();
        group.body().get("seatedGuestIds").forEach(g -> seated.add(g.asString()));
        assertThat(seated).containsExactlyInAnyOrder(cohens.get("Dana").toString(), cohens.get("Baby").toString());
        assertThat(tableOf(levis.get("Tiny"))).isNull();

        Response byHousehold = api.postJson(alice, path + "/tables/from-households",
                Map.of("householdIds", List.of(householdOf(levis.get("Ori")))));
        assertThat(byHousehold.body().get("skippedInfantsWithoutFamily").asInt()).isZero();
        assertThat(tableOf(levis.get("Tiny"))).isEqualTo(tableOf(levis.get("Ori")));
        assertInvariant();
    }

    // ---- bug 2: the count matches the chips ------------------------------------------------------------

    @Test
    void aTablesSeatCountFollowsItsInfantsOnEveryPath() throws Exception {
        Map<String, UUID> family = household("Lindqvists", adult("Erik"), adult("Saga"), infant("Baby", false));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        for (String name : List.of("Erik", "Saga", "Baby")) {
            assertThat(assign(family.get(name), t1).status()).isEqualTo(201);
        }
        assertInvariant();
        assertThat(seatsTaken(t1)).isEqualTo(2);

        // The infant needs a seat after all, and then doesn't again (CONCURRENCY §13).
        String baby = "/api/v1/weddings/" + wedding + "/guests/" + family.get("Baby");
        assertThat(api.patchJson(alice, baby, Map.of("needsSeat", true, "version", 0)).status()).isEqualTo(200);
        assertThat(seatsTaken(t1)).isEqualTo(3);
        assertInvariant();
        assertThat(api.patchJson(alice, baby, Map.of("needsSeat", false, "version", 1)).status()).isEqualTo(200);
        assertInvariant();

        // An adult seated, then recorded as an infant (the D-19 default applies: no seat).
        String saga = "/api/v1/weddings/" + wedding + "/guests/" + family.get("Saga");
        assertThat(api.patchJson(alice, saga, Map.of("ageGroup", "INFANT", "version", 0)).status()).isEqualTo(200);
        assertThat(seatsTaken(t1)).isEqualTo(1);
        assertInvariant();

        // The family moves: the infants go along and the counts follow.
        assertThat(move(family.get("Erik"), t2, t1).status()).isEqualTo(200);
        assertThat(seatsTaken(t1)).isZero();
        assertThat(seatsTaken(t2)).isEqualTo(1);
        assertInvariant();
    }

    // ---- helpers --------------------------------------------------------------------------------------

    private static Map<String, Object> adult(String name) {
        return Map.of("firstName", name);
    }

    private static Map<String, Object> infant(String name, boolean needsSeat) {
        return Map.of("firstName", name, "ageGroup", "INFANT", "needsSeat", needsSeat);
    }

    @SafeVarargs
    private Map<String, UUID> household(String name, Map<String, Object>... members) throws Exception {
        Response created = api.postJson(alice, "/api/v1/weddings/" + wedding + "/households",
                Map.of("displayName", name, "guests", List.of(members)));
        assertThat(created.status()).isEqualTo(201);
        Map<String, UUID> ids = new HashMap<>();
        created.body().get("members").forEach(m -> ids.put(m.get("firstName").asString(),
                UUID.fromString(m.get("id").asString())));
        attendance.attending(ids.values());
        return ids;
    }

    private UUID table(String name, int capacity) throws Exception {
        return api.postJson(alice, path + "/tables", Map.of("name", name, "capacity", capacity)).id();
    }

    private Response assign(UUID guest, UUID table) {
        try {
            return api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Response move(UUID guest, UUID to, UUID from) throws Exception {
        return api.perform(alice, api.unsafe(MockMvcRequestBuilders.put(path + "/assignments/" + guest)
                .contentType("application/json")
                .content(api.write(Map.of("tableId", to, "fromTableId", from)))));
    }

    private void tagGuest(UUID guest, UUID tag) throws Exception {
        String guestPath = "/api/v1/weddings/" + wedding + "/guests/" + guest;
        long version = api.get(alice, guestPath).body().get("version").asLong();
        assertThat(api.patchJson(alice, guestPath, Map.of("tagIds", List.of(tag), "version", version)).status())
                .isEqualTo(200);
    }

    private UUID householdOf(UUID guest) throws Exception {
        return UUID.fromString(api.get(alice, "/api/v1/weddings/" + wedding + "/guests/" + guest).body()
                .get("householdId").asString());
    }

    private UUID tableOf(UUID guest) throws Exception {
        for (JsonNode g : api.get(alice, path).body().get("guests")) {
            if (g.get("guestId").asString().equals(guest.toString())) {
                return g.get("tableId").isNull() ? null : UUID.fromString(g.get("tableId").asString());
            }
        }
        return null;
    }

    private int seatsTaken(UUID table) throws Exception {
        for (JsonNode t : api.get(alice, path).body().get("tables")) {
            if (t.get("id").asString().equals(table.toString())) {
                return t.get("seatsTaken").asInt();
            }
        }
        throw new AssertionError("no table " + table);
    }

    /** Every table's {@code seatsTaken} is the number of its guests who take a seat as the plan shows them (D-19). */
    private void assertInvariant() throws Exception {
        JsonNode plan = api.get(alice, path).body();
        Map<String, Boolean> takes = new HashMap<>();
        plan.get("guests").forEach(g -> takes.put(g.get("guestId").asString(),
                !g.get("ageGroup").asString().equals("INFANT") || g.get("needsSeat").asBoolean()));
        for (JsonNode t : plan.get("tables")) {
            int expected = 0;
            for (JsonNode a : t.get("assignments")) {
                assertThat(a.get("takesSeat").asBoolean()).as(a.toString())
                        .isEqualTo(takes.get(a.get("guestId").asString()));
                expected += takes.get(a.get("guestId").asString()) ? 1 : 0;
            }
            assertThat(t.get("seatsTaken").asInt()).as(t.toString()).isEqualTo(expected);
        }
    }
}
