package com.weddingflow.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import com.weddingflow.shared.WeddingId;

/** {@link EmailRequest} validation and PII-free {@code toString} (THREAT_MODEL: no PII in logs). */
class EmailRequestTest {

    private static final WeddingId WEDDING = WeddingId.of(UUID.randomUUID());

    @Test
    void toStringNeverContainsTheRecipient() {
        var keyed = keyed("ruth.levi@example.test", "inv:1");
        var coalesced = new EmailRequest.Coalesced(WEDDING, EmailKind.RSVP_CONFIRMATION, UUID.randomUUID(),
                "ruth.levi@example.test", Locale.ENGLISH, "rsvp-confirm:1");

        assertThat(keyed.toString()).doesNotContain("ruth").contains("inv:1");
        assertThat(coalesced.toString()).doesNotContain("ruth").contains("rsvp-confirm:1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "no-at-sign", "@example.test", "a@", "a@b@c.test", "a b@example.test",
            "a@example.test\r\nBcc: x@example.test", "Name <a@example.test>", "a@example.test,b@example.test",
            "a\"@example.test"})
    void invalidRecipientsAreRejectedWithoutEchoingThem(String recipient) {
        assertThatThrownBy(() -> keyed(recipient, "k"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("recipient is not a single valid email address");
    }

    @Test
    void overlongAddressesAndKeysAreRejected() {
        assertThatThrownBy(() -> keyed("a".repeat(314) + "@b.test", "k")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> keyed("a@b.test", "k".repeat(256))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> keyed("a@b.test", "")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> keyed("a@b.test", "k\n")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyEnglishAndHebrewAreSupported() {
        assertThat(new EmailRequest.Keyed(WEDDING, EmailKind.INVITATION, UUID.randomUUID(), "a@b.test",
                Locale.of("he", "IL"), "k", OptionalLong.empty(), Optional.empty()).locale().getLanguage())
                .isEqualTo("he");
        assertThatThrownBy(() -> new EmailRequest.Keyed(WEDDING, EmailKind.INVITATION, UUID.randomUUID(), "a@b.test",
                Locale.FRENCH, "k", OptionalLong.empty(), Optional.empty()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fr");
    }

    @Test
    void renderedContentIsRedactedInToString() {
        var render = new RenderOutcome.Render("Your link", "https://x.test/rsvp#token", "<p>token</p>", Optional.empty());
        assertThat(render.toString()).doesNotContain("token").doesNotContain("link");
        assertThatThrownBy(() -> new RenderOutcome.Cancel("")).isInstanceOf(IllegalArgumentException.class);
    }

    private static EmailRequest.Keyed keyed(String recipient, String key) {
        return new EmailRequest.Keyed(WEDDING, EmailKind.INVITATION, UUID.randomUUID(), recipient, Locale.ENGLISH, key,
                OptionalLong.empty(), Optional.empty());
    }
}
