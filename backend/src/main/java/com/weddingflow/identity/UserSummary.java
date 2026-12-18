package com.weddingflow.identity;

import java.util.Optional;

import com.weddingflow.shared.UserId;

/**
 * A user's name and email for a member list (LLD §3.1). {@code displayName} is {@code Optional}
 * like {@link CurrentUser#displayName()}: the claim may be absent (deviation from LLD's
 * {@code String}). The email is the profile copy, lower-cased, verified or not.
 */
public record UserSummary(UserId id, Optional<String> displayName, Optional<String> email) {
}
