package com.weddingflow.wedding.internal.app;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import com.weddingflow.shared.WeddingRole;

/** API.md §B2 {@code Member}: name and email are visible only to members of the same wedding. */
public record MemberView(UUID userId, Optional<String> displayName, Optional<String> email, WeddingRole role,
                         Instant joinedAt, long version) {

    /** Never the name or email (personal data, HLD §9.1). */
    @Override
    public String toString() {
        return "MemberView[userId=" + userId + ", displayName=" + (displayName.isPresent() ? "[redacted]" : "[none]")
                + ", email=" + (email.isPresent() ? "[redacted]" : "[none]") + ", role=" + role + ", joinedAt="
                + joinedAt + ", version=" + version + "]";
    }
}
