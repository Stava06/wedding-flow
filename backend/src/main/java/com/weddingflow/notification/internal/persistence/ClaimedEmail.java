package com.weddingflow.notification.internal.persistence;

import java.util.UUID;

/** A row returned by {@code claim_due_emails}: ids and the attempt number only. */
public record ClaimedEmail(UUID id, UUID weddingId, int attempt) {
}
