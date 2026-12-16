package com.weddingflow.shared;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Tenant binding for the current thread (LLD §2.1, §8). The implementation lives in
 * {@code platform}: it pushes the values into PostgreSQL's transaction-local settings
 * {@code app.user_id} / {@code app.wedding_id} at transaction begin, and immediately when bound
 * inside an already open transaction (LLD §8.2).
 */
public interface TenantContext {

    Optional<UserId> user();

    Optional<WeddingId> wedding();

    /** Request filter and provisioning (LLD §6.1). */
    void bindUser(UserId user);

    /** {@code WeddingAccess}, public token resolution, async listeners. */
    void bindWedding(WeddingId wedding);

    /** Jobs: bind, run (the work opens its own transaction), restore the previous value. */
    <T> T callAs(WeddingId wedding, Supplier<T> work);

    /**
     * Clears both values on this thread. Called by the request filter in {@code finally}, so a
     * reused (virtual or pooled) thread never carries a tenant into the next request. Addition
     * to LLD §2.1's signature list.
     */
    void clear();
}
