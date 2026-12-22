package com.weddingflow.guest.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-122 (GST-16): a plus-one inherits its host's side, relation (or relation type) and closeness
 * when the RSVP creates it (a household-pool plus-one: the household adults' shared values, if
 * they share them), and follows the host's later changes, single edit or bulk, clearing included.
 * Never across weddings (US-02).
 */
class PlusOneRelationsIT extends AbstractPostgresIT {

    static final String RSVP = "/api/v1/public/rsvp";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    WeddingApi api;
    User owner;
    User editor;
    UUID wedding;
    String path;
    String ip;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        editor = api.signIn("editor");
        wedding = api.createWedding(owner).id();
        addMember(wedding, editor, "EDITOR");
        path = "/api/v1/weddings/" + wedding;
        ip = "10." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256) + "."
                + ThreadLocalRandom.current().nextInt(1, 255);
    }

    // ---- creation ---------------------------------------------------------------------------------

    @Test
    void aPlusOneBroughtByAMemberStartsWithThatMembersRelation() throws Exception {
        UUID army = api.postJson(editor, path + "/relation-types", Map.of("name", "Army", "category", "FRIENDS")).id();
        UUID household = household(0, guest("Stav", 2, "side", "BOTH", "relationTypeId", army, "closeness", "EXTENDED"),
                guest("Ori", 1, "side", "GROOM", "relation", "FAMILY"));
        UUID stav = memberId(household, "Stav");
        UUID ori = memberId(household, "Ori");

        Response saved = rsvp(household, List.of(withBringer(plusOne("One"), stav), withBringer(plusOne("Two"), stav),
                withBringer(plusOne("Tal"), ori)));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);

        assertThat(relations(household, "One")).isEqualTo(values("BOTH", null, army, "EXTENDED"));
        assertThat(relations(household, "Two")).isEqualTo(values("BOTH", null, army, "EXTENDED"));
        assertThat(relations(household, "Tal")).isEqualTo(values("GROOM", "FAMILY", null, null));
        JsonNode one = member(household, "One");
        assertThat(one.get("relationTypeName").asString()).isEqualTo("Army");
        assertThat(one.get("relation").asString()).as("the type's category").isEqualTo("FRIENDS");
    }

    @Test
    void aPlusOneOnAPersonalLinkStartsWithThePersonsRelation() throws Exception {
        UUID household = household(0, guest("Dana", 1, "side", "BRIDE", "relation", "WORK", "closeness", "ACQUAINTANCE"),
                guest("Ori", 1));
        UUID dana = memberId(household, "Dana");
        String invitation = invitationId(household);
        assertThat(api.putJson(editor, path + "/invitations/" + invitation + "/personal-links",
                Map.of("enabled", true)).status()).isEqualTo(200);
        String url = api.postJson(editor, path + "/invitations/" + invitation + "/personal/" + dana + "/link",
                Map.of()).text("url");

        Response saved = put(url.substring(url.indexOf('#') + 1), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(dana)), "plusOnes", List.of(plusOne("Gil"))));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);
        assertThat(relations(household, "Gil")).isEqualTo(values("BRIDE", "WORK", null, "ACQUAINTANCE"));
    }

    @Test
    void aPoolPlusOneTakesTheAdultsSharedRelationOnly() throws Exception {
        // Uniform: both adults on the groom's side, friends; the child and an existing plus-one don't count.
        UUID same = household(1, guest("Avi", 1, "side", "GROOM", "relation", "FRIENDS"),
                guest("Ben", 0, "side", "GROOM", "relation", "FRIENDS"),
                guest("Kid", 0, "ageGroup", "CHILD", "side", "BRIDE"));
        UUID avi = memberId(same, "Avi");
        assertThat(rsvp(same, List.of(withBringer(plusOne("Hers"), avi))).status()).isEqualTo(200);
        update(memberId(same, "Hers"), Map.of("side", "BRIDE"));   // a plus-one's own values don't count either
        assertThat(rsvp(same, List.of(existing(same, "Hers"), plusOne("Pool"))).status()).isEqualTo(200);
        assertThat(relations(same, "Pool")).isEqualTo(values("GROOM", "FRIENDS", null, null));

        // Mixed: the adults differ, so the pool plus-one starts with nothing.
        UUID mixed = household(1, guest("Carmel", 0, "side", "GROOM", "relation", "FRIENDS"),
                guest("Dor", 0, "side", "BRIDE", "relation", "FRIENDS"));
        assertThat(rsvp(mixed, List.of(plusOne("Pool"))).status()).isEqualTo(200);
        assertThat(relations(mixed, "Pool")).isEqualTo(values(null, null, null, null));
    }

    // ---- the host changes -------------------------------------------------------------------------

    @Test
    void aHostsEditGoesToItsPlusOnesAndClearingToo() throws Exception {
        UUID household = household(0, guest("Stav", 2, "side", "BOTH", "relation", "FRIENDS"), guest("Ori", 1));
        UUID stav = memberId(household, "Stav");
        UUID ori = memberId(household, "Ori");
        assertThat(rsvp(household, List.of(withBringer(plusOne("One"), stav), withBringer(plusOne("Two"), stav),
                withBringer(plusOne("Tal"), ori))).status()).isEqualTo(200);
        UUID one = memberId(household, "One");
        long oneVersion = version(one);
        long talVersion = version(memberId(household, "Tal"));

        // The couple changes plus-one Two by hand: it keeps that until the host changes the same part.
        update(memberId(household, "Two"), Map.of("closeness", "ACQUAINTANCE"));
        Response edited = update(stav, Map.of("side", "GROOM", "relation", "FAMILY"));
        assertThat(edited.status()).as(String.valueOf(edited.body())).isEqualTo(200);
        assertThat(edited.text("side")).isEqualTo("GROOM");
        assertThat(relations(household, "One")).isEqualTo(values("GROOM", "FAMILY", null, null));
        assertThat(relations(household, "Two")).as("only the parts that changed")
                .isEqualTo(values("GROOM", "FAMILY", null, "ACQUAINTANCE"));
        assertThat(version(one)).as("the plus-one's version moves").isGreaterThan(oneVersion);
        assertThat(relations(household, "Tal")).as("Ori's plus-one").isEqualTo(values(null, null, null, null));
        assertThat(version(memberId(household, "Tal"))).isEqualTo(talVersion);

        long beforeName = version(one);
        update(stav, Map.of("notes", "Arrives late"));
        assertThat(version(one)).as("no relation change, nothing written").isEqualTo(beforeName);

        UUID army = api.postJson(editor, path + "/relation-types", Map.of("name", "Army", "category", "FRIENDS")).id();
        update(stav, Map.of("relationTypeId", army, "closeness", "IMMEDIATE"));
        assertThat(relations(household, "Two")).isEqualTo(values("GROOM", null, army, "IMMEDIATE"));

        Map<String, Object> clear = new HashMap<>();
        clear.put("side", null);
        clear.put("relationTypeId", null);
        clear.put("closeness", null);
        update(stav, clear);
        assertThat(relations(household, "Stav")).isEqualTo(values(null, null, null, null));
        assertThat(relations(household, "One")).isEqualTo(values(null, null, null, null));
        assertThat(relations(household, "Two")).isEqualTo(values(null, null, null, null));
    }

    @Test
    void theBulkSetGoesToThePlusOnesOfEveryListedGuestButNotToErasedOnes() throws Exception {
        UUID household = household(0, guest("Stav", 2), guest("Ori", 1));
        UUID stav = memberId(household, "Stav");
        UUID ori = memberId(household, "Ori");
        assertThat(rsvp(household, List.of(withBringer(plusOne("One"), stav), withBringer(plusOne("Two"), stav),
                withBringer(plusOne("Tal"), ori))).status()).isEqualTo(200);
        UUID two = memberId(household, "Two");
        update(memberId(household, "One"), Map.of("closeness", "EXTENDED"));
        assertThat(api.postJson(owner, path + "/guests/" + two + "/erasure", Map.of()).status()).isEqualTo(200);

        Response set = api.postJson(editor, path + "/guests/bulk-relations", Map.of("guestIds", List.of(stav),
                "side", "BOTH", "relation", "FRIENDS"));
        assertThat(set.status()).as(String.valueOf(set.body())).isEqualTo(200);
        assertThat(set.body().get("guests")).as("the listed guests only").hasSize(1);
        assertThat(relations(household, "One")).as("only the parts sent")
                .isEqualTo(values("BOTH", "FRIENDS", null, "EXTENDED"));
        assertThat(rows("SELECT side FROM guest.guest WHERE id = ?", two)).as("an erased plus-one stays as it is")
                .containsExactly(nullMap("side"));
        assertThat(relations(household, "Tal")).isEqualTo(values(null, null, null, null));

        Map<String, Object> clear = new HashMap<>();
        clear.put("guestIds", List.of(stav, ori));
        clear.put("relation", null);
        assertThat(api.postJson(editor, path + "/guests/bulk-relations", clear).status()).isEqualTo(200);
        assertThat(relations(household, "One")).isEqualTo(values("BOTH", null, null, "EXTENDED"));
    }

    @Test
    void neverAcrossWeddings() throws Exception {
        UUID household = household(0, guest("Stav", 1, "side", "BRIDE"));
        UUID stav = memberId(household, "Stav");
        assertThat(rsvp(household, List.of(withBringer(plusOne("One"), stav))).status()).isEqualTo(200);

        // Another couple's wedding: their own host and plus-one.
        User stranger = api.signIn("stranger");
        UUID other = api.createWedding(stranger).id();
        String otherPath = "/api/v1/weddings/" + other;
        String keep = path;
        path = otherPath;
        UUID theirs = createHousehold(stranger, 0, guest("Noa", 1, "side", "GROOM"));
        String theirUrl = api.postJson(stranger, otherPath + "/invitations/" + invitationId(stranger, theirs) + "/link",
                Map.of()).text("url");
        UUID noa = memberIdOf(stranger, theirs, "Noa");
        assertThat(put(theirUrl.substring(theirUrl.indexOf('#') + 1), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(noa)), "plusOnes", List.of(withBringer(plusOne("Theirs"), noa)))).status())
                .isEqualTo(200);
        path = keep;

        update(stav, Map.of("side", "BOTH"));
        Response foreign = api.postJson(editor, path + "/guests/bulk-relations",
                Map.of("guestIds", List.of(noa), "side", "BOTH"));
        assertThat(foreign.status()).as("another wedding's guest").isEqualTo(404);

        assertThat(relations(household, "One")).isEqualTo(values("BOTH", null, null, null));
        assertThat(rows("SELECT side FROM guest.guest WHERE wedding_id = ? AND first_name = 'Theirs'", other))
                .containsExactly(Map.of("side", "GROOM"));
    }

    // ---- helpers ----------------------------------------------------------------------------------

    private static Map<String, Object> guest(String first, int allowance, Object... kv) {
        Map<String, Object> g = new LinkedHashMap<>();
        g.put("firstName", first);
        g.put("lastName", "Levi");
        g.put("plusOneAllowance", allowance);
        for (int i = 0; i < kv.length; i += 2) {
            g.put((String) kv[i], kv[i + 1]);
        }
        if ("CHILD".equals(g.get("ageGroup"))) {
            g.remove("plusOneAllowance");
        }
        return g;
    }

    @SafeVarargs
    private UUID household(int pool, Map<String, Object>... guests) throws Exception {
        return createHousehold(owner, pool, guests);
    }

    @SafeVarargs
    private UUID createHousehold(User user, int pool, Map<String, Object>... guests) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", "The Levis");
        body.put("plusOneAllowance", pool);
        body.put("guests", List.of(guests));
        Response created = api.postJson(user, path + "/households", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private JsonNode member(UUID household, String first) throws Exception {
        return memberOf(owner, household, first);
    }

    private JsonNode memberOf(User user, UUID household, String first) throws Exception {
        for (JsonNode m : api.get(user, path + "/households/" + household).body().get("members")) {
            if (m.get("firstName").asString().equals(first)) {
                return m;
            }
        }
        throw new AssertionError("no member " + first);
    }

    private UUID memberId(UUID household, String first) throws Exception {
        return UUID.fromString(member(household, first).get("id").asString());
    }

    private UUID memberIdOf(User user, UUID household, String first) throws Exception {
        return UUID.fromString(memberOf(user, household, first).get("id").asString());
    }

    private long version(UUID guest) throws Exception {
        return api.get(owner, path + "/guests/" + guest).body().get("version").asLong();
    }

    private Response update(UUID guest, Map<String, Object> patch) throws Exception {
        Map<String, Object> body = new HashMap<>(patch);
        body.put("version", version(guest));
        Response updated = api.patchJson(editor, path + "/guests/" + guest, body);
        assertThat(updated.status()).as(String.valueOf(updated.body())).isEqualTo(200);
        return updated;
    }

    /** The stored four (relation and type as written, not the effective category). */
    private Map<String, String> relations(UUID household, String first) throws Exception {
        return rows("SELECT side, relation, relation_type_id::text AS t, closeness FROM guest.guest "
                + "WHERE wedding_id = ? AND household_id = ? AND first_name = ?", wedding, household, first).getFirst();
    }

    private static Map<String, String> values(String side, String relation, UUID type, String closeness) {
        Map<String, String> out = new HashMap<>();
        out.put("side", side);
        out.put("relation", relation);
        out.put("t", type == null ? null : type.toString());
        out.put("closeness", closeness);
        return out;
    }

    private static Map<String, String> nullMap(String key) {
        Map<String, String> out = new HashMap<>();
        out.put(key, null);
        return out;
    }

    private String invitationId(UUID household) throws Exception {
        return invitationId(owner, household);
    }

    private String invitationId(User user, UUID household) throws Exception {
        return api.get(user, path + "/invitations?householdId=" + household).body().get("items").get(0).get("id")
                .asString();
    }

    /** A household-link save: every adult and child attending, the given plus-ones. */
    private Response rsvp(UUID household, List<Map<String, Object>> plusOnes) throws Exception {
        String url = api.postJson(editor, path + "/invitations/" + invitationId(household) + "/link", Map.of())
                .text("url");
        String token = url.substring(url.indexOf('#') + 1);
        Response page = perform(MockMvcRequestBuilders.get(RSVP), token);
        List<Map<String, Object>> answers = new java.util.ArrayList<>();
        for (JsonNode m : page.body().get("members")) {
            if (!"PLUS_ONE".equals(m.path("origin").asString(""))) {
                answers.add(answer(UUID.fromString(m.get("guestId").asString())));
            }
        }
        return put(token, Map.of("rsvpVersion", page.body().get("rsvpVersion").asLong(), "answers", answers,
                "plusOnes", plusOnes));
    }

    private Map<String, Object> existing(UUID household, String first) throws Exception {
        Map<String, Object> p = plusOne(first);
        p.put("existingId", memberId(household, first).toString());
        return p;
    }

    private static Map<String, Object> answer(UUID guest) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("guestId", guest);
        answer.put("attending", true);
        return answer;
    }

    private static Map<String, Object> plusOne(String first) {
        Map<String, Object> plusOne = new LinkedHashMap<>();
        plusOne.put("firstName", first);
        plusOne.put("ageGroup", "ADULT");
        plusOne.put("attending", true);
        return plusOne;
    }

    private static Map<String, Object> withBringer(Map<String, Object> plusOne, UUID bringer) {
        plusOne.put("broughtByGuestId", bringer);
        return plusOne;
    }

    private Response put(String token, Object body) throws Exception {
        return perform(MockMvcRequestBuilders.put(RSVP).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)), token);
    }

    private Response perform(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request,
                             String token) throws Exception {
        request.header("Authorization", "Invitation " + token);
        String address = ip;
        request.with(r -> {
            r.setRemoteAddr(address);
            return r;
        });
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String content = response.getContentAsString();
        return new Response(response.getStatus(), content.isEmpty() ? null : json.readTree(content), response);
    }
}
