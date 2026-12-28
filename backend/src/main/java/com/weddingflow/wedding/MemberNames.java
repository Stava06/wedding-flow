package com.weddingflow.wedding;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.weddingflow.shared.UserId;
import com.weddingflow.shared.WeddingId;

/**
 * The names of a wedding's members, for other modules that show who did something (LLD §3.2;
 * D-125: "Recorded by <member>" in the RSVP history). Joins the caller's transaction and reads
 * only the given wedding, which must be the one bound in {@code TenantContext}.
 */
public interface MemberNames {

    /**
     * Of {@code users}, those who are members of the wedding now, each with their display name
     * (empty when the account has none). A former member, or a user who was never one, is absent:
     * the name of someone who left isn't kept around (data minimisation).
     */
    Map<UserId, Optional<String>> currentMembers(WeddingId wedding, Set<UserId> users);
}
