package com.weddingflow.shared;

import java.util.Objects;
import java.util.UUID;

/** Typed id used at module API boundaries and in events (LLD §1.2, §2.1). */
public record MemberInviteId(UUID value) {

    public MemberInviteId {
        Objects.requireNonNull(value, "value");
    }

    public static MemberInviteId of(UUID value) {
        return new MemberInviteId(value);
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
