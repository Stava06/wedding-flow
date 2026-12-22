package com.weddingflow.guest.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.platform.ratelimit.RateLimit;
import com.weddingflow.platform.ratelimit.RateLimiter;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-119, "Add from contacts": {@code bulkCreateSoloGuests} adds each person as a solo guest (D-112)
 * with their household and invitation, the preset relation (D-116) and tags, all or nothing, under a
 * required {@code Idempotency-Key}, at most 200 people, the tenant from the path's membership, and
 * the W7 rate limit.
 */
class SoloGuestBatchIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    RateLimiter limiter;

    WeddingApi api;
    User owner;
    User editor;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        editor = api.signIn("editor");
        wedding = api.createWedding(owner).id();
        addMember(wedding, editor, "EDITOR");
        path = "/api/v1/weddings/" + wedding;
    }

    @Test
    void addsEachPersonAsASoloGuestWithThePresetAndAnInvitationInOneRequest() throws Exception {
        UUID tag = api.postJson(editor, path + "/tags", Map.of("name", "Bride friends")).id();
        UUID army = api.postJson(editor, path + "/relation-types", Map.of("name", "Army", "category", "FRIENDS")).id();
        Map<String, Object> preset = Map.of("side", "BRIDE", "relationTypeId", army, "tagIds", List.of(tag));

        Response created = bulk("k1", List.of(
                with(preset, Map.of("firstName", "Dana", "lastName", "Levi", "email", "dana@example.test",
                        "phone", "+972501234567")),
                with(preset, Map.of("firstName", "נועה", "lastName", "כהן")),
                with(Map.of("side", "GROOM", "relation", "WORK"), Map.of("firstName", "Ron"))));

        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(200);
        JsonNode items = created.body().get("created");
        assertThat(items).hasSize(3);
        UUID danaHousehold = UUID.fromString(items.get(0).get("householdId").asString());
        UUID danaGuest = UUID.fromString(items.get(0).get("guestId").asString());

        JsonNode household = api.get(editor, path + "/households/" + danaHousehold).body();
        assertThat(household.get("displayName").asString()).isEqualTo("Dana Levi");
        assertThat(household.get("contactEmail").asString()).isEqualTo("dana@example.test");
        assertThat(household.get("contactPhone").asString()).isEqualTo("+972501234567");
        assertThat(household.get("memberCount").asInt()).isEqualTo(1);
        JsonNode dana = household.get("members").get(0);
        assertThat(dana.get("id").asString()).isEqualTo(danaGuest.toString());
        assertThat(dana.get("origin").asString()).isEqualTo("MANUAL");
        assertThat(dana.get("side").asString()).isEqualTo("BRIDE");
        assertThat(dana.get("relationTypeId").asString()).isEqualTo(army.toString());
        assertThat(dana.get("relation").asString()).as("the type's category").isEqualTo("FRIENDS");
        assertThat(dana.get("tags").get(0).get("id").asString()).isEqualTo(tag.toString());

        JsonNode noa = api.get(editor, path + "/households/" + items.get(1).get("householdId").asString()).body();
        assertThat(noa.get("displayName").asString()).isEqualTo("נועה כהן");
        JsonNode ron = api.get(editor, path + "/guests/" + items.get(2).get("guestId").asString()).body();
        assertThat(ron.get("side").asString()).isEqualTo("GROOM");
        assertThat(ron.get("relation").asString()).isEqualTo("WORK");
        assertThat(ron.get("tags")).isEmpty();

        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isEqualTo(3);
        assertThat(rows("SELECT response_body::text AS body FROM platform.idempotency_key WHERE wedding_id = ?",
                wedding).getFirst().get("body"))
                .as("the stored replay holds ids only (API.md §A6)")
                .doesNotContain("Dana", "dana@", "+972", "נועה");
    }

    @Test
    void oneInvalidPersonAddsNobody() throws Exception {
        Response invalid = bulk("k1", List.of(Map.of("firstName", "Dana"),
                Map.of("firstName", "Ron", "email", "not-an-email"),
                Map.of("firstName", "", "phone", "0501234567")));

        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.fieldErrors()).containsOnly(Map.entry("/guests/1/email", "INVALID_EMAIL"),
                Map.entry("/guests/2/firstName", "REQUIRED"), Map.entry("/guests/2/phone", "INVALID_PHONE"));
        assertNothingCreated();

        Response both = bulk("k2", List.of(Map.of("firstName", "Dana", "relation", "FAMILY",
                "relationTypeId", UUID.randomUUID())));
        assertThat(both.fieldErrors()).containsExactly(Map.entry("/guests/0/relationTypeId", "MUTUALLY_EXCLUSIVE"));
        assertNothingCreated();
    }

    @Test
    void theRequestIsCappedAt200People() throws Exception {
        List<Map<String, Object>> people = new ArrayList<>();
        for (int i = 0; i < 201; i++) {
            people.add(Map.of("firstName", "Guest" + i));
        }
        assertThat(bulk("k1", people).fieldErrors()).containsExactly(Map.entry("/guests", "TOO_MANY_ITEMS"));
        assertThat(bulk("k2", List.of()).fieldErrors()).containsExactly(Map.entry("/guests", "TOO_FEW_ITEMS"));
        assertNothingCreated();

        Response full = bulk("k3", people.subList(0, 200));
        assertThat(full.status()).isEqualTo(200);
        assertThat(full.body().get("created")).hasSize(200);
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isEqualTo(200);
    }

    @Test
    void theIdempotencyKeyIsRequiredAndARetryReplaysInsteadOfAddingTwice() throws Exception {
        List<Map<String, Object>> people = List.of(Map.of("firstName", "Dana"), Map.of("firstName", "Ron"));

        Response missing = api.postJson(editor, path + "/guests/bulk-create", Map.of("guests", people));
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.fieldErrors()).containsExactly(Map.entry("#/header/Idempotency-Key",
                "IDEMPOTENCY_KEY_REQUIRED"));
        assertNothingCreated();

        Response first = bulk("contacts-1", people);
        Response retry = bulk("contacts-1", people);
        assertThat(retry.status()).isEqualTo(200);
        assertThat(retry.body()).isEqualTo(first.body());
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isEqualTo(2);

        Response otherBody = bulk("contacts-1", List.of(Map.of("firstName", "Gil")));
        assertThat(otherBody.status()).isEqualTo(422);
        assertThat(otherBody.problem()).isEqualTo("idempotency-key-reused");

        Response otherUser = api.postJson(owner, path + "/guests/bulk-create", Map.of("guests", people),
                Map.of("Idempotency-Key", "contacts-1"));
        assertThat(otherUser.status()).as("another user's key").isEqualTo(422);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isEqualTo(2);
    }

    @Test
    void theTenantComesFromMembershipAndForeignIdsAreNotFound() throws Exception {
        User stranger = api.signIn("stranger");
        UUID theirs = api.createWedding(stranger).id();
        UUID theirTag = api.postJson(stranger, "/api/v1/weddings/" + theirs + "/tags", Map.of("name", "Theirs")).id();
        UUID theirType = api.postJson(stranger, "/api/v1/weddings/" + theirs + "/relation-types",
                Map.of("name", "Theirs")).id();

        Response foreignWedding = api.postJson(editor, "/api/v1/weddings/" + theirs + "/guests/bulk-create",
                Map.of("guests", List.of(Map.of("firstName", "Dana"))), Map.of("Idempotency-Key", "k1"));
        assertThat(foreignWedding.status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", theirs)).isZero();

        assertThat(bulk("k2", List.of(Map.of("firstName", "Dana"), Map.of("firstName", "Ron",
                "tagIds", List.of(theirTag)))).status()).as("another wedding's tag").isEqualTo(404);
        assertThat(bulk("k3", List.of(Map.of("firstName", "Dana", "relationTypeId", theirType))).status())
                .as("another wedding's relation type").isEqualTo(404);
        assertNothingCreated();

        User viewer = api.signIn("viewer");
        addMember(wedding, viewer, "VIEWER");
        Response read = api.postJson(viewer, path + "/guests/bulk-create",
                Map.of("guests", List.of(Map.of("firstName", "Dana"))), Map.of("Idempotency-Key", "k4"));
        assertThat(read.status()).isEqualTo(403);
        assertNothingCreated();
    }

    /** W7: 30 requests an hour per user; a replay, or a request refused for a foreign id, takes no token. */
    @Test
    void isRateLimitedPerUserAndAReplayIsFree() throws Exception {
        List<Map<String, Object>> dana = List.of(Map.of("firstName", "Dana"));
        assertThat(bulk("k1", dana).status()).isEqualTo(200);
        assertThat(bulk("k-unknown-tag", List.of(Map.of("firstName", "Noa", "tagIds", List.of(UUID.randomUUID()))))
                .status()).as("an unknown tag").isEqualTo(404);
        assertThat(bulk("k-unknown-type", List.of(Map.of("firstName", "Noa", "relationTypeId", UUID.randomUUID())))
                .status()).as("an unknown relation type").isEqualTo(404);
        for (int i = 0; i < 29; i++) {
            assertThat(limiter.tryConsume(RateLimit.W7, editor.id().toString()).allowed()).isTrue();
        }
        Response limited = bulk("k2", List.of(Map.of("firstName", "Ron")));
        assertThat(limited.status()).isEqualTo(429);
        assertThat(limited.problem()).isEqualTo("rate-limited");
        assertThat(limited.raw().getHeader("Retry-After")).isNotBlank();
        assertThat(bulk("k1", dana).status()).as("a replay still answers when empty").isEqualTo(200);
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isEqualTo(1);

        User other = api.signIn("other-editor");
        addMember(wedding, other, "EDITOR");
        assertThat(api.postJson(other, path + "/guests/bulk-create", Map.of("guests", List.of(Map.of("firstName",
                "Gil"))), Map.of("Idempotency-Key", "k3")).status()).as("another user").isEqualTo(200);
    }

    private Response bulk(String key, List<Map<String, Object>> people) throws Exception {
        return api.postJson(editor, path + "/guests/bulk-create", Map.of("guests", people),
                Map.of("Idempotency-Key", key));
    }

    private static Map<String, Object> with(Map<String, Object> preset, Map<String, Object> person) {
        Map<String, Object> merged = new java.util.HashMap<>(preset);
        merged.putAll(person);
        return merged;
    }

    private void assertNothingCreated() throws Exception {
        assertThat(count("SELECT count(*) FROM guest.household WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM guest.guest WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE wedding_id = ?", wedding)).isZero();
    }
}
