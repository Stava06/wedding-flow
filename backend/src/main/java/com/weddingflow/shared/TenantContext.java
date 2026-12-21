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

    /**
     * Binds {@code wedding}, runs {@code work} and restores the previous value. Outside a
     * transaction (jobs) the work opens its own transaction. Inside an open transaction (async
     * listeners) the setting is switched at once and switched back after the work (LLD §8.2).
     *
     * <p><strong>Inside a transaction, return ids or DTOs from {@code work}, never managed JPA
     * entities.</strong> After the restore, the rest of the transaction runs under the previous
     * wedding, so a lazy association loaded later would query under that context and, with
     * row-level security, silently see 0 rows of {@code wedding}.
     */
    <T> T callAs(WeddingId wedding, Supplier<T> work);

    /**
     * Clears both values on this thread. Called by the request filter in {@code finally}, so a
     * reused (virtual or pooled) thread never carries a tenant into the next request. Addition
     * to LLD §2.1's signature list.
     */
    void clear();
}
