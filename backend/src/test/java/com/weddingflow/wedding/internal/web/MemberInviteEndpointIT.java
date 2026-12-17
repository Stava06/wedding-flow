package com.weddingflow.wedding.internal.web;

import static com.weddingflow.wedding.internal.web.WeddingApi.addMember;
import static com.weddingflow.wedding.internal.web.WeddingApi.auditActions;
import static com.weddingflow.wedding.internal.web.WeddingApi.count;
import static com.weddingflow.wedding.internal.web.WeddingApi.forceStatus;
import static com.weddingflow.wedding.internal.web.WeddingApi.rows;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import org.junit.jupiter.api.extension.ExtendWith;

import tools.jackson.databind.json.JsonMapper;

import com.weddingflow.notification.EmailContentProvider;
import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.MutableClock;
import com.weddingflow.wedding.internal.web.WeddingApi.Response;
import com.weddingflow.wedding.internal.web.WeddingApi.User;

/**
 * Co-owner invites (API.md §B2; IAM-6, D-26, D-14) over HTTP with the real {@code OutboundEmails}
 * and the real {@code MEMBER_INVITE} content provider.
 *
 * <p><b>Background dispatcher.</b> Until the scheduling fix lands, Spring Modulith Moments'
 * {@code @EnableScheduling} lets the email worker run every 5 s in every test context, so a queued
 * row may be claimed (and fail, there is no SMTP server) at any moment. These tests therefore
 * assert on what the wedding module controls: that the row was queued with the right kind,
 * reference, recipient and language, and, after a revoke or cancellation, that it is
 * {@code CANCELLED} <i>or</i> was already claimed by the worker, in which case the renderer's own
 * check (also asserted here) cancels it. Nothing waits for, or depends on, a row staying
 * {@code PENDING} over time.
 */
@ExtendWith(OutputCaptureExtension.class)
class MemberInviteEndpointIT extends AbstractPostgresIT {

    private static final String ACCEPT = "/api/v1/member-invites/acceptance";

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
    MutableClock clock;

    WeddingApi api;
    User owner;
    User editor;
    User partner;
    UUID wedding;
    String path;

    @BeforeEach
    void setUp() throws Exception {
        api = new WeddingApi(mvc, json);
        owner = api.signIn("owner");
        editor = api.signIn("editor");
        partner = api.signIn("partner");
        wedding = api.createWedding(owner, Map.of("displayName", "<b>Dana</b> & \"Noa\"", "locale", "he")).id();
        addMember(wedding, editor, "EDITOR");
        path = "/api/v1/weddings/" + wedding;
    }

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    // ---- create ------------------------------------------------------------------------------

    @Test
    void anOwnerInvitesTheTokenIsStoredOnlyHashedAndSealedAndTheEmailIsQueuedInTheWeddingsLanguage()
            throws Exception {
        Response created = invite(" " + partner.email().toUpperCase(Locale.ROOT) + " ", "OWNER");
        assertThat(created.status()).isEqualTo(201);
        UUID invite = created.id();
        assertThat(created.raw().getHeader("Location")).endsWith("/member-invites/" + invite);
        assertThat(created.text("email")).isEqualTo(partner.email());
        assertThat(created.text("role")).isEqualTo("OWNER");
        assertThat(created.text("status")).isEqualTo("PENDING");
        assertThat(created.text("invitedByUserId")).isEqualTo(owner.id().toString());
        assertThat(Duration.between(java.time.Instant.parse(created.text("createdAt")),
                java.time.Instant.parse(created.text("expiresAt")))).isEqualTo(Duration.ofDays(7));

        Map<String, String> row = rows("""
                SELECT octet_length(token_hash) AS hash, octet_length(token_ciphertext) AS ciphertext, token_kid
                  FROM wedding.member_invite WHERE id = ?""", invite).getFirst();
        assertThat(row).containsExactlyInAnyOrderEntriesOf(Map.of("hash", "32", "ciphertext", "60", "token_kid", "test-1"));

        Map<String, String> email = queued(invite);
        assertThat(email).containsEntry("kind", "MEMBER_INVITE").containsEntry("recipient_email", partner.email())
                .containsEntry("locale", "he").containsEntry("idempotency_key", "member-invite:" + invite);
        assertThat(auditActions(wedding)).containsExactly("INVITE_CREATED");
        assertThat(rows("SELECT details::text AS d FROM audit.audit_entry WHERE wedding_id = ?", wedding)
                .getFirst().get("d")).doesNotContain(partner.email());
    }

    @Test
    void theRealRendererEscapesTheWeddingNameAndLinksToTheFragment() throws Exception {
        UUID invite = invite(partner.email(), "EDITOR").id();
        RenderOutcome.Render render = (RenderOutcome.Render) render(invite, "he");
        assertThat(render.html()).contains("&lt;b&gt;Dana&lt;/b&gt; &amp; &quot;Noa&quot;").doesNotContain("<b>Dana")
                .contains("href=\"https://app.weddingflow.invalid/invite#");
        assertThat(token(render)).matches("[A-Za-z0-9_-]{43}");
        assertThat(render.text()).doesNotContain("?token=");
    }

    @Test
    void onlyOwnersSeeAndCreateInvites() throws Exception {
        assertThat(api.postJson(editor, path + "/member-invites", Map.of("email", "x@example.test", "role", "EDITOR"))
                .status()).isEqualTo(403);
        assertThat(api.get(editor, path + "/member-invites").status()).isEqualTo(403);
        User stranger = api.signIn("stranger");
        assertThat(api.get(stranger, path + "/member-invites").status()).isEqualTo(404);
    }

    @Test
    void inviteValidation() throws Exception {
        assertThat(invite("not-an-email", "EDITOR").fieldErrors()).containsExactly(Map.entry("/email", "INVALID_EMAIL"));
        assertThat(invite("v@example.test", "VIEWER").fieldErrors()).containsExactly(Map.entry("/role", "UNKNOWN_VALUE"));
        assertThat(invite("v@example.test", "KING").fieldErrors()).containsExactly(Map.entry("/role", "UNKNOWN_VALUE"));
        assertThat(api.postJson(owner, path + "/member-invites", Map.of("role", "EDITOR")).fieldErrors())
                .containsExactly(Map.entry("/email", "REQUIRED"));
        Response member = invite(editor.email().toUpperCase(Locale.ROOT), "OWNER");
        assertThat(member.status()).isEqualTo(400);
        assertThat(member.code()).isEqualTo("ALREADY_MEMBER");
        assertThat(member.fieldErrors()).containsExactly(Map.entry("/email", "ALREADY_MEMBER"));
    }

    @Test
    void aNewInviteToTheSameAddressReplacesTheOpenOne() throws Exception {
        UUID first = invite(partner.email(), "EDITOR").id();
        UUID second = invite(partner.email(), "OWNER").id();

        Response list = api.get(owner, path + "/member-invites");
        assertThat(list.body().findValuesAsString("id")).containsExactly(second.toString());
        assertThat(rows("SELECT revoked_at IS NOT NULL AS revoked, token_hash IS NULL AS wiped FROM wedding.member_invite "
                + "WHERE id = ?", first).getFirst()).containsEntry("revoked", "t").containsEntry("wiped", "t");
        assertCancelledOrClaimed(first);
        assertThat(queued(second)).containsEntry("kind", "MEMBER_INVITE");
        assertThat(rows("SELECT details::text AS d FROM audit.audit_entry WHERE wedding_id = ? AND target_id = ?",
                wedding, second).getFirst().get("d")).contains("\"invitesReplaced\": 1");
    }

    @Test
    void listShowsExpiredInvitesAsExpired() throws Exception {
        invite(partner.email(), "EDITOR");
        clock.advance(Duration.ofDays(8));
        assertThat(api.get(owner, path + "/member-invites").body().findValuesAsString("status"))
                .containsExactly("EXPIRED");
    }

    // ---- revoke ------------------------------------------------------------------------------

    @Test
    void revokeWipesTheTokenCancelsTheEmailAndIsIdempotent() throws Exception {
        UUID invite = invite(partner.email(), "EDITOR").id();
        String token = token(render(invite, "en"));

        assertThat(api.delete(owner, path + "/member-invites/" + invite).status()).isEqualTo(204);
        assertThat(rows("SELECT token_hash IS NULL AND token_ciphertext IS NULL AND token_kid IS NULL AS wiped "
                + "FROM wedding.member_invite WHERE id = ?", invite).getFirst()).containsEntry("wiped", "t");
        assertCancelledOrClaimed(invite);
        assertThat(render(invite, "en")).isEqualTo(new RenderOutcome.Cancel("INVITE_NOT_PENDING"));
        assertThat(api.get(owner, path + "/member-invites").body()).isEmpty();
        assertThat(api.delete(owner, path + "/member-invites/" + invite).status()).isEqualTo(204);
        assertThat(auditActions(wedding)).containsExactly("INVITE_CREATED", "INVITE_REVOKED");
        assertThat(accept(partner, token).problem()).isEqualTo("invalid-invite");
    }

    @Test
    void invitesOfAnotherWeddingAreNotFound() throws Exception {
        User otherOwner = api.signIn("other");
        UUID other = api.createWedding(otherOwner).id();
        UUID foreign = api.postJson(otherOwner, "/api/v1/weddings/" + other + "/member-invites",
                Map.of("email", "x@example.test", "role", "EDITOR")).id();
        assertThat(api.delete(owner, path + "/member-invites/" + foreign).status()).isEqualTo(404);
        assertThat(api.delete(owner, path + "/member-invites/" + UUID.randomUUID()).status()).isEqualTo(404);
        assertThat(count("SELECT count(*) FROM wedding.member_invite WHERE id = ? AND revoked_at IS NULL", foreign))
                .isEqualTo(1);
    }

    // ---- accept (D-26) -------------------------------------------------------------------------

    @Test
    void theInvitedVerifiedUserAcceptsOnceAndBecomesAMember() throws Exception {
        UUID invite = invite(partner.email().toUpperCase(Locale.ROOT), "OWNER").id();
        String token = token(render(invite, "en"));

        Response accepted = accept(partner, token);
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.text("weddingId")).isEqualTo(wedding.toString());
        assertThat(accepted.text("role")).isEqualTo("OWNER");
        assertThat(api.get(partner, path).text("myRole")).isEqualTo("OWNER");
        assertThat(rows("SELECT accepted_by_user_id, token_hash IS NULL AS wiped FROM wedding.member_invite WHERE id = ?",
                invite).getFirst()).containsEntry("accepted_by_user_id", partner.id().toString())
                .containsEntry("wiped", "t");
        assertThat(auditActions(wedding)).containsExactly("INVITE_CREATED", "INVITE_ACCEPTED");
        assertThat(rows("SELECT actor_user_id FROM audit.audit_entry WHERE wedding_id = ? AND action = 'INVITE_ACCEPTED'",
                wedding).getFirst().get("actor_user_id")).isEqualTo(partner.id().toString());

        // Single use: a second acceptance is the generic 404.
        assertThat(accept(partner, token).problem()).isEqualTo("invalid-invite");
    }

    /** Every failure is the same 404 body (D-26); a mismatch is logged as a security event, without the token. */
    @Test
    void everyFailedAcceptanceIsTheSameNotFound(CapturedOutput output) throws Exception {
        UUID invite = invite(partner.email(), "EDITOR").id();
        String token = token(render(invite, "en"));
        User someoneElse = api.signIn("someone-else");
        User unverified = new User(partner.subject() + "-unverified", partner.email(), false, null);

        Response mismatch = accept(someoneElse, token);
        Response notVerified = accept(unverified, token);
        Response malformed = accept(partner, "not-a-token");
        Response unknown = accept(partner, "A".repeat(43));
        Response missing = api.postJson(partner, ACCEPT, Map.of());
        for (Response failure : List.of(mismatch, notVerified, malformed, unknown, missing)) {
            assertThat(failure.status()).isEqualTo(404);
            assertThat(failure.problem()).isEqualTo("invalid-invite");
            assertThat(failure.problemShape()).isEqualTo(mismatch.problemShape());
        }
        assertThat(output.getAll()).contains("security_event=INVITE_EMAIL_MISMATCH invite_id=" + invite)
                .doesNotContain(token);
        // The invite is still usable by the right person.
        assertThat(accept(partner, token).status()).isEqualTo(200);
        assertThat(output.getAll()).doesNotContain(token);
    }

    /** D-37 backstop (CONC §15.1): an open invite into a wedding that turned read-only can't be accepted. */
    @Test
    void anInviteIntoAReadOnlyWeddingIsInvalid() throws Exception {
        UUID invite = invite(partner.email(), "EDITOR").id();
        String token = token(render(invite, "en"));
        forceStatus(wedding, "ARCHIVED");   // without the job's revoke, to hit the status check itself
        assertThat(render(invite, "en")).isEqualTo(new RenderOutcome.Cancel("WEDDING_READ_ONLY"));
        assertThat(accept(partner, token).problem()).isEqualTo("invalid-invite");
        assertThat(count("SELECT count(*) FROM wedding.wedding_member WHERE wedding_id = ? AND user_id = ?", wedding,
                partner.id())).isZero();
    }

    @Test
    void anExistingMemberAcceptingAHigherRoleIsPromoted() throws Exception {
        // The ALREADY_MEMBER check compares the address in the user's profile; a viewer whose invite
        // predates their membership still accepts and keeps the higher role (LLD §5.4).
        UUID invite = invite(partner.email(), "OWNER").id();
        String token = token(render(invite, "en"));
        addMember(wedding, partner, "VIEWER");
        Response accepted = accept(partner, token);
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(accepted.text("role")).isEqualTo("OWNER");
        assertThat(rows("SELECT role FROM wedding.wedding_member WHERE wedding_id = ? AND user_id = ?", wedding,
                partner.id()).getFirst().get("role")).isEqualTo("OWNER");
    }

    // ---- cancellation and deletion (D-23, D-28) ------------------------------------------------

    @Test
    void cancellingTheWeddingRevokesOpenInvitesAndCancelsTheirEmails() throws Exception {
        UUID first = invite(partner.email(), "OWNER").id();
        UUID second = invite("cousin@example.test", "EDITOR").id();
        String token = token(render(first, "en"));

        Response cancelled = api.postJson(owner, path + "/cancellation", Map.of("version", 0));
        assertThat(cancelled.status()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM wedding.member_invite WHERE wedding_id = ? AND revoked_at IS NULL",
                wedding)).isZero();
        assertCancelledOrClaimed(first);
        assertCancelledOrClaimed(second);
        assertThat(rows("SELECT details::text AS d FROM audit.audit_entry WHERE wedding_id = ? AND action = "
                + "'WEDDING_CANCELLED'", wedding).getFirst().get("d")).contains("\"invitesRevoked\": 2");
        assertThat(accept(partner, token).problem()).isEqualTo("invalid-invite");
    }

    @Test
    void deletingTheWeddingDeletesItsQueuedEmails() throws Exception {
        invite(partner.email(), "OWNER");
        invite("cousin@example.test", "EDITOR");
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE wedding_id = ?", wedding)).isEqualTo(2);
        assertThat(api.postJson(owner, path + "/deletion", Map.of("confirmName", "<b>Dana</b> & \"Noa\"")).status())
                .isEqualTo(204);
        assertThat(count("SELECT count(*) FROM notification.email_message WHERE wedding_id = ?", wedding)).isZero();
        assertThat(count("SELECT count(*) FROM notification.email_attempt WHERE wedding_id = ?", wedding)).isZero();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private Response invite(String email, String role) throws Exception {
        return api.postJson(owner, path + "/member-invites", Map.of("email", email, "role", role));
    }

    private Response accept(User user, String token) throws Exception {
        return api.postJson(user, ACCEPT, Map.of("token", token));
    }

    /** The queue row for an invite, whatever the background worker has done to it since. */
    private Map<String, String> queued(UUID invite) throws Exception {
        List<Map<String, String>> found = rows("""
                SELECT kind, recipient_email, locale, idempotency_key, status FROM notification.email_message
                 WHERE wedding_id = ? AND content_ref = ?""", wedding, invite);
        assertThat(found).as("one MEMBER_INVITE email queued for invite " + invite).hasSize(1);
        return found.getFirst();
    }

    /**
     * Cancelled by the wedding module, or claimed by the background worker first (then it is not
     * PENDING-and-untouched, and the renderer cancels it at send time: see the render assertions).
     */
    private void assertCancelledOrClaimed(UUID invite) throws Exception {
        Map<String, String> row = rows("""
                SELECT status, attempts, claimed_until IS NOT NULL AS claimed FROM notification.email_message
                 WHERE wedding_id = ? AND content_ref = ?""", wedding, invite).getFirst();
        boolean cancelled = row.get("status").equals("CANCELLED");
        boolean workerGotThereFirst = !row.get("status").equals("SENT")
                && (Integer.parseInt(row.get("attempts")) > 0 || row.get("claimed").equals("t"));
        assertThat(cancelled || workerGotThereFirst).as("email of invite %s: %s", invite, row).isTrue();
        assertThat(row.get("status")).as("never delivered after the invite closed").isNotEqualTo("SENT");
    }

    /** Renders the invite's email with the real provider, as the worker would (bound, in a transaction). */
    private RenderOutcome render(UUID invite, String language) {
        EmailContentProvider provider = providers.stream().filter(p -> p.kinds().contains(EmailKind.MEMBER_INVITE))
                .findFirst().orElseThrow();
        TransactionTemplate tx = new TransactionTemplate(transactions);
        tx.setReadOnly(true);
        return tenant.callAs(WeddingId.of(wedding), () -> tx.execute(status -> provider.render(new RenderRequest(
                WeddingId.of(wedding), EmailKind.MEMBER_INVITE, invite, OptionalLong.empty(),
                Locale.forLanguageTag(language)))));
    }

    private static String token(RenderOutcome outcome) {
        String text = ((RenderOutcome.Render) outcome).text();
        int at = text.indexOf("/invite#") + "/invite#".length();
        return text.substring(at, at + 43);
    }
}
