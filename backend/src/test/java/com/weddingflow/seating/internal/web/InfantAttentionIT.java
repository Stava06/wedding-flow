package com.weddingflow.seating.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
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
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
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
 * D-111 amendment (owner, 2026-12-21: "yes" to flagging rather than blocking): an infant left at
 * its table without an attending non-infant member of its household keeps its seat and needs
 * attention ({@code INFANT_WITHOUT_FAMILY}). The four ways in (an adult changed to an infant, a
 * parent moved to another household, a parent deleted or erased, every non-infant declining), the
 * ways out (a parent seated there, the infant moved to its family, the infant no longer an
 * infant), and wedding isolation.
 */
class InfantAttentionIT extends AbstractPostgresIT {

    private static final String ALONE = "INFANT_WITHOUT_FAMILY";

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
    UUID wedding;
    String path;
    String guests;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        wedding = api.createWedding(alice).id();
        path = "/api/v1/weddings/" + wedding + "/seating";
        guests = "/api/v1/weddings/" + wedding + "/guests/";
    }

    // ---- case 1: a seated guest becomes an infant -------------------------------------------------

    @Test
    void aSeatedGuestChangedToAnInfantAwayFromFamilyIsFlaggedAndClearedWhenNoLongerAnInfant() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Noa"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Noa"), t2);

        // needsSeat stays true: no seat-count change, only the age group (the event still fires).
        assertThat(patch(cohens.get("Noa"), Map.of("ageGroup", "INFANT", "needsSeat", true)).status()).isEqualTo(200);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Noa").toString(), ALONE));
        JsonNode seat = seatOf(cohens.get("Noa"));
        assertThat(seat.get("needsAttention").asBoolean()).isTrue();
        assertThat(seat.get("attentionReason").asString()).isEqualTo(ALONE);
        assertThat(seat.get("attentionSince").asString()).isNotBlank();
        assertThat(tableOf(cohens.get("Noa"))).as("flagged, not unseated").isEqualTo(t2);

        assertThat(patch(cohens.get("Noa"), Map.of("ageGroup", "CHILD")).status()).isEqualTo(200);
        assertThat(attention()).isEmpty();
    }

    @Test
    void theOnlyNonInfantAtTheTableBecomingAnInfantFlagsEveryInfantThere() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);
        assertThat(attention()).isEmpty();

        assertThat(patch(cohens.get("Dana"), Map.of("ageGroup", "INFANT")).status()).isEqualTo(200);
        assertThat(attention()).containsOnly(Map.entry(cohens.get("Dana").toString(), ALONE),
                Map.entry(cohens.get("Baby").toString(), ALONE));
    }

    // ---- case 2: a parent moves to another household (GST-8) --------------------------------------

    @Test
    void aParentMovedToAnotherHouseholdFlagsTheInfantAndMovingBackClearsIt() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        Map<String, UUID> levis = household("The Levis", adult("Ori"));
        UUID cohenHousehold = householdOf(cohens.get("Dana"));
        UUID levisHousehold = householdOf(levis.get("Ori"));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);

        assertThat(moveHousehold(cohens.get("Dana"), cohenHousehold, levisHousehold).status()).isEqualTo(200);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Baby").toString(), ALONE));
        assertThat(tableOf(cohens.get("Dana"))).as("the moved guest keeps the seat (D-100)").isEqualTo(t1);

        assertThat(moveHousehold(cohens.get("Dana"), levisHousehold, cohenHousehold).status()).isEqualTo(200);
        assertThat(attention()).isEmpty();
    }

    @Test
    void anInfantMovedIntoAHouseholdWhoseFamilySitsElsewhereIsFlagged() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        Map<String, UUID> levis = household("The Levis", adult("Ori"));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);
        assign(levis.get("Ori"), t2);

        assertThat(moveHousehold(cohens.get("Baby"), householdOf(cohens.get("Dana")), householdOf(levis.get("Ori")))
                .status()).isEqualTo(200);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Baby").toString(), ALONE));

        // The way out: move the infant to its (new) family's table.
        assertThat(move(cohens.get("Baby"), t2, t1).status()).isEqualTo(200);
        assertThat(attention()).isEmpty();
    }

    // ---- case 3: a parent is deleted or erased ---------------------------------------------------

    @Test
    void aDeletedParentFlagsTheInfantAndMovingTheInfantToTheOtherParentClearsIt() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Avi"), infant("Baby", true));
        UUID t1 = table("One", 10);
        UUID t2 = table("Two", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);
        assign(cohens.get("Avi"), t2);

        assertThat(api.delete(alice, guests + cohens.get("Dana")).status()).isEqualTo(204);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Baby").toString(), ALONE));
        assertThat(seatOf(cohens.get("Baby")).get("takesSeat").asBoolean()).as("still counts (D-19)").isTrue();

        assertThat(move(cohens.get("Baby"), t2, t1).status()).isEqualTo(200);
        assertThat(attention()).isEmpty();
    }

    @Test
    void anErasedParentFlagsTheInfantAndSeatingAParentThereClearsIt() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Avi"), infant("Baby", false));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);

        assertThat(api.postJson(alice, guests + cohens.get("Dana") + "/erasure", Map.of()).status()).isEqualTo(200);
        assertThat(tableOf(cohens.get("Dana"))).as("an erased guest keeps the seat").isEqualTo(t1);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Baby").toString(), ALONE));

        // The way out: a parent is seated at the table.
        assertThat(assign(cohens.get("Avi"), t1).status()).isEqualTo(201);
        assertThat(attention()).isEmpty();
    }

    @Test
    void theLastParentDeletedFromATwoPersonHouseholdFlagsTheInfant() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);

        assertThat(api.delete(alice, guests + cohens.get("Dana")).status()).isEqualTo(204);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Baby").toString(), ALONE));
    }

    // ---- case 4: every non-infant declines --------------------------------------------------------

    @Test
    void everyNonInfantDecliningFlagsTheInfantAndAReconfirmationClearsIt() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Avi"), infant("Baby", false));
        UUID household = householdOf(cohens.get("Dana"));
        UUID t1 = table("One", 10);
        for (String name : List.of("Dana", "Avi", "Baby")) {
            assign(cohens.get(name), t1);
        }
        List<UUID> all = List.copyOf(cohens.values());

        attendance.answer(cohens.get("Dana"), RsvpStatus.DECLINED);
        reconcile(household, all);
        assertThat(attention()).as("Avi still attends at the table")
                .containsExactly(Map.entry(cohens.get("Dana").toString(), "DECLINED"));

        attendance.answer(cohens.get("Avi"), RsvpStatus.DECLINED);
        reconcile(household, all);
        assertThat(attention()).containsOnly(Map.entry(cohens.get("Dana").toString(), "DECLINED"),
                Map.entry(cohens.get("Avi").toString(), "DECLINED"),
                Map.entry(cohens.get("Baby").toString(), ALONE));
        assertThat(reconcile(household, all)).as("a duplicate delivery changes nothing").isZero();

        attendance.answer(cohens.get("Avi"), RsvpStatus.ATTENDING);
        reconcile(household, all);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Dana").toString(), "DECLINED"));
    }

    @Test
    void theInfantsOwnDeclineWinsOverTheFamilyFlag() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        UUID household = householdOf(cohens.get("Dana"));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);
        List<UUID> all = List.copyOf(cohens.values());

        attendance.answer(cohens.get("Dana"), RsvpStatus.DECLINED);
        attendance.answer(cohens.get("Baby"), RsvpStatus.DECLINED);
        reconcile(household, all);
        assertThat(attention()).containsOnly(Map.entry(cohens.get("Dana").toString(), "DECLINED"),
                Map.entry(cohens.get("Baby").toString(), "DECLINED"));

        attendance.answer(cohens.get("Baby"), RsvpStatus.ATTENDING);
        reconcile(household, all);
        assertThat(attention()).as("the baby attends, its only parent doesn't")
                .containsOnly(Map.entry(cohens.get("Dana").toString(), "DECLINED"),
                        Map.entry(cohens.get("Baby").toString(), ALONE));
    }

    @Test
    void theDurableRsvpConsumerFlagsTheInfant() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        UUID household = householdOf(cohens.get("Dana"));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);
        attendance.answer(cohens.get("Dana"), RsvpStatus.DECLINED);

        TransactionTemplate tx = new TransactionTemplate(transactions);
        tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> {
            events.publishEvent(new RsvpSubmitted(WeddingId.of(wedding), InvitationId.of(UUID.randomUUID()),
                    HouseholdId.of(household), UUID.randomUUID(), Set.of(GuestId.of(cohens.get("Dana"))),
                    Instant.now()));
            return null;
        }));
        Instant deadline = Instant.now().plusSeconds(10);
        while (!attention().containsKey(cohens.get("Baby").toString())) {
            assertThat(Instant.now()).as("the consumer flagged the infant").isBefore(deadline);
            Thread.sleep(50);
        }
        assertThat(attention()).containsEntry(cohens.get("Baby").toString(), ALONE);
    }

    @Test
    void unseatingTheAttendingParentLeavesTheInfantWithADeclinedOneFlagged() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Avi"), infant("Baby", false));
        UUID household = householdOf(cohens.get("Dana"));
        UUID t1 = table("One", 10);
        for (String name : List.of("Dana", "Avi", "Baby")) {
            assign(cohens.get(name), t1);
        }
        attendance.answer(cohens.get("Dana"), RsvpStatus.DECLINED);
        reconcile(household, List.copyOf(cohens.values()));
        assertThat(attention()).doesNotContainKey(cohens.get("Baby").toString());

        // D-111 keeps the baby with Dana (still seated); Dana declined, so the baby needs attention.
        assertThat(api.delete(alice, path + "/assignments/" + cohens.get("Avi")).status()).isEqualTo(204);
        assertThat(tableOf(cohens.get("Baby"))).isEqualTo(t1);
        assertThat(attention()).containsEntry(cohens.get("Baby").toString(), ALONE);

        // Seating Avi there again clears it.
        assertThat(assign(cohens.get("Avi"), t1).status()).isEqualTo(201);
        assertThat(attention()).doesNotContainKey(cohens.get("Baby").toString());
    }

    // ---- other households and other weddings ------------------------------------------------------

    @Test
    void anotherHouseholdsAdultAtTheTableIsNotFamily() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), infant("Baby", false));
        Map<String, UUID> levis = household("The Levis", adult("Ori"));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);
        assign(levis.get("Ori"), t1);

        assertThat(api.delete(alice, guests + cohens.get("Dana")).status()).isEqualTo(204);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Baby").toString(), ALONE));
    }

    @Test
    void anotherWeddingCannotReadOrTouchTheFlag() throws Exception {
        Map<String, UUID> cohens = household("The Cohens", adult("Dana"), adult("Avi"), infant("Baby", false));
        UUID t1 = table("One", 10);
        assign(cohens.get("Dana"), t1);
        assign(cohens.get("Baby"), t1);
        assertThat(api.delete(alice, guests + cohens.get("Dana")).status()).isEqualTo(204);

        User bob = api.signIn("bob");
        UUID other = api.createWedding(bob).id();
        String otherPath = "/api/v1/weddings/" + other + "/seating";
        UUID theirs = api.postJson(bob, otherPath + "/tables", Map.of("name", "Theirs", "capacity", 5)).id();
        assertThat(api.get(bob, path + "/attention").problem()).isEqualTo("not-found");
        assertThat(api.get(bob, otherPath + "/attention").body()).isEmpty();
        // Bob can't seat alice's guest at his table, nor delete or edit her guests through his wedding.
        assertThat(api.postJson(bob, otherPath + "/assignments", Map.of("guestId", cohens.get("Avi"),
                "tableId", theirs)).problem()).isEqualTo("not-found");
        assertThat(api.delete(bob, "/api/v1/weddings/" + other + "/guests/" + cohens.get("Baby")).status())
                .isEqualTo(404);
        assertThat(attention()).containsExactly(Map.entry(cohens.get("Baby").toString(), ALONE));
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

    private Response assign(UUID guest, UUID table) throws Exception {
        Response r = api.postJson(alice, path + "/assignments", Map.of("guestId", guest, "tableId", table));
        assertThat(r.status()).as(String.valueOf(r.body())).isEqualTo(201);
        return r;
    }

    private Response move(UUID guest, UUID to, UUID from) throws Exception {
        return api.perform(alice, api.unsafe(MockMvcRequestBuilders.put(path + "/assignments/" + guest)
                .contentType("application/json")
                .content(api.write(Map.of("tableId", to, "fromTableId", from)))));
    }

    private Response patch(UUID guest, Map<String, Object> fields) throws Exception {
        long version = api.get(alice, guests + guest).body().get("version").asLong();
        Map<String, Object> body = new HashMap<>(fields);
        body.put("version", version);
        return api.patchJson(alice, guests + guest, body);
    }

    private Response moveHousehold(UUID guest, UUID from, UUID to) throws Exception {
        long version = api.get(alice, guests + guest).body().get("version").asLong();
        return api.postJson(alice, "/api/v1/weddings/" + wedding + "/guests/move", Map.of("targetHouseholdId", to,
                "guests", List.of(Map.of("id", guest, "version", version, "fromHouseholdId", from))));
    }

    private int reconcile(UUID household, List<UUID> members) {
        TransactionTemplate tx = new TransactionTemplate(transactions);
        return tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> reconciler.reconcile(
                WeddingId.of(wedding), HouseholdId.of(household), members.stream().map(GuestId::of).toList())));
    }

    private UUID householdOf(UUID guest) throws Exception {
        return UUID.fromString(api.get(alice, guests + guest).body().get("householdId").asString());
    }

    /** The attention list, guest id → reason. */
    private Map<String, String> attention() throws Exception {
        Map<String, String> items = new HashMap<>();
        api.get(alice, path + "/attention").body()
                .forEach(i -> items.put(i.get("guestId").asString(), i.get("reason").asString()));
        return items;
    }

    private JsonNode seatOf(UUID guest) throws Exception {
        for (JsonNode t : api.get(alice, path).body().get("tables")) {
            for (JsonNode a : t.get("assignments")) {
                if (a.get("guestId").asString().equals(guest.toString())) {
                    return a;
                }
            }
        }
        throw new AssertionError("not seated: " + guest);
    }

    private UUID tableOf(UUID guest) throws Exception {
        for (JsonNode t : api.get(alice, path).body().get("tables")) {
            for (JsonNode a : t.get("assignments")) {
                if (a.get("guestId").asString().equals(guest.toString())) {
                    return UUID.fromString(t.get("id").asString());
                }
            }
        }
        return null;
    }
}
