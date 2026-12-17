package com.weddingflow.notification.internal.transport;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One rendered email, in memory only (LLD §3.6 {@code RenderedEmail}). Never persisted or logged:
 * {@code toString} prints the message id only.
 *
 * @param messageId      the queue row id; stable across retries, so transports use it as the
 *                       provider idempotency key and in the {@code Message-ID} header (HLD §6.3,
 *                       risk R5)
 * @param from           the configured sender
 * @param to             the recipient (PII)
 * @param replyTo        e.g. the couple's address (A-09)
 * @param subject        one line, already checked for CR/LF
 */
public record OutgoingEmail(UUID messageId, String from, String to, Optional<String> replyTo, String subject,
                            String text, String html) {

    public OutgoingEmail {
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(replyTo, "replyTo");
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(html, "html");
    }

    /** Provider idempotency key (e.g. Resend's {@code Idempotency-Key}), derived from the row id. */
    public String idempotencyKey() {
        return "wf-email-" + messageId;
    }

    @Override
    public String toString() {
        return "OutgoingEmail[messageId=" + messageId + ", content redacted]";
    }
}
