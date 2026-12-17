package com.weddingflow.notification;

/**
 * Why an email failed permanently: the closed G-2 code set of PROBLEM_TYPES §6, carried by
 * {@link EmailFailed} and surfaced by {@code invitation} as {@code Invitation.lastFailureCode}
 * (LLD §3.6, API.md §B6). Being an enum, the set is closed by construction: a transport's detailed
 * code (for example {@code SMTP_550_5.1.1} or {@code SMTP_TIMEOUT}) stays in
 * {@code notification.email_message.last_error_code} and {@code email_attempt.error_code} and
 * never reaches another module or the API.
 *
 * <p>{@code BOUNCED} (PROBLEM_TYPES §6) is reserved for post-MVP provider webhooks and has no
 * constant until something emits it.
 */
public enum EmailFailureCode {
    /** The address doesn't exist or can't receive mail (SMTP 5.1.x, 550/551/553). */
    INVALID_RECIPIENT,
    /** The provider refused to send to this address (SMTP 5.7.x policy rejection, 554). */
    REJECTED,
    /**
     * Any other permanent provider or configuration error: a non-retryable provider reply, a
     * message the transport can't build, a content provider that rendered invalid headers, or a
     * kind with no registered content provider. Not rejected SMTP credentials: those pause the
     * worker and fail no message.
     */
    PROVIDER_ERROR,
    /** Six attempts failed transiently, or the worker crashed on the message six times (reaper). */
    MAX_ATTEMPTS
}
