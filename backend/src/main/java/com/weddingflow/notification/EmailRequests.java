package com.weddingflow.notification;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.weddingflow.shared.WeddingId;

/** Validation shared by the {@link EmailRequest} records. Messages never contain the address. */
final class EmailRequests {

    /** DATABASE_DESIGN §4.7: {@code locale IN ('en','he')}. */
    static final Set<String> SUPPORTED_LANGUAGES = Set.of("en", "he");

    private EmailRequests() {
    }

    static void requireCommon(WeddingId weddingId, EmailKind kind, UUID contentRef, String recipient, Locale locale) {
        Objects.requireNonNull(weddingId, "weddingId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(contentRef, "contentRef");
        Objects.requireNonNull(locale, "locale");
        if (!SUPPORTED_LANGUAGES.contains(locale.getLanguage())) {
            throw new IllegalArgumentException("unsupported email locale: " + locale.getLanguage());
        }
        EmailAddresses.requireAddress(recipient, "recipient");
    }

    static void requireKey(String key, String name) {
        Objects.requireNonNull(key, name);
        if (key.isEmpty() || key.length() > 255 || key.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(name + " must be 1–255 characters without control characters");
        }
    }
}
