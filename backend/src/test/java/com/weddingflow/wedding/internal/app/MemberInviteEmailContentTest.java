package com.weddingflow.wedding.internal.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.weddingflow.notification.EmailKind;
import com.weddingflow.notification.RenderOutcome;
import com.weddingflow.notification.RenderRequest;
import com.weddingflow.platform.crypto.TokenCodec;
import com.weddingflow.platform.crypto.TokenKeyRing;
import com.weddingflow.shared.WeddingId;
import com.weddingflow.shared.WeddingRole;
import com.weddingflow.shared.WeddingStatus;
import com.weddingflow.wedding.internal.persistence.WeddingSql;

/**
 * {@code MEMBER_INVITE} rendering (HLD §6.3, API.md §B2): the link is {@code <base>/invite#<token>},
 * user text is HTML-escaped, the subject is one line, the language is the wedding's, and anything
 * not pending cancels with a PII-free reason.
 */
class MemberInviteEmailContentTest {

    private static final Instant NOW = Instant.parse("2027-01-10T10:00:00Z");
    private static final String HOSTILE = "<script>alert(1)</script> & \"Dana\"\r\nBcc: x@evil.test";

    private final WeddingSql sql = mock(WeddingSql.class);
    private final TokenCodec tokens = new TokenCodec(
            TokenKeyRing.parse("k:" + Base64.getEncoder().encodeToString(new byte[32])), new SecureRandom());
    private final MemberInviteEmailContent content = new MemberInviteEmailContent(sql, tokens,
            Clock.fixed(NOW, ZoneOffset.UTC), "https://app.example.test/");
    private final UUID wedding = UUID.randomUUID();
    private final UUID invite = UUID.randomUUID();
    private final TokenCodec.RawToken token = tokens.newToken();

    @Test
    void englishRenderEscapesTheWeddingNameAndPutsTheTokenInTheFragment() {
        stub(WeddingStatus.PLANNING, true, NOW.plusSeconds(60), WeddingRole.OWNER);
        RenderOutcome.Render render = (RenderOutcome.Render) content.render(request(Locale.ENGLISH));

        String link = "https://app.example.test/invite#" + token.encoded();
        assertThat(render.subject()).doesNotContain("\r", "\n").startsWith("You're invited to help plan ");
        assertThat(render.html()).doesNotContain("<script>")
                .contains("&lt;script&gt;", "&amp;", "&quot;Dana&quot;", "href=\"" + link + "\"", "a co-owner");
        assertThat(render.text()).contains(link);
        assertThat(render.replyTo()).isEmpty();
        assertThat(render.toString()).doesNotContain(token.encoded());
    }

    @Test
    void hebrewRenderIsRightToLeftAndIsolatesTheName() {
        stub(WeddingStatus.COMPLETED, true, NOW.plusSeconds(60), WeddingRole.EDITOR);
        RenderOutcome.Render render = (RenderOutcome.Render) content.render(request(Locale.forLanguageTag("he")));
        assertThat(render.html()).startsWith("<div dir=\"rtl\" lang=\"he\">").contains("<bdi>&lt;script&gt;")
                .doesNotContain("<script>").contains("עורכים");
        assertThat(render.subject()).doesNotContain("\n");
    }

    @Test
    void readOnlyWeddingsAndClosedOrExpiredInvitesCancel() {
        stub(WeddingStatus.CANCELLED, true, NOW.plusSeconds(60), WeddingRole.OWNER);
        assertThat(content.render(request(Locale.ENGLISH))).isEqualTo(new RenderOutcome.Cancel("WEDDING_READ_ONLY"));
        stub(WeddingStatus.ARCHIVED, true, NOW.plusSeconds(60), WeddingRole.OWNER);
        assertThat(content.render(request(Locale.ENGLISH))).isEqualTo(new RenderOutcome.Cancel("WEDDING_READ_ONLY"));
        stub(WeddingStatus.PLANNING, false, NOW.plusSeconds(60), WeddingRole.OWNER);
        assertThat(content.render(request(Locale.ENGLISH))).isEqualTo(new RenderOutcome.Cancel("INVITE_NOT_PENDING"));
        stub(WeddingStatus.PLANNING, true, NOW, WeddingRole.OWNER);
        assertThat(content.render(request(Locale.ENGLISH))).isEqualTo(new RenderOutcome.Cancel("INVITE_NOT_PENDING"));
        when(sql.renderableInvite(wedding, invite)).thenReturn(Optional.empty());
        assertThat(content.render(request(Locale.ENGLISH))).isEqualTo(new RenderOutcome.Cancel("INVITE_NOT_PENDING"));
    }

    @Test
    void aCiphertextFromAnotherRowCancels() {
        TokenCodec.Sealed foreign = tokens.seal(token, wedding, UUID.randomUUID());
        when(sql.renderableInvite(wedding, invite)).thenReturn(Optional.of(new WeddingSql.RenderableInvite(
                "a@example.test", WeddingRole.OWNER, NOW.plusSeconds(60), true, foreign.ciphertext(), foreign.keyId(),
                WeddingStatus.PLANNING, "W")));
        assertThat(content.render(request(Locale.ENGLISH))).isEqualTo(new RenderOutcome.Cancel("INVITE_NOT_PENDING"));
    }

    private void stub(WeddingStatus status, boolean open, Instant expiresAt, WeddingRole role) {
        TokenCodec.Sealed sealed = tokens.seal(token, wedding, invite);
        when(sql.renderableInvite(wedding, invite)).thenReturn(Optional.of(new WeddingSql.RenderableInvite(
                "a@example.test", role, expiresAt, open, sealed.ciphertext(), sealed.keyId(), status, HOSTILE)));
    }

    private RenderRequest request(Locale locale) {
        return new RenderRequest(WeddingId.of(wedding), EmailKind.MEMBER_INVITE, invite, OptionalLong.empty(), locale);
    }
}
