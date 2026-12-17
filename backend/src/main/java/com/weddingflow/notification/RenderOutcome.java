package com.weddingflow.notification;

import java.util.Objects;
import java.util.Optional;

/** Result of {@link EmailContentProvider#render(RenderRequest)} (LLD §3.6). */
public sealed interface RenderOutcome {

    /**
     * The rendered email, held in memory only. {@code toString} prints no content: the body may
     * contain a link with a plaintext token (HLD §6.3).
     *
     * @param subject one line, no CR or LF
     * @param text    plain-text body
     * @param html    HTML body; every user-supplied value HTML-escaped
     * @param replyTo e.g. the couple's address (A-09)
     */
    record Render(String subject, String text, String html, Optional<String> replyTo) implements RenderOutcome {

        public Render {
            Objects.requireNonNull(subject, "subject");
            Objects.requireNonNull(text, "text");
            Objects.requireNonNull(html, "html");
            Objects.requireNonNull(replyTo, "replyTo");
        }

        @Override
        public String toString() {
            return "Render[content redacted]";
        }
    }

    /**
     * The email must not go out; the message becomes {@code CANCELLED}.
     *
     * @param reasonCode a code such as {@code INVITE_NOT_PENDING}; no PII, at most 64 characters
     */
    record Cancel(String reasonCode) implements RenderOutcome {

        public Cancel {
            Objects.requireNonNull(reasonCode, "reasonCode");
            if (reasonCode.isEmpty() || reasonCode.length() > 64) {
                throw new IllegalArgumentException("reasonCode must be 1–64 characters");
            }
        }
    }
}
