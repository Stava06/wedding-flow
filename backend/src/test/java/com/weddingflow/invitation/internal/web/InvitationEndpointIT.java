package com.weddingflow.invitation.internal.web;

import static com.weddingflow.support.WeddingApi.addMember;
import static com.weddingflow.support.WeddingApi.auditActions;
import static com.weddingflow.support.WeddingApi.count;
import static com.weddingflow.support.WeddingApi.forceStatus;
import static com.weddingflow.support.WeddingApi.rows;
import static com.weddingflow.support.WeddingApi.update;
import static org.assertj.core.api.Assertions.assertThat;

import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.notification.EmailCancelled;
import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailDispatched;
import com.weddingflow.notification.EmailFailed;
import com.weddingflow.notification.EmailFailureCode;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.shared.EmailMessageId;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.WeddingApi;
import com.weddingflow.support.WeddingApi.Response;
import com.weddingflow.support.WeddingApi.User;

/**
 * Slice 7.4, the couple's side of invitations (API.md §B6; INV-3…INV-7, CONCURRENCY §8, §16):
 * list and display states, send through the email queue with a required Idempotency-Key, the
 * delivery outcome, copy link, revoke and regenerate, expiry when the wedding leaves PLANNING,
 * and no plaintext token in logs.
 */
@ExtendWith(OutputCaptureExtension.class)
class InvitationEndpointIT extends AbstractPostgresIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper json;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    TenantContext tenant;

    @Autowired
    List<EmailContentProvider> providers;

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
        path = "/api/v1/weddings/" + wedding + "/invitations";
    }

    @Test
    void theListShowsEveryHouseholdsInvitationWithItsState() throws Exception {
        household("The Levis", "levis@example.test", "Dana", "Ori");
        household("The Cohens", null, "Avi");

        Response list = api.get(viewer, path);
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.body().get("totalItems").asLong()).isEqualTo(2);
        JsonNode first = list.body().get("items").get(0);
        assertThat(first.get("householdName").asString()).isEqualTo("The Cohens");
        assertThat(first.get("hasContactEmail").asBoolean()).isFalse();
        assertThat(first.get("displayState").asString()).isEqualTo("NOT_SENT");
        assertThat(first.get("deliveryStatus").asString()).isEqualTo("NOT_SENT");
        assertThat(first.get("tokenGeneration").asInt()).isEqualTo(1);
        assertThat(first.get("memberCount").asInt()).isEqualTo(1);
        assertThat(first.get("attendingCount").asInt()).isZero();
        assertThat(first.get("revokedAt").isNull()).isTrue();
        assertThat(first.has("contactEmail")).isFalse();
        assertThat(list.body().get("items").get(1).get("memberCount").asInt()).isEqualTo(2);

        assertThat(names(api.get(viewer, path + "?sort=householdName,desc"))).containsExactly("The Levis", "The Cohens");
        assertThat(names(api.postJson(viewer, path + "/search", Map.of("q", "levi")))).containsExactly("The Levis");
        assertThat(api.postJson(viewer, path + "/search", Map.of("q", "l")).fieldErrors()).containsEntry("/q", "TOO_SHORT");
        assertThat(api.get(viewer, path + "?sort=nope").fieldErrors()).containsEntry("#/query/sort", "UNKNOWN_VALUE");
        assertThat(api.get(viewer, path + "?size=101").status()).isEqualTo(400);
        assertThat(api.get(viewer, path + "?state=BOGUS").status()).isEqualTo(400);

        UUID levis = invitationOf("The Levis");
        assertThat(api.postJson(editor, path + "/" + levis + "/revoke", Map.of()).status()).isEqualTo(200);
        assertThat(names(api.get(viewer, path + "?state=REVOKED"))).containsExactly("The Levis");
        assertThat(names(api.get(viewer, path + "?state=NOT_SENT&state=SENT"))).containsExactly("The Cohens");
        assertThat(api.get(viewer, path + "/" + levis).body().get("displayState").asString()).isEqualTo("REVOKED");
        assertThat(api.get(stranger, path).status()).isEqualTo(404);
        assertThat(api.get(viewer, path + "/" + UUID.randomUUID()).status()).isEqualTo(404);
    }

    /** D-84: an erased member no longer counts, on the invitation and on the household (API.md §B4, §B6). */
    @Test
    void memberCountLeavesOutErasedMembers() throws Exception {
        UUID household = household("The Levis", "levis@example.test", "Dana", "Ori");
        UUID ori = UUID.fromString(rows("SELECT id::text AS id FROM guest.guest WHERE household_id = ? AND first_name = 'Ori'",
                household).getFirst().get("id"));
        assertThat(api.postJson(owner, "/api/v1/weddings/" + wedding + "/guests/" + ori + "/erasure", Map.of()).status())
                .isBetween(200, 299);

        UUID levis = invitationOf("The Levis");
        assertThat(api.get(viewer, path + "/" + levis).body().get("memberCount").asInt()).isEqualTo(1);
        assertThat(api.get(viewer, path).body().get("items").get(0).get("memberCount").asInt()).isEqualTo(1);
        assertThat(api.get(viewer, "/api/v1/weddings/" + wedding + "/households/" + household).body()
                .get("memberCount").asInt()).isEqualTo(1);
    }

    @Test
    void sendQueuesOneEmailPerHouseholdAndReplaysTheSameKey() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        household("The Cohens", null, "Avi");
        household("The Abadis", "abadis@example.test", "Noa");
        UUID levis = invitationOf("The Levis");
        UUID cohens = invitationOf("The Cohens");
        UUID abadis = invitationOf("The Abadis");
        assertThat(api.postJson(editor, path + "/" + abadis + "/revoke", Map.of()).status()).isEqualTo(200);
        Map<String, Object> body = Map.of("invitationIds", List.of(levis, cohens, abadis));

        Response sent = send(editor, body, "send-1");
        assertThat(sent.status()).isEqualTo(202);
        UUID requestId = UUID.fromString(sent.text("requestId"));
        assertThat(sent.body().get("queued")).extracting(JsonNode::asString).containsExactly(levis.toString());
        assertThat(skipped(sent)).containsExactlyInAnyOrderEntriesOf(Map.of(cohens.toString(), "NO_CONTACT_EMAIL",
                abadis.toString(), "REVOKED"));
        assertThat(rows("SELECT kind, status, content_version::text AS v, request_ref::text AS r, idempotency_key AS k, "
                + "locale FROM notification.email_message WHERE content_ref = ?", levis)).singleElement()
                .satisfies(m -> assertThat(m).containsEntry("kind", "INVITATION").containsEntry("status", "PENDING")
                        .containsEntry("v", "1").containsEntry("r", requestId.toString())
                        .containsEntry("k", "inv:" + levis + ":" + requestId).containsEntry("locale", "en"));
        assertThat(state(levis)).isEqualTo("SENDING");

        Response replay = send(editor, body, "send-1");
        assertThat(replay.status()).isEqualTo(202);
        assertThat(replay.body()).isEqualTo(sent.body());
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE content_ref = ?", levis)).isEqualTo(1);

        assertThat(send(editor, Map.of("invitationIds", List.of(levis)), "send-1").problem())
                .isEqualTo("idempotency-key-reused");
        Response again = send(editor, body, "send-2");
        assertThat(skipped(again)).containsEntry(levis.toString(), "ALREADY_SENDING");
        assertThat(again.body().get("queued").isEmpty()).isTrue();

        assertThat(api.postJson(editor, path + "/send", body).code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        assertThat(send(editor, Map.of("invitationIds", List.of()), "send-3").fieldErrors())
                .containsEntry("/invitationIds", "TOO_FEW_ITEMS");
        assertThat(send(editor, Map.of("invitationIds", List.of(levis, levis)), "send-4").fieldErrors())
                .containsEntry("/invitationIds/1", "DUPLICATE_VALUE");
        assertThat(send(editor, Map.of("invitationIds", List.of(levis, UUID.randomUUID())), "send-5").status())
                .isEqualTo(404);
        assertThat(send(viewer, body, "send-6").status()).isEqualTo(403);
        assertThat(send(stranger, body, "send-7").status()).isEqualTo(404);
    }

    @Test
    void theEmailOutcomeMovesTheInvitationToSentOrFailed() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        household("The Cohens", "cohens@example.test", "Avi");
        UUID levis = invitationOf("The Levis");
        UUID cohens = invitationOf("The Cohens");
        UUID requestId = UUID.fromString(send(editor, Map.of("invitationIds", List.of(levis, cohens)), "k1")
                .text("requestId"));

        publish(new EmailFailed(WeddingId.of(wedding), EmailMessageId.of(UUID.randomUUID()), EmailKind.INVITATION, cohens,
                Optional.of(requestId), false, Optional.empty(), Instant.now()));
        publish(new EmailDispatched(WeddingId.of(wedding), EmailMessageId.of(UUID.randomUUID()), EmailKind.INVITATION,
                levis, Optional.of(UUID.randomUUID()), "stale", Instant.now()));
        publish(new EmailDispatched(WeddingId.of(wedding), EmailMessageId.of(UUID.randomUUID()), EmailKind.INVITATION,
                levis, Optional.of(requestId), "provider-1", Instant.now()));
        publish(new EmailFailed(WeddingId.of(wedding), EmailMessageId.of(UUID.randomUUID()), EmailKind.INVITATION, cohens,
                Optional.of(requestId), true, Optional.of(EmailFailureCode.INVALID_RECIPIENT), Instant.now()));
        await(() -> state(levis).equals("SENT") && state(cohens).equals("FAILED"));

        JsonNode sent = api.get(viewer, path + "/" + levis).body();
        assertThat(sent.get("displayState").asString()).isEqualTo("SENT");
        assertThat(sent.get("lastSentAt").isNull()).isFalse();
        JsonNode failed = api.get(viewer, path + "/" + cohens).body();
        assertThat(failed.get("displayState").asString()).isEqualTo("FAILED");
        assertThat(failed.get("lastFailureCode").asString()).isEqualTo("INVALID_RECIPIENT");

        // A re-send clears the failure code in the same update (G-2).
        send(editor, Map.of("invitationIds", List.of(cohens)), "k2");
        JsonNode resent = api.get(viewer, path + "/" + cohens).body();
        assertThat(resent.get("deliveryStatus").asString()).isEqualTo("SENDING");
        assertThat(resent.get("lastFailureCode").isNull()).isTrue();
    }

    /** CONCURRENCY §8 (e): a re-delivered {@code EmailDispatched} matches no row the second time. */
    @Test
    void theSameEmailDispatchedTwiceChangesTheRowOnce() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        UUID requestId = UUID.fromString(send(editor, Map.of("invitationIds", List.of(levis)), "k1").text("requestId"));
        EmailDispatched dispatched = new EmailDispatched(WeddingId.of(wedding), EmailMessageId.of(UUID.randomUUID()),
                EmailKind.INVITATION, levis, Optional.of(requestId), "provider-1", Instant.now());

        publish(dispatched);
        awaitDelivered(dispatched.messageId().value());
        assertThat(state(levis)).isEqualTo("SENT");
        String version = rowVersion(levis);

        publish(dispatched);
        awaitDelivered(dispatched.messageId().value());
        assertThat(count("SELECT count(*) FROM platform.event_publication WHERE serialized_event LIKE ?",
                "%" + dispatched.messageId().value() + "%")).as("both deliveries reached the listener").isEqualTo(2);
        assertThat(rowVersion(levis)).as("the second delivery updated nothing").isEqualTo(version);
        assertThat(state(levis)).isEqualTo("SENT");
    }

    /**
     * CONCURRENCY §8 (d): a failure after the emails are queued (here: storing the idempotent
     * response, step 4) rolls back everything: no email row, no state change, no key. A retry
     * with the same key then succeeds.
     */
    @Test
    void aFailureAfterTheEmailIsQueuedLeavesNoRows() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        Map<String, Object> body = Map.of("invitationIds", List.of(levis));
        update("""
                CREATE FUNCTION platform.test_fail_after_enqueue() RETURNS trigger LANGUAGE plpgsql
                AS $$ BEGIN RAISE EXCEPTION 'injected failure after enqueue'; END $$""");
        try {
            update("""
                    CREATE TRIGGER test_fail_after_enqueue BEFORE UPDATE ON platform.idempotency_key
                       FOR EACH ROW WHEN (NEW.idem_key = 'fail-after-enqueue')
                       EXECUTE FUNCTION platform.test_fail_after_enqueue()""");
            assertThat(send(editor, body, "fail-after-enqueue").status()).isEqualTo(500);
        } finally {
            update("DROP TRIGGER IF EXISTS test_fail_after_enqueue ON platform.idempotency_key");
            update("DROP FUNCTION platform.test_fail_after_enqueue()");
        }

        assertThat(count("SELECT count(*) FROM notification.email_message WHERE content_ref = ?", levis)).isZero();
        assertThat(count("SELECT count(*) FROM platform.idempotency_key WHERE wedding_id = ?", wedding)).isZero();
        assertThat(rows("SELECT delivery_status, send_request_id FROM invitation.invitation WHERE id = ?", levis))
                .singleElement().satisfies(r -> assertThat(r).containsEntry("delivery_status", "NOT_SENT")
                        .containsEntry("send_request_id", null));

        assertThat(send(editor, body, "fail-after-enqueue").status()).isEqualTo(202);
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE content_ref = ?", levis)).isEqualTo(1);
        assertThat(state(levis)).isEqualTo("SENDING");
    }

    /**
     * CONCURRENCY §15.3, D-86: the renderer cancels the email of an invitation whose stored link
     * can't be decrypted (a retired key); {@code EmailCancelled} for the request that queued it
     * moves the invitation to {@code FAILED} with {@code LINK_UNREADABLE} ("link needs
     * regenerating"), not back to {@code NOT_SENT}. A bulk send skips it as {@code LINK_UNREADABLE}
     * (another email would fail the same way); regenerating clears the state, and then it sends.
     */
    @Test
    void anUnreadableLinkCancelsTheEmailAndTheInvitationFails() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        UUID requestId = UUID.fromString(send(editor, Map.of("invitationIds", List.of(levis)), "k1").text("requestId"));
        update("UPDATE invitation.invitation SET token_kid = 'retired' WHERE id = ?", levis);
        assertThat(render(levis, 1)).isEqualTo(new RenderOutcome.Cancel("LINK_UNREADABLE"));

        EmailCancelled stale = cancelled(levis, UUID.randomUUID());
        publish(stale);
        awaitDelivered(stale.messageId().value());
        assertThat(state(levis)).as("another request's cancel changes nothing").isEqualTo("SENDING");

        publish(cancelled(levis, requestId));
        await(() -> state(levis).equals("FAILED"));
        JsonNode view = api.get(viewer, path + "/" + levis).body();
        assertThat(view.get("displayState").asString()).isEqualTo("FAILED");
        assertThat(view.get("lastFailureCode").asString()).isEqualTo("LINK_UNREADABLE");
        assertThat(view.get("anonymized").asBoolean()).isFalse();

        household("The Cohens", "cohens@example.test", "Avi");
        UUID cohens = invitationOf("The Cohens");
        Response bulk = send(editor, Map.of("invitationIds", List.of(levis, cohens)), "k-bulk");
        assertThat(bulk.status()).isEqualTo(202);
        assertThat(skipped(bulk)).containsExactly(Map.entry(levis.toString(), "LINK_UNREADABLE"));
        assertThat(bulk.body().get("queued").values().stream().map(JsonNode::asString).toList())
                .containsExactly(cohens.toString());
        assertThat(state(levis)).as("not re-queued").isEqualTo("FAILED");
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE content_ref = ?", levis)).isEqualTo(1);

        Response regenerated = api.postJson(editor, path + "/" + levis + "/regenerate", Map.of());
        assertThat(regenerated.status()).isEqualTo(200);
        assertThat(regenerated.text("deliveryStatus")).isEqualTo("NOT_SENT");
        assertThat(regenerated.body().get("lastFailureCode").isNull()).isTrue();
        assertThat(skipped(send(editor, Map.of("invitationIds", List.of(levis)), "k2"))).isEmpty();
        assertThat(state(levis)).isEqualTo("SENDING");
        assertThat(api.get(viewer, path + "/" + levis).body().get("lastFailureCode").isNull()).isTrue();
    }

    /**
     * CONCURRENCY §15.1 and §15.3: a send that read {@code PLANNING} commits its {@code SENDING}
     * after the {@code WeddingStatusChanged} listener ran (simulated by changing the status without
     * the event). The renderer cancels the email, and {@code EmailCancelled} resets the row.
     */
    @Test
    void aSendThatRacedTheWeddingLeavingPlanningDoesntStaySending() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        UUID requestId = UUID.fromString(send(editor, Map.of("invitationIds", List.of(levis)), "k1").text("requestId"));
        forceStatus(wedding, "COMPLETED");
        assertThat(state(levis)).isEqualTo("SENDING");
        assertThat(render(levis, 1)).isEqualTo(new RenderOutcome.Cancel("WEDDING_NOT_PLANNING"));

        publish(cancelled(levis, requestId));
        await(() -> state(levis).equals("NOT_SENT"));
        assertThat(rows("SELECT send_request_id FROM invitation.invitation WHERE id = ?", levis).getFirst())
                .containsEntry("send_request_id", null);
    }

    @Test
    void copyLinkDecryptsTheTokenForEditorsAndIsAudited(CapturedOutput output) throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");

        Response revealed = api.postJson(editor, path + "/" + levis + "/link", Map.of());
        assertThat(revealed.status()).isEqualTo(200);
        assertThat(revealed.raw().getHeader("Cache-Control")).contains("no-store");
        String url = revealed.text("url");
        assertThat(url).matches("https?://[^#]+/rsvp#[A-Za-z0-9_-]{43}");
        String token = url.substring(url.indexOf('#') + 1);
        assertThat(hashOf(levis)).isEqualTo(sha256(token));
        assertThat(revealed.body().get("tokenGeneration").asInt()).isEqualTo(1);
        assertThat(rows("SELECT action, target_type, target_id::text AS target FROM audit.audit_entry "
                + "WHERE wedding_id = ? AND action = 'LINK_REVEALED'", wedding)).singleElement()
                .satisfies(a -> assertThat(a).containsEntry("target_type", "INVITATION")
                        .containsEntry("target", levis.toString()));

        assertThat(api.postJson(viewer, path + "/" + levis + "/link", Map.of()).status()).isEqualTo(403);
        assertThat(api.postJson(stranger, path + "/" + levis + "/link", Map.of()).status()).isEqualTo(404);
        api.postJson(editor, path + "/" + levis + "/revoke", Map.of());
        Response revoked = api.postJson(editor, path + "/" + levis + "/link", Map.of());
        assertThat(revoked.problem()).isEqualTo("invitation-revoked");
        assertThat(revoked.body().get("invitationId").asString()).isEqualTo(levis.toString());
        assertThat(output.getAll()).doesNotContain(token);
    }

    @Test
    void revokeKillsTheLinkAndCancelsThePendingEmail() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        send(editor, Map.of("invitationIds", List.of(levis)), "k1");

        Response revoked = api.postJson(editor, path + "/" + levis + "/revoke", Map.of());
        assertThat(revoked.status()).isEqualTo(200);
        assertThat(revoked.text("displayState")).isEqualTo("REVOKED");
        assertThat(revoked.text("deliveryStatus")).isEqualTo("NOT_SENT");
        assertThat(revoked.body().get("revokedAt").isNull()).isFalse();
        assertThat(rows("SELECT token_hash IS NULL AND token_ciphertext IS NULL AND token_kid IS NULL AS gone, "
                + "send_request_id IS NULL AS cleared FROM invitation.invitation WHERE id = ?", levis)).singleElement()
                .satisfies(i -> assertThat(i).containsEntry("gone", "t").containsEntry("cleared", "t"));
        assertThat(rows("SELECT status FROM notification.email_message WHERE content_ref = ?", levis))
                .extracting(r -> r.get("status")).containsExactly("CANCELLED");
        assertThat(api.postJson(owner, path + "/" + levis + "/revoke", Map.of()).status()).isEqualTo(200);
        assertThat(auditActions(wedding).stream().filter("LINK_REVOKED"::equals)).hasSize(1);
        assertThat(api.postJson(viewer, path + "/" + levis + "/revoke", Map.of()).status()).isEqualTo(403);
    }

    @Test
    void regenerateIssuesANewTokenAndTheOldOneIsDead() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        String oldToken = token(api.postJson(editor, path + "/" + levis + "/link", Map.of()).text("url"));
        send(editor, Map.of("invitationIds", List.of(levis)), "k1");
        assertThat(render(levis, 1)).isInstanceOf(RenderOutcome.Render.class);

        Response regenerated = api.postJson(editor, path + "/" + levis + "/regenerate", Map.of());
        assertThat(regenerated.status()).isEqualTo(200);
        assertThat(regenerated.body().get("tokenGeneration").asInt()).isEqualTo(2);
        assertThat(regenerated.text("deliveryStatus")).isEqualTo("NOT_SENT");
        assertThat(hashOf(levis)).isNotEqualTo(sha256(oldToken));
        assertThat(count("SELECT count(*) FROM invitation.invitation WHERE token_hash = decode(?, 'hex')",
                sha256(oldToken))).isZero();
        assertThat(rows("SELECT status FROM notification.email_message WHERE content_ref = ?", levis))
                .extracting(r -> r.get("status")).containsExactly("CANCELLED");
        // An email queued for generation 1 and already claimed is cancelled at render time (CONC §16).
        assertThat(render(levis, 1)).isEqualTo(new RenderOutcome.Cancel("LINK_REGENERATED"));

        String newToken = token(api.postJson(editor, path + "/" + levis + "/link", Map.of()).text("url"));
        assertThat(newToken).isNotEqualTo(oldToken);
        assertThat(hashOf(levis)).isEqualTo(sha256(newToken));
        RenderOutcome.Render email = (RenderOutcome.Render) render(levis, 2);
        assertThat(email.text()).contains("/rsvp#" + newToken).contains("The Levis");
        assertThat(email.html()).contains("/rsvp#" + newToken);
        assertThat(auditActions(wedding)).contains("LINK_REGENERATED");

        // Revoked, then regenerated: the link works again under a new generation.
        api.postJson(editor, path + "/" + levis + "/revoke", Map.of());
        Response back = api.postJson(editor, path + "/" + levis + "/regenerate", Map.of());
        assertThat(back.text("displayState")).isEqualTo("NOT_SENT");
        assertThat(back.body().get("tokenGeneration").asInt()).isEqualTo(3);
        assertThat(back.body().get("revokedAt").isNull()).isTrue();
    }

    @Test
    void anAnonymizedLinkCantBeRegenerated() throws Exception {
        UUID household = household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        UUID dana = UUID.fromString(rows("SELECT id::text AS id FROM guest.guest WHERE household_id = ?", household)
                .getFirst().get("id"));
        assertThat(api.postJson(owner, "/api/v1/weddings/" + wedding + "/guests/" + dana + "/erasure", Map.of())
                .status()).isEqualTo(200);

        Response refused = api.postJson(editor, path + "/" + levis + "/regenerate", Map.of());
        assertThat(refused.problem()).isEqualTo("conflict");
        assertThat(refused.code()).isEqualTo("ANONYMIZED");
        assertThat(api.get(viewer, path + "/" + levis).body().get("displayState").asString()).isEqualTo("REVOKED");
        assertThat(api.get(viewer, path + "/" + levis).body().get("anonymized").asBoolean()).isTrue();   // D-86
        assertThat(api.postJson(editor, path + "/" + levis + "/link", Map.of()).problem())
                .isEqualTo("invitation-revoked");
        assertThat(skipped(send(editor, Map.of("invitationIds", List.of(levis)), "k1")))
                .containsEntry(levis.toString(), "REVOKED");
    }

    @Test
    void linksExpireWhenTheWeddingLeavesPlanning() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        send(editor, Map.of("invitationIds", List.of(levis)), "k1");

        forceStatus(wedding, "COMPLETED");
        assertThat(render(levis, 1)).isEqualTo(new RenderOutcome.Cancel("WEDDING_NOT_PLANNING"));
        Response completed = send(editor, Map.of("invitationIds", List.of(levis)), "k2");
        assertThat(completed.problem()).isEqualTo("wedding-not-planning");
        assertThat(completed.body().get("weddingStatus").asString()).isEqualTo("COMPLETED");
        assertThat(api.postJson(editor, path + "/" + levis + "/link", Map.of()).problem())
                .isEqualTo("wedding-not-planning");
        assertThat(api.postJson(editor, path + "/" + levis + "/regenerate", Map.of()).problem())
                .isEqualTo("wedding-not-planning");
        assertThat(api.postJson(editor, path + "/" + levis + "/revoke", Map.of()).status()).isEqualTo(200);
        forceStatus(wedding, "ARCHIVED");
        assertThat(api.postJson(editor, path + "/" + levis + "/link", Map.of()).problem())
                .isEqualTo("wedding-archived");
        assertThat(api.get(viewer, path).status()).isEqualTo(200);
    }

    @Test
    void cancellingTheWeddingStopsPendingSends() throws Exception {
        household("The Levis", "levis@example.test", "Dana");
        UUID levis = invitationOf("The Levis");
        send(editor, Map.of("invitationIds", List.of(levis)), "k1");
        String weddingPath = "/api/v1/weddings/" + wedding;

        assertThat(api.postJson(owner, weddingPath + "/cancellation",
                Map.of("version", api.get(owner, weddingPath).version())).status()).isEqualTo(200);
        await(() -> state(levis).equals("NOT_SENT"));
        assertThat(rows("SELECT status FROM notification.email_message WHERE content_ref = ?", levis))
                .extracting(r -> r.get("status")).containsExactly("CANCELLED");
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private UUID household(String name, String email, String... guests) throws Exception {
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("displayName", name);
        if (email != null) {
            body.put("contactEmail", email);
        }
        body.put("guests", java.util.Arrays.stream(guests).map(g -> Map.of("firstName", g)).toList());
        Response created = api.postJson(owner, "/api/v1/weddings/" + wedding + "/households", body);
        assertThat(created.status()).isEqualTo(201);
        return created.id();
    }

    private UUID invitationOf(String household) throws Exception {
        for (JsonNode item : api.get(viewer, path).body().get("items")) {
            if (item.get("householdName").asString().equals(household)) {
                return UUID.fromString(item.get("id").asString());
            }
        }
        throw new AssertionError("no invitation for " + household);
    }

    private Response send(User user, Map<String, Object> body, String key) throws Exception {
        return api.postJson(user, path + "/send", body, Map.of("Idempotency-Key", key));
    }

    private static List<String> names(Response page) {
        List<String> names = new java.util.ArrayList<>();
        page.body().get("items").forEach(i -> names.add(i.get("householdName").asString()));
        return names;
    }

    private static Map<String, String> skipped(Response sent) {
        Map<String, String> skipped = new java.util.LinkedHashMap<>();
        sent.body().get("skipped").forEach(s -> skipped.put(s.get("invitationId").asString(), s.get("reason").asString()));
        return skipped;
    }

    private static String state(UUID invitation) throws Exception {
        return rows("SELECT delivery_status FROM invitation.invitation WHERE id = ?", invitation).getFirst()
                .get("delivery_status");
    }

    private static String hashOf(UUID invitation) throws Exception {
        return rows("SELECT encode(token_hash, 'hex') AS h FROM invitation.invitation WHERE id = ?", invitation)
                .getFirst().get("h");
    }

    private static String token(String url) {
        return url.substring(url.indexOf('#') + 1);
    }

    private static String sha256(String token) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(Base64.getUrlDecoder().decode(token)));
    }

    private EmailCancelled cancelled(UUID invitation, UUID requestId) {
        return new EmailCancelled(WeddingId.of(wedding), EmailMessageId.of(UUID.randomUUID()), EmailKind.INVITATION,
                invitation, Optional.of(requestId), Instant.now());
    }

    /** Every listener of the events that carry this message id has completed. */
    private static void awaitDelivered(UUID messageId) throws Exception {
        await(() -> count("SELECT count(*) FROM platform.event_publication WHERE serialized_event LIKE ? "
                + "AND completion_date IS NULL", "%" + messageId + "%") == 0);
    }

    /** The row version's system column: it changes with every update of the row, even a no-op SET. */
    private static String rowVersion(UUID invitation) throws Exception {
        return rows("SELECT xmin::text AS x FROM invitation.invitation WHERE id = ?", invitation).getFirst().get("x");
    }

    private void publish(Object event) {
        new TransactionTemplate(transactions).executeWithoutResult(status -> events.publishEvent(event));
    }

    private RenderOutcome render(UUID invitation, long generation) {
        EmailContentProvider provider = providers.stream().filter(p -> p.kinds().contains(EmailKind.INVITATION))
                .findFirst().orElseThrow();
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        return tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> provider.render(new RenderRequest(
                WeddingId.of(wedding), EmailKind.INVITATION, invitation, OptionalLong.of(generation), Locale.ENGLISH))));
    }

    private static void await(Callable<Boolean> condition) throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (!condition.call()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("condition not met within 10 s");
            }
            Thread.sleep(50);
        }
    }
}
