package com.weddingflow.wedding.internal.app;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.shared.WeddingRole;

/** API.md §B2 {@code Member}: name and email are visible only to members of the same wedding. */
public record MemberView(UUID userId, Optional<String> displayName, Optional<String> email, WeddingRole role,
                         Instant joinedAt, long version) {
}
