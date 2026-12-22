package com.weddingflow.seating.internal.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.guest.GuestSeating;
import com.weddingflow.seating.internal.app.ScriptedAttendance;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-121 (relation colours on the seating page): {@code SeatingGuest} carries the guest's side, its
 * effective relation and the couple's own relation type ({@code {id, name}}), read through the
 * guest module's port. Tenancy (US-02): another wedding's relation type never appears on a plan,
 * and the port does not resolve it for the wrong wedding.
 */
class SeatingRelationsIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ScriptedAttendance attendance;

    @Autowired
    GuestSeating guestSeating;

    @Autowired
    TenantContext tenant;

    @Autowired
    PlatformTransactionManager transactions;

    WeddingApi api;
    User alice;
    User bob;
    UUID wedding;
    UUID other;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        alice = api.signIn("alice");
        bob = api.signIn("bob");
        wedding = api.createWedding(alice).id();
        other = api.createWedding(bob).id();
    }

    @Test
    void seatingGuestsCarrySideRelationAndRelationType() throws Exception {
        UUID army = api.postJson(alice, base(wedding) + "/relation-types",
                Map.of("name", "Army friends", "category", "FRIENDS")).id();
        Map<String, UUID> ids = household(alice, wedding, "The Levis",
                Map.of("firstName", "Dana", "side", "BRIDE", "relationTypeId", army),
                Map.of("firstName", "Noa", "side", "GROOM", "relation", "FAMILY"),
                Map.of("firstName", "Avi"));
        UUID table = api.postJson(alice, base(wedding) + "/seating/tables", Map.of("name", "One", "capacity", 10))
                .id();
        assertThat(api.postJson(alice, base(wedding) + "/seating/assignments",
                Map.of("guestId", ids.get("Noa"), "tableId", table)).status()).isEqualTo(201);

        Map<String, JsonNode> plan = planGuests(alice, wedding);
        JsonNode dana = plan.get("Dana");
        assertThat(dana.get("side").asString()).isEqualTo("BRIDE");
        assertThat(dana.get("relation").asString()).as("the type's category").isEqualTo("FRIENDS");
        assertThat(dana.get("relationType").get("id").asString()).isEqualTo(army.toString());
        assertThat(dana.get("relationType").get("name").asString()).isEqualTo("Army friends");

        JsonNode noa = plan.get("Noa");
        assertThat(noa.get("side").asString()).isEqualTo("GROOM");
        assertThat(noa.get("relation").asString()).isEqualTo("FAMILY");
        assertThat(noa.get("relationType").isNull()).isTrue();
        assertThat(noa.get("tableId").asString()).as("a seated guest too").isEqualTo(table.toString());

        JsonNode avi = plan.get("Avi");
        assertThat(avi.get("side").isNull()).isTrue();
        assertThat(avi.get("relation").isNull()).isTrue();
        assertThat(avi.get("relationType").isNull()).isTrue();

        // A rename shows on the next read: the name is never cached on the seating side.
        long version = api.get(alice, base(wedding) + "/relation-types").body().get(0).get("version").asLong();
        assertThat(api.patchJson(alice, base(wedding) + "/relation-types/" + army,
                Map.of("name", "Navy friends", "version", version)).status()).isEqualTo(200);
        assertThat(planGuests(alice, wedding).get("Dana").get("relationType").get("name").asString())
                .isEqualTo("Navy friends");
    }

    @Test
    void anotherWeddingsRelationTypeNeverLeaks() throws Exception {
        UUID mine = api.postJson(alice, base(wedding) + "/relation-types",
                Map.of("name", "Army", "category", "FRIENDS")).id();
        UUID theirs = api.postJson(bob, base(other) + "/relation-types",
                Map.of("name", "Secret club", "category", "OTHER")).id();
        household(alice, wedding, "The Levis", Map.of("firstName", "Dana", "side", "BRIDE", "relationTypeId", mine));
        household(bob, other, "The Cohens", Map.of("firstName", "Eli", "side", "GROOM", "relationTypeId", theirs));

        // A guest can't point at another wedding's type (composite FK, D-116): the create is refused.
        Response refused = api.postJson(alice, base(wedding) + "/households", Map.of("displayName", "Mixed",
                "guests", List.of(Map.of("firstName", "Mallory", "relationTypeId", theirs))));
        assertThat(refused.status()).isBetween(400, 499);

        Map<String, JsonNode> alicePlan = planGuests(alice, wedding);
        assertThat(alicePlan).containsOnlyKeys("Dana");
        assertThat(api.get(alice, base(wedding) + "/seating").body().toString())
                .doesNotContain(theirs.toString()).doesNotContain("Secret club");
        Map<String, JsonNode> bobPlan = planGuests(bob, other);
        assertThat(bobPlan.get("Eli").get("relationType").get("name").asString()).isEqualTo("Secret club");
        assertThat(api.get(bob, base(other) + "/seating").body().toString())
                .doesNotContain(mine.toString()).doesNotContain("\"Army\"");
        assertThat(api.get(bob, base(wedding) + "/seating").status()).as("not bob's wedding").isEqualTo(404);

        // The port is scoped by wedding: bob's type id doesn't resolve for alice's wedding.
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        Map<UUID, String> names = tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status ->
                guestSeating.relationTypeNames(WeddingId.of(wedding), List.of(mine, theirs))));
        assertThat(names).containsExactly(Map.entry(mine, "Army"));
    }

    // ---- helpers --------------------------------------------------------------------------------------

    private static String base(UUID wedding) {
        return "/api/v1/weddings/" + wedding;
    }

    @SafeVarargs
    private Map<String, UUID> household(User user, UUID wedding, String name, Map<String, Object>... members)
            throws Exception {
        Response created = api.postJson(user, base(wedding) + "/households",
                Map.of("displayName", name, "guests", List.of(members)));
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        Map<String, UUID> ids = new HashMap<>();
        created.body().get("members").forEach(m -> ids.put(m.get("firstName").asString(),
                UUID.fromString(m.get("id").asString())));
        attendance.attending(ids.values());
        return ids;
    }

    /** The plan's guests by first name. */
    private Map<String, JsonNode> planGuests(User user, UUID wedding) throws Exception {
        Response plan = api.get(user, base(wedding) + "/seating");
        assertThat(plan.status()).as(String.valueOf(plan.body())).isEqualTo(200);
        Map<String, JsonNode> guests = new HashMap<>();
        plan.body().get("guests").forEach(g -> guests.put(g.get("firstName").asString(), g));
        return guests;
    }
}
