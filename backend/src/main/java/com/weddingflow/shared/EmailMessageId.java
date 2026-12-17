package com.weddingflow.shared;

import java.util.Objects;
import java.util.UUID;

/** Typed id of a queued email ({@code notification.email_message}), carried in its events (LLD §2.1). */
public record EmailMessageId(UUID value) {

    public EmailMessageId {
        Objects.requireNonNull(value, "value");
    }

    public static EmailMessageId of(UUID value) {
        return new EmailMessageId(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
