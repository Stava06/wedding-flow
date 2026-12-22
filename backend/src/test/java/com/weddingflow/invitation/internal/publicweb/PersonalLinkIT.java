package com.weddingflow.invitation.internal.publicweb;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.invitation.internal.app.InvitationPrincipal;
import com.weddingflow.invitation.internal.app.RsvpService;
import com.weddingflow.invitation.internal.app.RsvpSubmission;
import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailDispatched;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.EmailMessageId;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * D-106: personal RSVP links and per-person plus-ones (PRD INV-10…13, RSVP-11…13; API.md §B6,
 * §B7; CONCURRENCY §5a). Every test uses its own client address, so the per-IP buckets of one test
 * never throttle another.
 */
@ExtendWith(OutputCaptureExtension.class)
class PersonalLinkIT extends AbstractPostgresIT {

    static final String RSVP = "/api/v1/public/rsvp";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    RsvpService rsvpService;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    TenantContext tenant;

    @Autowired
    List<EmailContentProvider> providers;

    @Autowired
    ApplicationEventPublisher events;

    WeddingApi api;
    User owner;
    User editor;
    User viewer;
    UUID wedding;
    String path;
    String ip;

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
        ip = "10." + ThreadLocalRandom.current().nextInt(256) + "." + ThreadLocalRandom.current().nextInt(256) + "."
                + ThreadLocalRandom.current().nextInt(1, 255);
    }

    /** INV-10, RSVP-11: the switch, the adults' personal links, and a personal answer with the person's own +1. */
    @Test
    void anAdultAnswersForThemselvesAndTheirOwnPlusOne() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        assertThat(invitationOf(f.household).get("personalLinks").asBoolean()).isFalse();
        assertThat(invitationOf(f.household).get("personalInvitations")).isEmpty();
        assertThat(api.postJson(editor, personal(invitation, f.dana) + "/link", Map.of()).code())
                .isEqualTo("PERSONAL_LINKS_OFF");

        assertThat(switchLinks(viewer, invitation, true).status()).isEqualTo(403);
        Response on = switchLinks(editor, invitation, true);
        assertThat(on.status()).isEqualTo(200);
        assertThat(on.body().get("personalLinks").asBoolean()).isTrue();
        JsonNode people = on.body().get("personalInvitations");
        assertThat(people).extracting(p -> p.get("firstName").asString()).containsExactly("Dana", "Ori");
        assertThat(people.get(0).get("id").isNull()).as("issued lazily").isTrue();
        assertThat(people.get(0).get("plusOneAllowance").asInt()).isEqualTo(1);
        assertThat(people.get(0).get("hasEmail").asBoolean()).isTrue();
        assertThat(auditActions(wedding)).contains("PERSONAL_LINKS_ENABLED");
        assertThat(api.postJson(editor, personal(invitation, f.maya) + "/link", Map.of()).code())
                .as("a child answers through the household link").isEqualTo("NOT_ELIGIBLE");

        String token = personalToken(invitation, f.dana);
        Response page = get(token);
        assertThat(page.status()).isEqualTo(200);
        assertThat(page.text("scope")).isEqualTo("PERSONAL");
        assertThat(page.text("householdName")).isEqualTo("Dana Levi");
        assertThat(page.body().get("plusOneAllowance").asInt()).isEqualTo(1);
        assertThat(page.body().get("members")).extracting(m -> m.get("firstName").asString()).containsExactly("Dana");
        assertThat(page.raw().getContentAsString()).doesNotContain("Ori").doesNotContain("Maya")
                .doesNotContain("dana@example.test");
        assertThat(personalView(f.household, f.dana).get("displayState").asString()).isEqualTo("OPENED");
        assertThat(invitationOf(f.household).get("displayState").asString())
                .as("the household link wasn't opened").isEqualTo("NOT_SENT");

        Response saved = put(token, Map.of("rsvpVersion", 0,
                "answers", List.of(answer(f.dana, true)),
                "plusOnes", List.of(plusOne(null, "Gil", true))));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);
        assertThat(saved.body().get("rsvpVersion").asLong()).isEqualTo(1);
        JsonNode gil = saved.body().get("members").get(1);
        assertThat(gil.get("firstName").asString()).isEqualTo("Gil");
        assertThat(gil.get("broughtByGuestId").asString()).isEqualTo(f.dana.toString());
        assertThat(rows("SELECT recipient_email AS recipient FROM notification.email_message WHERE kind = 'RSVP_CONFIRMATION' "
                + "AND wedding_id = ?", wedding)).singleElement()
                .satisfies(m -> assertThat(m.get("recipient")).isEqualTo("dana@example.test"));

        // A second +1 is over Dana's own allowance (the household's pool is 0).
        Response over = put(token, Map.of("rsvpVersion", 1, "answers", List.of(answer(f.dana, true)),
                "plusOnes", List.of(plusOne(gil.get("guestId").asString(), "Gil", true), plusOne(null, "Tal", true))));
        assertThat(over.fieldErrors()).containsEntry("/plusOnes", "TOO_MANY_PLUS_ONES");

        // D-44: the household counts as responded; the history records whose link answered.
        assertThat(invitationOf(f.household).get("displayState").asString()).isEqualTo("RESPONDED");
        assertThat(personalView(f.household, f.dana).get("displayState").asString()).isEqualTo("RESPONDED");
        JsonNode history = api.get(viewer, path + "/invitations/" + invitation + "/submissions").body()
                .get("items");
        assertThat(history).singleElement().satisfies(s -> assertThat(s.get("personalGuestId").asString())
                .isEqualTo(f.dana.toString()));

        // "Dana +1" in the guest list.
        JsonNode listed = guestItem(UUID.fromString(gil.get("guestId").asString()));
        assertThat(listed.get("broughtByGuestId").asString()).isEqualTo(f.dana.toString());
        assertThat(listed.get("broughtByName").asString()).isEqualTo("Dana Levi");

        // The household link still answers for everyone, Gil included, and keeps his bringer.
        String household = householdToken(invitation);
        Response all = get(household);
        assertThat(all.text("scope")).isEqualTo("HOUSEHOLD");
        assertThat(all.body().get("members")).hasSize(4);
    }

    /** WED-5 on a personal link: the person keeps their retired meal; another member can't choose it. */
    @Test
    void aPersonalLinkKeepsItsRetiredMeal() throws Exception {
        Family f = family();
        UUID fish = api.postJson(owner, path + "/meal-options", Map.of("name", "Fish")).id();
        api.postJson(owner, path + "/meal-options", Map.of("name", "Pasta"));
        String invitation = invitationOf(f.household).get("id").asString();
        assertThat(switchLinks(editor, invitation, true).status()).isEqualTo(200);
        String dana = personalToken(invitation, f.dana);
        String ori = personalToken(invitation, f.ori);
        Response first = put(dana, Map.of("rsvpVersion", 0, "answers", List.of(withMeal(answer(f.dana, true), fish))));
        assertThat(first.status()).as(String.valueOf(first.body())).isEqualTo(200);
        assertThat(api.delete(owner, path + "/meal-options/" + fish).status()).isEqualTo(204);

        assertThat(get(dana).body().get("mealOptions")).extracting(o -> o.get("name").asString() + ":"
                + o.get("retired").asBoolean()).containsExactlyInAnyOrder("Fish:true", "Pasta:false");
        Response kept = put(dana, Map.of("rsvpVersion", 1, "answers", List.of(withMeal(answer(f.dana, true), fish))));
        assertThat(kept.status()).as(String.valueOf(kept.body())).isEqualTo(200);

        assertThat(get(ori).body().get("mealOptions")).extracting(o -> o.get("name").asString())
                .as("Ori never had Fish").containsExactly("Pasta");
        assertThat(put(ori, Map.of("rsvpVersion", 0, "answers", List.of(withMeal(answer(f.ori, true), fish))))
                .fieldErrors()).containsEntry("/answers/0/mealOptionId", "MEAL_NOT_ACTIVE");
    }

    /** INV-11: switching off stops every personal link at once; revoke and regenerate behave as INV-6. */
    @Test
    void switchingOffRevokingAndRegeneratingStopTheLink() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        switchLinks(editor, invitation, true);
        String first = personalToken(invitation, f.dana);
        assertThat(get(first).status()).isEqualTo(200);

        Response regenerated = api.postJson(editor, personal(invitation, f.dana) + "/regenerate", Map.of());
        assertThat(regenerated.status()).isEqualTo(200);
        assertThat(regenerated.body().get("tokenGeneration").asInt()).isEqualTo(2);
        assertThat(get(first).status()).isEqualTo(404);
        String second = personalToken(invitation, f.dana);
        assertThat(get(second).status()).isEqualTo(200);

        Response revoked = api.postJson(editor, personal(invitation, f.dana) + "/revoke", Map.of());
        assertThat(revoked.status()).isEqualTo(200);
        assertThat(revoked.text("displayState")).isEqualTo("REVOKED");
        assertThat(get(second).status()).isEqualTo(404);
        assertThat(auditActions(wedding)).contains("LINK_REGENERATED", "LINK_REVOKED");

        String ori = personalToken(invitation, f.ori);
        assertThat(get(ori).status()).isEqualTo(200);
        assertThat(switchLinks(editor, invitation, false).body().get("personalInvitations")).isEmpty();
        assertThat(get(ori).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM invitation.personal_invitation WHERE wedding_id = ?", wedding))
                .isZero();
        assertThat(auditActions(wedding)).contains("PERSONAL_LINKS_DISABLED");
    }

    /** #87 review: switching off also cancels a personal link's pending confirmation email. */
    @Test
    void switchingOffCancelsAPendingPersonalConfirmation() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        switchLinks(editor, invitation, true);
        String token = personalToken(invitation, f.dana);
        assertThat(put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(f.dana, true)))).status())
                .isEqualTo(200);
        String pending = "SELECT status FROM notification.email_message WHERE kind = 'RSVP_CONFIRMATION' "
                + "AND wedding_id = ?";
        assertThat(rows(pending, wedding)).singleElement()
                .satisfies(m -> assertThat(m.get("status")).isEqualTo("PENDING"));
        switchLinks(editor, invitation, false);
        assertThat(rows(pending, wedding)).singleElement()
                .satisfies(m -> assertThat(m.get("status")).isEqualTo("CANCELLED"));
    }

    /** INV-12: a send to people queues one email to each adult's own address, and skips the rest. */
    @Test
    void sendingPersonalLinksQueuesAnEmailToEachPerson() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        switchLinks(editor, invitation, true);
        Response sent = api.postJson(editor, path + "/invitations/send",
                Map.of("guestIds", List.of(f.dana, f.ori, f.maya)), Map.of("Idempotency-Key", "p-1"));
        assertThat(sent.status()).isEqualTo(202);
        assertThat(sent.body().get("queued")).isEmpty();
        assertThat(sent.body().get("queuedGuests")).extracting(JsonNode::asString)
                .containsExactly(f.dana.toString());
        Map<String, String> skipped = new HashMap<>();
        sent.body().get("skipped").forEach(s -> skipped.put(s.get("guestId").asString(), s.get("reason").asString()));
        assertThat(skipped).containsExactlyInAnyOrderEntriesOf(Map.of(f.ori.toString(), "NO_CONTACT_EMAIL",
                f.maya.toString(), "NOT_ELIGIBLE"));
        UUID danaLink = UUID.fromString(personalView(f.household, f.dana).get("id").asString());
        assertThat(rows("SELECT recipient_email AS recipient, kind FROM notification.email_message WHERE content_ref = ?", danaLink))
                .singleElement().satisfies(m -> assertThat(m).containsEntry("recipient", "dana@example.test")
                        .containsEntry("kind", "INVITATION"));
        assertThat(personalView(f.household, f.dana).get("deliveryStatus").asString()).isEqualTo("SENDING");

        RenderOutcome english = render(danaLink, Locale.ENGLISH);
        assertThat(english).isInstanceOf(RenderOutcome.Render.class);
        RenderOutcome.Render en = (RenderOutcome.Render) english;
        assertThat(en.text()).contains("Dear Dana,").contains("personal to you").contains("/rsvp#");
        RenderOutcome.Render he = (RenderOutcome.Render) render(danaLink, Locale.forLanguageTag("he"));
        assertThat(he.text()).contains("שלום Dana,").contains("הקישור אישי לך");
        assertThat(he.html()).contains("dir=\"rtl\"");

        // Switching off cancels the queued email; a render of the gone link cancels too.
        switchLinks(editor, invitation, false);
        assertThat(rows("SELECT status FROM notification.email_message WHERE content_ref = ?", danaLink))
                .singleElement().satisfies(m -> assertThat(m.get("status")).isEqualTo("CANCELLED"));
    }

    /**
     * CONCURRENCY §5a under real concurrency: a household-link save and a personal-link save on
     * fresh versions, repeated; the household's L2 serializes them and exactly one wins. Two
     * siblings' personal saves never conflict.
     */
    @Test
    void householdAndPersonalSavesSerializeOnTheHouseholdLock() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        switchLinks(editor, invitation, true);
        InvitationPrincipal household = rsvpService.resolve(householdToken(invitation)).orElseThrow();
        InvitationPrincipal dana = rsvpService.resolve(personalToken(invitation, f.dana)).orElseThrow();
        InvitationPrincipal ori = rsvpService.resolve(personalToken(invitation, f.ori)).orElseThrow();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 10; i++) {
                long householdVersion = version(household);
                long danaVersion = version(dana);
                // Both saves change Dana's answer, so each is in the other's scope (a household save
                // that leaves Dana's answer as it is doesn't make her personal form stale, §5a).
                List<Map<String, String>> stored = rows(
                        "SELECT attending::text AS a FROM invitation.rsvp_response WHERE guest_id = ?", f.dana);
                boolean next = stored.isEmpty() || !"true".equals(stored.getFirst().get("a"));
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<String> all = pool.submit(() -> attempt(barrier, household, householdVersion,
                        List.of(f.dana, f.ori, f.maya), next));
                Future<String> one = pool.submit(() -> attempt(barrier, dana, danaVersion, List.of(f.dana), next));
                assertThat(List.of(all.get(), one.get())).as("iteration " + i)
                        .containsExactlyInAnyOrder("ok", "stale");
            }
            for (int i = 0; i < 5; i++) {
                long danaVersion = version(dana);
                long oriVersion = version(ori);
                CyclicBarrier barrier = new CyclicBarrier(2);
                Future<String> a = pool.submit(() -> attempt(barrier, dana, danaVersion, List.of(f.dana), true));
                Future<String> b = pool.submit(() -> attempt(barrier, ori, oriVersion, List.of(f.ori), true));
                assertThat(List.of(a.get(), b.get())).as("siblings, iteration " + i).containsExactly("ok", "ok");
            }
        }
    }

    /** D-106: a bringer moved takes their plus-ones along; a bringer deleted leaves them as ordinary guests. */
    @Test
    void plusOnesFollowTheirBringer() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        Response saved = put(householdToken(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(f.dana, true), answer(f.ori, true), answer(f.maya, true)),
                "plusOnes", List.of(withBringer(plusOne(null, "Gil", true), f.dana),
                        withBringer(plusOne(null, "Tal", true), f.ori))));
        assertThat(saved.status()).as(String.valueOf(saved.body())).isEqualTo(200);
        UUID gil = memberId(saved, "Gil");
        UUID tal = memberId(saved, "Tal");

        UUID cohens = household("The Cohens", null, 0, List.of(Map.of("firstName", "Avi")));
        switchLinks(editor, invitationOf(cohens).get("id").asString(), true);
        switchLinks(editor, invitation, true);
        UUID danaLink = UUID.fromString(api.postJson(editor, personal(invitation, f.dana) + "/link", Map.of())
                .status() == 200 ? personalView(f.household, f.dana).get("id").asString() : null);

        long version = api.get(owner, path + "/guests/" + f.dana).body().get("version").asLong();
        Response moved = api.postJson(owner, path + "/guests/move", Map.of("targetHouseholdId", cohens,
                "guests", List.of(Map.of("id", f.dana, "version", version, "fromHouseholdId", f.household))));
        assertThat(moved.status()).as(String.valueOf(moved.body())).isEqualTo(200);
        JsonNode gilNow = api.get(owner, path + "/guests/" + gil).body();
        assertThat(gilNow.get("householdId").asString()).isEqualTo(cohens.toString());
        assertThat(gilNow.get("origin").asString()).isEqualTo("PLUS_ONE");
        assertThat(gilNow.get("broughtByGuestId").asString()).isEqualTo(f.dana.toString());
        assertThat(rows("SELECT household_id::text AS h FROM invitation.personal_invitation WHERE id = ?", danaLink))
                .singleElement().satisfies(r -> assertThat(r.get("h")).isEqualTo(cohens.toString()));
        assertThat(rows("SELECT household_id::text AS h FROM invitation.rsvp_response WHERE guest_id = ?", gil))
                .singleElement().satisfies(r -> assertThat(r.get("h")).isEqualTo(cohens.toString()));

        assertThat(api.delete(owner, path + "/guests/" + f.ori).status()).isEqualTo(204);
        JsonNode talNow = api.get(owner, path + "/guests/" + tal).body();
        assertThat(talNow.get("origin").asString()).isEqualTo("MANUAL");
        assertThat(talNow.get("broughtByGuestId").isNull()).isTrue();
    }

    /** GST-2 (D-106): only an adult who isn't a plus-one has an own allowance, and it can't go below their plus-ones. */
    @Test
    void theOwnAllowanceIsValidated() throws Exception {
        Response child = api.postJson(owner, path + "/households", Map.of("displayName", "The Abadis",
                "guests", List.of(Map.of("firstName", "Noa", "ageGroup", "CHILD", "plusOneAllowance", 1))));
        assertThat(child.fieldErrors()).containsEntry("/guests/0/plusOneAllowance", "ADULTS_ONLY");
        Response tooMany = api.postJson(owner, path + "/households", Map.of("displayName", "The Abadis",
                "guests", List.of(Map.of("firstName", "Noa", "plusOneAllowance", 11))));
        assertThat(tooMany.fieldErrors()).containsEntry("/guests/0/plusOneAllowance", "OUT_OF_RANGE");

        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        put(householdToken(invitation), Map.of("rsvpVersion", 0,
                "answers", List.of(answer(f.dana, true), answer(f.ori, true), answer(f.maya, true)),
                "plusOnes", List.of(withBringer(plusOne(null, "Gil", true), f.dana))));
        long version = api.get(owner, path + "/guests/" + f.dana).body().get("version").asLong();
        Response lowered = api.patchJson(owner, path + "/guests/" + f.dana,
                Map.of("plusOneAllowance", 0, "version", version));
        assertThat(lowered.status()).isEqualTo(409);
        assertThat(lowered.code()).isEqualTo("ALLOWANCE_BELOW_PLUS_ONES");
        Response raised = api.patchJson(owner, path + "/guests/" + f.dana,
                Map.of("plusOneAllowance", 2, "version", version));
        assertThat(raised.status()).isEqualTo(200);
        assertThat(raised.body().get("plusOneAllowance").asInt()).isEqualTo(2);
    }

    /** INV-3 for personal links: the delivery outcome moves the personal row, not the household's. */
    @Test
    void theEmailOutcomeMovesThePersonalLink() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        switchLinks(editor, invitation, true);
        UUID requestId = UUID.fromString(api.postJson(editor, path + "/invitations/send",
                Map.of("guestIds", List.of(f.dana)), Map.of("Idempotency-Key", "p-2")).text("requestId"));
        UUID danaLink = UUID.fromString(personalView(f.household, f.dana).get("id").asString());
        new TransactionTemplate(transactions).executeWithoutResult(status -> events.publishEvent(new EmailDispatched(
                WeddingId.of(wedding), EmailMessageId.of(UUID.randomUUID()), EmailKind.INVITATION, danaLink,
                Optional.of(requestId), "provider-1", Instant.now())));
        Instant deadline = Instant.now().plusSeconds(10);
        while (!personalView(f.household, f.dana).get("deliveryStatus").asString().equals("SENT")) {
            assertThat(Instant.now()).as("SENT within 10 s").isBefore(deadline);
            Thread.sleep(50);
        }
        assertThat(invitationOf(f.household).get("deliveryStatus").asString()).isEqualTo("NOT_SENT");
    }

    /** PRV-3 (D-106): an erased bringer's link stops for good; their plus-one keeps the attribution. */
    @Test
    void erasingABringerStopsTheirLinkAndKeepsTheAttribution() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        switchLinks(editor, invitation, true);
        String token = personalToken(invitation, f.dana);
        Response saved = put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(f.dana, true)),
                "plusOnes", List.of(plusOne(null, "Gil", true))));
        UUID gil = memberId(saved, "Gil");
        assertThat(api.postJson(owner, path + "/guests/" + f.dana + "/erasure", Map.of()).status()).isEqualTo(200);
        assertThat(get(token).status()).isEqualTo(404);
        assertThat(rows("SELECT anonymized_at IS NOT NULL AS a FROM invitation.personal_invitation "
                + "WHERE guest_id = ?", f.dana)).singleElement().satisfies(r -> assertThat(r.get("a")).isEqualTo("t"));
        assertThat(api.get(owner, path + "/guests/" + gil).body().get("broughtByGuestId").asString())
                .isEqualTo(f.dana.toString());
        assertThat(api.postJson(editor, personal(invitation, f.dana) + "/regenerate", Map.of()).status())
                .isEqualTo(409);
    }

    /** TENANCY T3b for personal links: another wedding's member can't reach them. */
    @Test
    void anotherWeddingsMemberCantReachPersonalLinks() throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        switchLinks(editor, invitation, true);
        User stranger = api.signIn("stranger");
        UUID other = api.createWedding(stranger).id();
        String foreign = "/api/v1/weddings/" + other + "/invitations/" + invitation;
        assertThat(api.postJson(stranger, foreign + "/personal/" + f.dana + "/link", Map.of()).status())
                .isEqualTo(404);
        assertThat(api.putJson(stranger, foreign + "/personal-links", Map.of("enabled", false)).status())
                .isEqualTo(404);
        assertThat(api.postJson(stranger, path + "/invitations/" + invitation + "/personal/" + f.dana + "/link",
                Map.of()).status()).isEqualTo(404);
    }

    /** RSVP-8, AT-14: a personal token appears in no log line. */
    @Test
    void thePersonalTokenIsNeverLogged(CapturedOutput output) throws Exception {
        Family f = family();
        String invitation = invitationOf(f.household).get("id").asString();
        switchLinks(editor, invitation, true);
        String token = personalToken(invitation, f.dana);
        get(token);
        put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(f.dana, true))));
        put(token, Map.of("rsvpVersion", 0, "answers", List.of(answer(f.dana, true))));
        assertThat(output.getAll()).doesNotContain(token);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    record Family(UUID household, UUID dana, UUID ori, UUID maya) {
    }

    /** The Levis: Dana (adult, own +1, an email), Ori (adult), Maya (child). */
    private Family family() throws Exception {
        UUID household = household("The Levis", "levis@example.test", 0, List.of(
                Map.of("firstName", "Dana", "lastName", "Levi", "email", "dana@example.test", "plusOneAllowance", 1),
                Map.of("firstName", "Ori", "lastName", "Levi", "plusOneAllowance", 1),
                Map.of("firstName", "Maya", "lastName", "Levi", "ageGroup", "CHILD")));
        JsonNode members = api.get(owner, path + "/households/" + household).body().get("members");
        Map<String, UUID> ids = new HashMap<>();
        members.forEach(m -> ids.put(m.get("firstName").asString(), UUID.fromString(m.get("id").asString())));
        return new Family(household, ids.get("Dana"), ids.get("Ori"), ids.get("Maya"));
    }

    private UUID household(String name, String email, int allowance, List<Map<String, Object>> guests)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", name);
        body.put("plusOneAllowance", allowance);
        if (email != null) {
            body.put("contactEmail", email);
        }
        body.put("guests", guests);
        Response created = api.postJson(owner, path + "/households", body);
        assertThat(created.status()).as(String.valueOf(created.body())).isEqualTo(201);
        return created.id();
    }

    private JsonNode invitationOf(UUID household) throws Exception {
        return api.get(owner, path + "/invitations?householdId=" + household).body().get("items").get(0);
    }

    private JsonNode personalView(UUID household, UUID guest) throws Exception {
        for (JsonNode p : invitationOf(household).get("personalInvitations")) {
            if (p.get("guestId").asString().equals(guest.toString())) {
                return p;
            }
        }
        throw new AssertionError("no personal invitation for " + guest);
    }

    private JsonNode guestItem(UUID guest) throws Exception {
        for (JsonNode item : api.get(owner, path + "/guests?size=100").body().get("items")) {
            if (item.get("id").asString().equals(guest.toString())) {
                return item;
            }
        }
        throw new AssertionError("not listed: " + guest);
    }

    private String personal(String invitation, UUID guest) {
        return path + "/invitations/" + invitation + "/personal/" + guest;
    }

    private Response switchLinks(User user, String invitation, boolean enabled) throws Exception {
        return api.putJson(user, path + "/invitations/" + invitation + "/personal-links", Map.of("enabled", enabled));
    }

    private String personalToken(String invitation, UUID guest) throws Exception {
        Response link = api.postJson(editor, personal(invitation, guest) + "/link", Map.of());
        assertThat(link.status()).as(String.valueOf(link.body())).isEqualTo(200);
        String url = link.text("url");
        return url.substring(url.indexOf('#') + 1);
    }

    private String householdToken(String invitation) throws Exception {
        String url = api.postJson(editor, path + "/invitations/" + invitation + "/link", Map.of()).text("url");
        return url.substring(url.indexOf('#') + 1);
    }

    private long version(InvitationPrincipal principal) {
        return rsvpService.page(principal).rsvpVersion();
    }

    private String attempt(CyclicBarrier barrier, InvitationPrincipal principal, long version, List<UUID> guests,
                           boolean attending) throws Exception {
        List<RsvpSubmission.AnswerInput> answers = new ArrayList<>();
        guests.forEach(g -> answers.add(new RsvpSubmission.AnswerInput(g, attending, null, null)));
        barrier.await();
        try {
            rsvpService.submit(principal, new RsvpSubmission(version, answers, List.of()));
            return "ok";
        } catch (DomainProblem e) {
            assertThat(e.type()).isEqualTo(ProblemType.STALE_RSVP);
            return "stale";
        }
    }

    private RenderOutcome render(UUID personalInvitation, Locale locale) {
        EmailContentProvider provider = providers.stream().filter(p -> p.kinds().contains(EmailKind.INVITATION))
                .findFirst().orElseThrow();
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        return tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> provider.render(new RenderRequest(
                WeddingId.of(wedding), EmailKind.INVITATION, personalInvitation, OptionalLong.empty(), locale))));
    }

    private Response get(String token) throws Exception {
        return perform(MockMvcRequestBuilders.get(RSVP), token);
    }

    private Response put(String token, Object body) throws Exception {
        return perform(MockMvcRequestBuilders.put(RSVP).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)), token);
    }

    private Response perform(MockHttpServletRequestBuilder request, String token) throws Exception {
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

    private static UUID memberId(Response page, String firstName) {
        for (JsonNode m : page.body().get("members")) {
            if (m.get("firstName").asString().equals(firstName)) {
                return UUID.fromString(m.get("guestId").asString());
            }
        }
        throw new AssertionError("no member " + firstName);
    }

    private static Map<String, Object> answer(UUID guest, boolean attending) {
        Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("guestId", guest);
        answer.put("attending", attending);
        return answer;
    }

    private static Map<String, Object> plusOne(String existingId, String first, boolean attending) {
        Map<String, Object> plusOne = new LinkedHashMap<>();
        if (existingId != null) {
            plusOne.put("existingId", existingId);
        }
        plusOne.put("firstName", first);
        plusOne.put("ageGroup", "ADULT");
        plusOne.put("attending", attending);
        return plusOne;
    }

    private static Map<String, Object> withMeal(Map<String, Object> answer, UUID meal) {
        answer.put("mealOptionId", meal);
        return answer;
    }

    private static Map<String, Object> withBringer(Map<String, Object> plusOne, UUID bringer) {
        plusOne.put("broughtByGuestId", bringer);
        return plusOne;
    }
}
