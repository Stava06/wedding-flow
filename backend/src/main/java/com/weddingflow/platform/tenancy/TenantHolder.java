package com.weddingflow.platform.tenancy;

import java.util.Optional;
import java.util.UUID;

/**
 * Thread-local storage of the current tenant values. Kept separate from
 * {@link DefaultTenantContext} so that the JPA dialect (created while the
 * {@code EntityManagerFactory} is built) needs no database beans.
 */
final class TenantHolder {

    private static final ThreadLocal<UUID> USER = new ThreadLocal<>();
    private static final ThreadLocal<UUID> WEDDING = new ThreadLocal<>();

    private TenantHolder() {
    }

    static Optional<UUID> user() {
        return Optional.ofNullable(USER.get());
    }

    static Optional<UUID> wedding() {
        return Optional.ofNullable(WEDDING.get());
    }

    static void setUser(UUID value) {
        set(USER, value);
    }

    static void setWedding(UUID value) {
        set(WEDDING, value);
    }

    private static void set(ThreadLocal<UUID> local, UUID value) {
        if (value == null) {
            local.remove();
        } else {
            local.set(value);
        }
    }
}
