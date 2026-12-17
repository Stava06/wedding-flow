package com.weddingflow.notification.internal.transport;

import java.util.Objects;

/** Outcome of {@link EmailTransport#send(OutgoingEmail)}. Codes carry no PII. */
public sealed interface SendResult {

    /** The provider accepted the message. */
    record Accepted(String providerMessageId) implements SendResult {
        public Accepted {
            Objects.requireNonNull(providerMessageId, "providerMessageId");
        }
    }

    /**
     * The provider didn't accept it.
     *
     * @param permanent {@code true} when retrying can't help (e.g. a rejected address); the
     *                  message becomes {@code FAILED} at once
     * @param code      e.g. {@code SMTP_CONNECT}, {@code SMTP_550}; at most 64 characters
     */
    record Failed(boolean permanent, String code) implements SendResult {
        public Failed {
            Objects.requireNonNull(code, "code");
            if (code.isEmpty() || code.length() > 64) {
                throw new IllegalArgumentException("code must be 1–64 characters");
            }
        }
    }
}
