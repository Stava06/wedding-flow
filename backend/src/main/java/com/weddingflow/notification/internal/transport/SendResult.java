package com.weddingflow.notification.internal.transport;

import java.util.Objects;
import java.util.Optional;

import com.weddingflow.notification.EmailFailureCode;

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
     * @param code          the detailed code for the {@code notification} tables, e.g.
     *                      {@code SMTP_CONNECT}, {@code SMTP_550_5.1.1}; at most 64 characters
     * @param permanentCode the closed G-2 code (PROBLEM_TYPES §6) when retrying can't help; the
     *                      message becomes {@code FAILED} at once. Empty for a transient failure
     */
    record Failed(String code, Optional<EmailFailureCode> permanentCode) implements SendResult {

        public Failed {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(permanentCode, "permanentCode");
            if (code.isEmpty() || code.length() > 64) {
                throw new IllegalArgumentException("code must be 1–64 characters");
            }
            if (permanentCode.isPresent() && permanentCode.get() == EmailFailureCode.MAX_ATTEMPTS) {
                throw new IllegalArgumentException("MAX_ATTEMPTS is the worker's code, not a transport's");
            }
        }

        /** Retried with backoff (HLD §10) until the attempts run out. */
        public static Failed transientFailure(String code) {
            return new Failed(code, Optional.empty());
        }

        /** Fails the message at once with {@code closedCode}. */
        public static Failed permanentFailure(String code, EmailFailureCode closedCode) {
            return new Failed(code, Optional.of(closedCode));
        }

        public boolean permanent() {
            return permanentCode.isPresent();
        }
    }
}
