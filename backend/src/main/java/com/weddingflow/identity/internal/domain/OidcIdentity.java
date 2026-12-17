package com.weddingflow.identity.internal.domain;

import java.util.Objects;
import java.util.Optional;

import com.weddingflow.identity.OidcSubject;

/**
 * The identity and profile copy taken from a validated ID token (LLD §3.1). The key is
 * {@code (issuer, subject)}; email, its verified flag, display name and locale are profile data
 * only. Normalization keeps every value inside the DB column limits (DATABASE_DESIGN §4.1), so a
 * surprising claim can never fail a login with a CHECK violation: over-long or blank optional
 * values are dropped, never truncated mid-character.
 */
public record OidcIdentity(OidcSubject subject, Optional<String> email, boolean emailVerified,
                           Optional<String> displayName, SupportedLocale locale) {

    static final int MAX_KEY_LENGTH = 255;
    static final int MAX_EMAIL_LENGTH = 320;
    static final int MAX_DISPLAY_NAME_LENGTH = 200;

    public OidcIdentity {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(email, "email");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(locale, "locale");
        requireKeyPart(subject.issuer(), "issuer");
        requireKeyPart(subject.subject(), "subject");
    }

    /**
     * Builds the identity from raw claims. {@code email_verified} only counts when an email is
     * present; the verified email is what co-owner invite acceptance matches on (D-26).
     */
    public static OidcIdentity fromClaims(String issuer, String subject, String email, Boolean emailVerified,
                                          String name, String localeClaim) {
        Optional<String> normalizedEmail = bounded(email, MAX_EMAIL_LENGTH);
        return new OidcIdentity(
                new OidcSubject(issuer, subject),
                normalizedEmail,
                normalizedEmail.isPresent() && Boolean.TRUE.equals(emailVerified),
                bounded(name, MAX_DISPLAY_NAME_LENGTH),
                SupportedLocale.fromClaim(localeClaim));
    }

    /** The lower-cased email, only when verified (LLD §3.1 {@code CurrentUser.verifiedEmail}). */
    public Optional<String> verifiedEmail() {
        return emailVerified ? email.map(e -> e.toLowerCase(java.util.Locale.ROOT)) : Optional.empty();
    }

    private static void requireKeyPart(String value, String name) {
        if (value == null || value.isEmpty() || value.length() > MAX_KEY_LENGTH) {
            throw new IllegalArgumentException(name + " must have 1.." + MAX_KEY_LENGTH + " characters");
        }
    }

    private static Optional<String> bounded(String value, int maxCodePoints) {
        if (value == null) {
            return Optional.empty();
        }
        String trimmed = value.strip();
        if (trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length()) > maxCodePoints) {
            return Optional.empty();
        }
        return Optional.of(trimmed);
    }
}
