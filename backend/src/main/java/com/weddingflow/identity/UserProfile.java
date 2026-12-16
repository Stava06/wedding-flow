package com.weddingflow.identity;

import java.util.Optional;

import com.weddingflow.shared.UserId;

/**
 * The stored profile of a user (copies of the ID token, refreshed at each login), for
 * {@code GET /users/me} (IAM-4). {@code locale} is {@code "en"} or {@code "he"}.
 */
public record UserProfile(UserId id, Optional<String> displayName, Optional<String> email,
                          boolean emailVerified, String locale) {
}
