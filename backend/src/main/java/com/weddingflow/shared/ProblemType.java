package com.weddingflow.shared;

import java.util.Locale;
import java.util.Optional;

/**
 * The closed Problem type catalog (RFC 9457) of docs/api/PROBLEM_TYPES.md §2. A response with a
 * {@code type} not listed here is a bug. {@link #code()} is the UPPER_SNAKE machine code that
 * equals the slug unless the response carries a listed sub-code (for example {@code CSRF}).
 */
public enum ProblemType {
    // §2.1 request, authentication and authorization
    VALIDATION_FAILED("validation-failed", 400, "Request is invalid"),
    UNAUTHENTICATED("unauthenticated", 401, "Sign-in required"),
    FORBIDDEN("forbidden", 403, "Not allowed"),
    NOT_FOUND("not-found", 404, "Not found"),
    INVALID_INVITATION("invalid-invitation", 404, "This link is not valid"),
    INVALID_INVITE("invalid-invite", 404, "This invite is not valid"),
    METHOD_NOT_ALLOWED("method-not-allowed", 405, "Method not allowed"),
    NOT_ACCEPTABLE("not-acceptable", 406, "Not acceptable"),
    PAYLOAD_TOO_LARGE("payload-too-large", 413, "Request is too large"),
    UNSUPPORTED_MEDIA_TYPE("unsupported-media-type", 415, "Unsupported media type"),
    // §2.2 conflicts
    STALE_VERSION("stale-version", 409, "Changed by someone else"),
    WEDDING_ARCHIVED("wedding-archived", 409, "Wedding is read-only"),
    WEDDING_NOT_PLANNING("wedding-not-planning", 409, "Wedding is no longer in planning"),
    STALE_RSVP("stale-rsvp", 409, "Answers changed, please reload"),
    RSVP_CLOSED("rsvp-closed", 409, "Answers can no longer be changed"),
    CAPACITY_EXCEEDED("capacity-exceeded", 409, "Table is full"),
    CAPACITY_BELOW_ASSIGNED("capacity-below-assigned", 409, "Capacity is below the guests seated"),
    GUEST_ALREADY_SEATED("guest-already-seated", 409, "Guest is already seated"),
    GUEST_NOT_ATTENDING("guest-not-attending", 409, "Guest is not attending"),
    SEAT_CHANGED("seat-changed", 409, "Seat was changed by someone else"),
    LAST_OWNER("last-owner", 409, "A wedding needs an owner"),
    IMPORT_NOT_COMMITTABLE("import-not-committable", 409, "Import can no longer be committed"),
    NAME_TAKEN("name-taken", 409, "Name already in use"),
    TABLE_NUMBER_TAKEN("table-number-taken", 409, "Table number already in use"),
    COUPLE_TABLE_EXISTS("couple-table-exists", 409, "The couple's table already exists"),
    TABLE_NOT_EMPTY("table-not-empty", 409, "Table has guests"),
    NO_GUESTS_TO_SEAT("no-guests-to-seat", 409, "No guests to seat"),
    HOUSEHOLD_TOO_LARGE("household-too-large", 409, "Household is larger than any table"),
    NOT_ENOUGH_SEATS("not-enough-seats", 409, "Not enough free seats for the household"),
    HALL_TABLE_LIMIT_REACHED("hall-table-limit-reached", 409, "The hall holds no more tables"),
    HALL_TABLE_LIMIT_BELOW_TABLES("hall-table-limit-below-tables", 409, "The plan has more tables than this limit"),
    SEATING_RULE_EXISTS("seating-rule-exists", 409, "A rule for these guests already exists"),
    AI_SUGGESTIONS_UNAVAILABLE("ai-suggestions-unavailable", 409, "AI seating suggestions are off"),
    SUGGESTION_IN_PROGRESS("suggestion-in-progress", 409, "A seating suggestion is already running"),
    SUGGESTION_NOT_READY("suggestion-not-ready", 409, "The suggestion can't be applied"),
    SUGGESTION_OUTDATED("suggestion-outdated", 409, "The seating changed since the suggestion"),
    INFANT_WITHOUT_FAMILY("infant-without-family", 409, "An infant sits with their family"),
    INVITE_PENDING("invite-pending", 409, "An invite is already pending"),
    INVITATION_REVOKED("invitation-revoked", 409, "Link was revoked"),
    CONFLICT("conflict", 409, "Request conflicts with current state"),
    // §2.3 idempotency, rate limits, server errors
    IDEMPOTENCY_KEY_REUSED("idempotency-key-reused", 422, "Idempotency key already used"),
    RATE_LIMITED("rate-limited", 429, "Too many requests"),
    INTERNAL_ERROR("internal-error", 500, "Something went wrong"),
    TEMPORARILY_UNAVAILABLE("temporarily-unavailable", 503, "Temporarily unavailable, try again");

    private final String slug;
    private final int status;
    private final String title;

    ProblemType(String slug, int status, String title) {
        this.slug = slug;
        this.status = status;
        this.title = title;
    }

    public String slug() {
        return slug;
    }

    public int status() {
        return status;
    }

    public String title() {
        return title;
    }

    /** Default machine code: the slug in UPPER_SNAKE case. */
    public String code() {
        return slug.replace('-', '_').toUpperCase(Locale.ROOT);
    }

    public static Optional<ProblemType> ofSlug(String slug) {
        for (ProblemType type : values()) {
            if (type.slug.equals(slug)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
