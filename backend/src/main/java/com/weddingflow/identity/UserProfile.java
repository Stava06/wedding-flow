package com.weddingflow.identity;

import java.util.Optional;

import com.weddingflow.shared.UserId;

/**
 * The stored profile of a user (copies of the ID token, refreshed at each login), for
 * {@code GET /users/me} (IAM-4). {@code locale} is {@code "en"} or {@code "he"}.
 */
public record UserProfile(UserId id, Optional<String> displayName, Optional<String> email,
                          boolean emailVerified, String locale) {

    /** Never the name or email (personal data, HLD §9.1). */
    @Override
    public String toString() {
        return "UserProfile[id=" + id + ", displayName=" + (displayName.isPresent() ? "[redacted]" : "[none]")
                + ", email=" + (email.isPresent() ? "[redacted]" : "[none]") + ", emailVerified=" + emailVerified
                + ", locale=" + locale + "]";
    }
}
