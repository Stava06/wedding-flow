package com.weddingflow.notification.internal.persistence;

/** {@code notification.email_attempt.outcome} (DATABASE_DESIGN §4.7). */
public enum AttemptOutcome {
    SENT, TRANSIENT_FAILURE, PERMANENT_FAILURE, CANCELLED
}
